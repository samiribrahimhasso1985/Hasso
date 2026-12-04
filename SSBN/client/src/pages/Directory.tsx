// SSBN Healthcare Directory & Smart Matching, with the National Health Map.
// Used by the citizen app. Shows verified professional information only.
import { useEffect, useMemo, useRef, useState } from "react";
import L from "leaflet";
import "leaflet/dist/leaflet.css";
import { api } from "../api";
import { ErrorBox, Modal } from "../components/ui";
import {
  GOV_AR, KIND, type Rating, type Reference, dayKey, fmtDay, fmtSlot, govName, label, openDirections, reference,
} from "../labels";
import { useSession } from "../session";

type Dir = { web: string; geo: string } | null;
interface FacilityCard { id: string; code: string; name_ar: string; kind: string; governorate: string; address: string | null;
  lat: number | null; lon: number | null; location_verified: boolean; address_update_pending: boolean; phone: string | null;
  opening_hours: string | null; emergency_24h: boolean; services: string[]; accessibility: string[]; specialties: string[];
  doctors_count: number; rating: Rating; distance_km: number | null; eta_minutes: number | null; directions: Dir }
interface DoctorCard { person_id: string; name_ar: string; specialties: string[]; nearest_km: number | null;
  next_slot: string | null; rating: Rating; score: number;
  workplaces: { assignment_id: string; facility_name: string; kind: string; distance_km: number | null; eta_minutes: number | null }[];
  why: { distance_km: number | null; days_to_next_slot: number | null; rating: number | null } }

export interface Origin { lat: number | null; lon: number | null; governorate: string; precise: boolean }

const ACCESS_FILTERS = ["wheelchair", "priority_elderly", "sign_language", "home_visits"];

export function Stars({ r, compact }: { r: Rating; compact?: boolean }) {
  if (!r.shown) return <span className="small muted">{compact ? "—" : `تقييمات غير كافية بعد (${r.count}/${r.min_shown})`}</span>;
  return <span className="chip amber num">★ {r.overall} <span style={{ fontWeight: 400 }}>({r.count})</span></span>;
}

const qs = (o: Record<string, unknown>) =>
  "?" + Object.entries(o).filter(([, v]) => v !== null && v !== undefined && v !== "").map(([k, v]) => `${k}=${encodeURIComponent(String(v))}`).join("&");

export default function Directory({ homeGovernorate }: { homeGovernorate: string | null }) {
  const [ref, setRef] = useState<Reference | null>(null);
  const [mode, setMode] = useState<"doctors" | "places" | "map">("doctors");
  const [origin, setOrigin] = useState<Origin>({ lat: null, lon: null, governorate: homeGovernorate || "Baghdad", precise: false });
  const [access, setAccess] = useState<string[]>([]);
  const [page, setPage] = useState<{ type: "doctor" | "facility"; id: string } | null>(null);
  const [locErr, setLocErr] = useState("");

  useEffect(() => { reference().then(setRef).catch(() => {}); }, []);

  function locate() {
    setLocErr("");
    if (!navigator.geolocation) { setLocErr("تحديد الموقع غير متاح على هذا الجهاز؛ اختر المحافظة."); return; }
    navigator.geolocation.getCurrentPosition(
      (p) => setOrigin({ ...origin, lat: p.coords.latitude, lon: p.coords.longitude, precise: true }),
      () => setLocErr("تعذّر تحديد موقعك؛ تُحسب المسافات من مركز المحافظة."),
      { timeout: 10000, maximumAge: 300000 });
  }

  if (page?.type === "doctor") return <DoctorPage id={page.id} origin={origin} ref_={ref} onBack={() => setPage(null)} onFacility={(id) => setPage({ type: "facility", id })} />;
  if (page?.type === "facility") return <FacilityPage id={page.id} origin={origin} ref_={ref} onBack={() => setPage(null)} onDoctor={(id) => setPage({ type: "doctor", id })} />;

  const loc = origin.precise ? { lat: origin.lat, lon: origin.lon } : { governorate: origin.governorate };
  return (
    <>
      <div className="c stack" style={{ gap: 8 }}>
        <div className="tabsbar">
          {([["doctors", "الأطباء"], ["places", "المؤسسات"], ["map", "الخريطة"]] as const).map(([k, l]) => (
            <button key={k} className={"tab" + (mode === k ? " on" : "")} onClick={() => setMode(k)}>{l}</button>))}
        </div>
        <div className="row">
          <select value={origin.governorate} onChange={(e) => setOrigin({ lat: null, lon: null, governorate: e.target.value, precise: false })}>
            {Object.keys(GOV_AR).map((g) => <option key={g} value={g}>{govName(g)}</option>)}
          </select>
          <button className={"btn sm" + (origin.precise ? " primary" : "")} onClick={locate}>◎ موقعي</button>
        </div>
        {locErr && <div className="small muted">{locErr}</div>}
        <div className="row wrap" style={{ gap: 6 }}>
          {ACCESS_FILTERS.map((a) => (
            <button key={a} className={"chip " + (access.includes(a) ? "teal" : "gray")} style={{ border: 0, cursor: "pointer" }}
                    onClick={() => setAccess(access.includes(a) ? access.filter((x) => x !== a) : [...access, a])}>
              {access.includes(a) ? "✓ " : ""}{label(ref?.accessibility, a)}</button>))}
        </div>
      </div>
      {mode === "doctors" && <DoctorSearch ref_={ref} loc={loc} access={access} onOpen={(id) => setPage({ type: "doctor", id })} />}
      {mode === "places" && <FacilitySearch ref_={ref} loc={loc} access={access} onOpen={(id) => setPage({ type: "facility", id })} />}
      {mode === "map" && <HealthMap origin={origin} onOpen={(id) => setPage({ type: "facility", id })} />}
      <div className="small muted" style={{ padding: "0 4px" }}>
        المسافة والوقت تقديريان. الترتيب بقواعد معلنة (المسافة، أقرب موعد، التقييم) دون أي إعلان مدفوع.
      </div>
    </>
  );
}

function DoctorSearch({ ref_, loc, access, onOpen }: { ref_: Reference | null; loc: object; access: string[]; onOpen: (id: string) => void }) {
  const [specialty, setSpecialty] = useState("");
  const [sort, setSort] = useState("match");
  const [rows, setRows] = useState<DoctorCard[] | null>(null);
  const [err, setErr] = useState<unknown>(null);
  useEffect(() => {
    setRows(null);
    api<DoctorCard[]>("/directory/practitioners" + qs({ ...loc, specialty, sort, accessible: access.join(",") }))
      .then(setRows).catch(setErr);
  }, [JSON.stringify(loc), specialty, sort, access.join()]); // eslint-disable-line react-hooks/exhaustive-deps
  return (
    <div className="c">
      <div className="row" style={{ marginBottom: 6 }}>
        <select value={specialty} onChange={(e) => setSpecialty(e.target.value)}>
          <option value="">كل الاختصاصات</option>
          {ref_?.specialties.map((s) => <option key={s.code} value={s.code}>{label(ref_.specialties, s.code)}</option>)}
        </select>
        <select value={sort} onChange={(e) => setSort(e.target.value)} style={{ width: 150 }}>
          <option value="match">الأنسب</option><option value="distance">الأقرب</option>
          <option value="soonest">أقرب موعد</option><option value="rating">الأعلى تقييماً</option>
        </select>
      </div>
      <ErrorBox error={err} />
      {rows === null ? <div className="small muted">…</div> : rows.length === 0 ? <div className="small muted">لا نتائج.</div> : rows.map((d) => (
        <div key={d.person_id} className="li" style={{ cursor: "pointer", alignItems: "flex-start" }} onClick={() => onOpen(d.person_id)}>
          <div className="avatar">{d.name_ar.slice(0, 1)}</div>
          <div className="grow">
            <b>د. {d.name_ar}</b> <span className="chip green" title="موثّق من وزارة الصحة">✓</span>
            <div className="small muted">{d.specialties.map((s) => label(ref_?.specialties, s)).join("، ")} · {d.workplaces.map((w) => w.facility_name).join(" · ")}</div>
            <div className="row wrap small" style={{ gap: 8, marginTop: 3 }}>
              {d.nearest_km != null && <span className="num">{d.nearest_km} كم</span>}
              {d.next_slot && <span>أقرب موعد: {fmtDay(d.next_slot)} {fmtSlot(d.next_slot)}</span>}
              <Stars r={d.rating} compact />
            </div>
          </div>
        </div>))}
    </div>
  );
}

function FacilitySearch({ ref_, loc, access, onOpen }: { ref_: Reference | null; loc: object; access: string[]; onOpen: (id: string) => void }) {
  const [kind, setKind] = useState("");
  const [service, setService] = useState("");
  const [rows, setRows] = useState<FacilityCard[] | null>(null);
  const [err, setErr] = useState<unknown>(null);
  useEffect(() => {
    setRows(null);
    api<FacilityCard[]>("/directory/facilities" + qs({ ...loc, kind, service, accessible: access.join(","), limit: 40 }))
      .then(setRows).catch(setErr);
  }, [JSON.stringify(loc), kind, service, access.join()]); // eslint-disable-line react-hooks/exhaustive-deps
  return (
    <div className="c">
      <div className="row" style={{ marginBottom: 6 }}>
        <select value={kind} onChange={(e) => setKind(e.target.value)}>
          <option value="">كل الأنواع</option>
          {Object.entries(KIND).map(([k, [l]]) => <option key={k} value={k}>{l}</option>)}
        </select>
        <select value={service} onChange={(e) => setService(e.target.value)}>
          <option value="">كل الخدمات</option>
          {ref_?.services.map((s) => <option key={s.code} value={s.code}>{label(ref_.services, s.code)}</option>)}
        </select>
      </div>
      <ErrorBox error={err} />
      {rows === null ? <div className="small muted">…</div> : rows.length === 0 ? <div className="small muted">لا نتائج.</div> : rows.map((f) => (
        <div key={f.id} className="li" style={{ cursor: "pointer", alignItems: "flex-start" }} onClick={() => onOpen(f.id)}>
          <div className="avatar" style={{ background: KIND[f.kind]?.[1], color: "#fff" }}>{KIND[f.kind]?.[2]}</div>
          <div className="grow">
            <b>{f.name_ar}</b>{f.emergency_24h && <span className="chip red" style={{ marginInlineStart: 6 }}>24/7</span>}
            <div className="small muted">{KIND[f.kind]?.[0]} · {f.opening_hours}</div>
            <div className="row wrap small" style={{ gap: 8, marginTop: 3 }}>
              {f.distance_km != null && <span className="num">{f.distance_km} كم · {f.eta_minutes} د تقريباً</span>}
              <Stars r={f.rating} compact />
              {f.accessibility.includes("wheelchair") && <span title="مدخل لكراسي المتحركة">♿</span>}
            </div>
          </div>
          <button className="btn sm" onClick={(e) => { e.stopPropagation(); openDirections(f.directions); }}>الاتجاهات</button>
        </div>))}
    </div>
  );
}

function HealthMap({ origin, onOpen }: { origin: Origin; onOpen: (id: string) => void }) {
  const el = useRef<HTMLDivElement>(null);
  const [kinds, setKinds] = useState<string[]>(["hospital", "phc", "clinic", "emergency"]);
  const [pins, setPins] = useState<{ id: string; name_ar: string; kind: string; lat: number; lon: number }[]>([]);
  const [err, setErr] = useState<unknown>(null);
  const map = useRef<L.Map | null>(null);
  const layer = useRef<L.LayerGroup | null>(null);

  useEffect(() => { api<typeof pins>("/directory/map").then(setPins).catch(setErr); }, []);
  useEffect(() => {
    if (!el.current || map.current) return;
    map.current = L.map(el.current, { zoomControl: true }).setView([33.2, 43.9], 6);
    L.tileLayer("https://tile.openstreetmap.org/{z}/{x}/{y}.png", {
      maxZoom: 18, attribution: "© OpenStreetMap contributors" }).addTo(map.current);
    layer.current = L.layerGroup().addTo(map.current);
    return () => { map.current?.remove(); map.current = null; };
  }, []);
  const centre = useMemo<[number, number] | null>(() => (origin.precise && origin.lat != null && origin.lon != null ? [origin.lat, origin.lon] : null), [origin]);
  useEffect(() => {
    const g = layer.current;
    if (!g || !map.current) return;
    g.clearLayers();
    for (const p of pins.filter((x) => kinds.includes(x.kind))) {
      L.circleMarker([p.lat, p.lon], { radius: 7, color: "#fff", weight: 2, fillColor: KIND[p.kind]?.[1] ?? "#555", fillOpacity: 0.95 })
        .bindTooltip(p.name_ar).on("click", () => onOpen(p.id)).addTo(g);
    }
    if (centre) {
      L.circleMarker(centre, { radius: 8, color: "#1a73e8", weight: 3, fillColor: "#fff", fillOpacity: 1 }).bindTooltip("موقعي").addTo(g);
      map.current.setView(centre, 12);
    }
  }, [pins, kinds.join(), centre]); // eslint-disable-line react-hooks/exhaustive-deps
  return (
    <div className="c" style={{ padding: 8 }}>
      <div className="row wrap" style={{ gap: 6, marginBottom: 6 }}>
        {Object.entries(KIND).map(([k, [l, col]]) => (
          <button key={k} className="chip" style={{ border: 0, cursor: "pointer", background: kinds.includes(k) ? col : "#eef1f4", color: kinds.includes(k) ? "#fff" : "var(--ink2)" }}
                  onClick={() => setKinds(kinds.includes(k) ? kinds.filter((x) => x !== k) : [...kinds, k])}>{l}</button>))}
      </div>
      <ErrorBox error={err} />
      <div ref={el} dir="ltr" style={{ height: 420, borderRadius: 10, overflow: "hidden" }} />
      <div className="small muted" style={{ marginTop: 4 }}>تظهر المواقع التي اعتمدتها الجهة المختصة فقط. اضغط على نقطة لفتح صفحة المؤسسة.</div>
    </div>
  );
}

// ------------------------------------------------------------------ pages --

function RatingDims({ r }: { r: Rating }) {
  if (!r.shown) return <div className="small muted">تقييمات غير كافية بعد. يظهر المعدل بعد {r.min_shown} زيارات مقيَّمة على الأقل.</div>;
  const dims: [string, number | null][] = [["التعامل", r.courtesy], ["الشرح الطبي", r.explanation], ["الانتظار", r.waiting], ["جودة الخدمة", r.service]];
  return (
    <div className="stack" style={{ gap: 4 }}>
      <div className="row"><b style={{ fontSize: 22 }} className="num">★ {r.overall}</b><span className="small muted">من 5 · {r.count} زيارة مقيَّمة</span></div>
      {dims.map(([l, v]) => (
        <div key={l} className="row small"><span style={{ width: 90 }}>{l}</span>
          <div className="grow" style={{ height: 6, background: "#eef1f4", borderRadius: 3 }}><div style={{ width: `${((v ?? 0) / 5) * 100}%`, height: 6, background: "var(--amber)", borderRadius: 3 }} /></div>
          <span className="num" style={{ width: 28 }}>{v}</span></div>))}
      <div className="small muted">من مرضى أكملوا زيارة فعلية عبر SSBN. لا يُعرض اسم من قيّم.</div>
    </div>
  );
}

function Comments({ items }: { items: { text: string; month: string; overall: number }[] }) {
  if (!items.length) return null;
  return <div className="c"><h4>تجارب المرضى</h4>{items.map((c, i) => (
    <div key={i} className="li"><span className="chip amber num">★ {c.overall}</span><span className="grow">{c.text}</span><span className="small muted num">{c.month}</span></div>))}</div>;
}

interface DoctorPageData { person_id: string; name_ar: string; name_latin: string | null; specialties: string[];
  qualifications: { kind: string; title: string | null; issuer: string; year: number | null; valid_until: string | null }[];
  workplaces: { assignment_id: string; specialty: string | null; facility: FacilityCard; next_slot: string | null;
    schedule: { weekdays: number[]; from: string; to: string }[] }[];
  rating: Rating; comments: { text: string; month: string; overall: number }[] }

const WD_AR = ["الاثنين", "الثلاثاء", "الأربعاء", "الخميس", "الجمعة", "السبت", "الأحد"];

function DoctorPage({ id, origin, ref_, onBack, onFacility }: { id: string; origin: Origin; ref_: Reference | null; onBack: () => void; onFacility: (id: string) => void }) {
  const [d, setD] = useState<DoctorPageData | null>(null);
  const [err, setErr] = useState<unknown>(null);
  const [book, setBook] = useState<DoctorPageData["workplaces"][0] | null>(null);
  useEffect(() => {
    api<DoctorPageData>(`/directory/practitioners/${id}` + qs(origin.precise ? { lat: origin.lat, lon: origin.lon } : {})).then(setD).catch(setErr);
  }, [id]); // eslint-disable-line react-hooks/exhaustive-deps
  return (
    <>
      <button className="btn sm" onClick={onBack} style={{ alignSelf: "flex-start" }}>‹ رجوع</button>
      <ErrorBox error={err} />
      {d && <>
        <div className="c">
          <div className="row"><div className="avatar" style={{ width: 52, height: 52, fontSize: 20 }}>{d.name_ar.slice(0, 1)}</div>
            <div><div style={{ fontSize: 18, fontWeight: 700 }}>د. {d.name_ar}</div>
              <div className="small muted">{d.specialties.map((s) => label(ref_?.specialties, s)).join("، ")}</div>
              <span className="chip green">✓ ملف مهني موثّق من وزارة الصحة</span></div></div>
        </div>
        <div className="c"><h4>الشهادات والترخيص</h4>
          {d.qualifications.map((q, i) => (
            <div key={i} className="li">
              {q.kind === "practice_license"
                ? <><b>إجازة ممارسة المهنة</b><span className="grow" /><span className="chip green">سارية حتى <span className="num">{q.valid_until}</span></span></>
                : <><b>{q.title}</b><span className="grow" /><span className="small muted">{q.issuer.replace(/^SYN /, "")} {q.year ? `· ${q.year}` : ""}</span></>}
            </div>))}
        </div>
        {d.workplaces.map((w) => (
          <div key={w.assignment_id} className="c">
            <div className="row"><h4 className="grow" style={{ cursor: "pointer" }} onClick={() => onFacility(w.facility.id)}>{w.facility.name_ar} ‹</h4>
              <span className="chip gray">{KIND[w.facility.kind]?.[0]}</span></div>
            <div className="small">{w.facility.address ?? "العنوان قيد التحقق"}</div>
            <div className="small muted">{w.schedule.map((s) => `${s.weekdays.map((x) => WD_AR[x]).join("، ")} ${s.from}–${s.to}`).join(" · ")}</div>
            <div className="row wrap" style={{ marginTop: 8 }}>
              {w.next_slot && <button className="btn primary sm" onClick={() => setBook(w)}>احجز موعداً</button>}
              <button className="btn sm" onClick={() => openDirections(w.facility.directions)}>الاتجاهات</button>
              {w.facility.distance_km != null && <span className="small num">{w.facility.distance_km} كم · {w.facility.eta_minutes} د تقريباً</span>}
            </div>
          </div>))}
        <div className="c"><h4>تقييم المرضى</h4><RatingDims r={d.rating} /></div>
        <Comments items={d.comments} />
      </>}
      {book && d && <BookModal doctor={d.name_ar} place={book} onClose={() => setBook(null)} />}
    </>
  );
}

function BookModal({ doctor, place, onClose }: { doctor: string; place: { assignment_id: string; facility: FacilityCard }; onClose: () => void }) {
  const { me } = useSession();
  const [slots, setSlots] = useState<string[] | null>(null);
  const [pick, setPick] = useState<string | null>(null);
  const [who, setWho] = useState("");
  const [reason, setReason] = useState("");
  const [err, setErr] = useState<unknown>(null);
  const [done, setDone] = useState(false);
  useEffect(() => { api<string[]>(`/directory/assignments/${place.assignment_id}/slots?days=7`).then(setSlots).catch(setErr); }, [place.assignment_id]);
  const days = useMemo(() => {
    const m = new Map<string, string[]>();
    for (const s of slots ?? []) m.set(dayKey(s), [...(m.get(dayKey(s)) ?? []), s]);
    return [...m.values()];
  }, [slots]);
  async function confirm() {
    try { await api("/appointments", { body: { assignment_id: place.assignment_id, start_at: pick, reason: reason || null, patient_id: who || null } }); setDone(true); }
    catch (e) { setErr(e); }
  }
  return (
    <Modal title={`موعد مع د. ${doctor}`} onClose={onClose}>
      {done ? <div className="stack"><div className="ok">تم الحجز: {pick && `${fmtDay(pick)} ${fmtSlot(pick)}`} · {place.facility.name_ar}</div>
        <button className="btn" onClick={onClose}>تم</button></div> : (
        <div className="stack">
          <div className="small muted">{place.facility.name_ar} · {place.facility.address}</div>
          {me.wards.length > 0 && <div><label>الموعد لـ</label><select value={who} onChange={(e) => setWho(e.target.value)}>
            <option value="">لي</option>{me.wards.map((w) => <option key={w.person_id} value={w.person_id}>{w.name_ar}</option>)}</select></div>}
          <div style={{ maxHeight: 260, overflow: "auto" }} className="stack">
            {slots === null ? "…" : days.length === 0 ? <div className="small muted">لا مواعيد متاحة خلال أسبوع.</div> : days.map((d) => (
              <div key={d[0]}><div className="small"><b>{fmtDay(d[0])}</b></div>
                <div className="row wrap" style={{ gap: 6, marginTop: 4 }}>{d.map((s) => (
                  <button key={s} className={"btn sm" + (pick === s ? " primary" : "")} onClick={() => setPick(s)}><span className="num">{fmtSlot(s)}</span></button>))}</div></div>))}
          </div>
          <div><label>سبب الزيارة (اختياري)</label><input value={reason} onChange={(e) => setReason(e.target.value)} /></div>
          <ErrorBox error={err} />
          <div className="row"><button className="btn primary" disabled={!pick} onClick={confirm}>تأكيد الحجز</button><button className="btn" onClick={onClose}>إلغاء</button></div>
        </div>)}
    </Modal>
  );
}

interface FacilityPageData extends FacilityCard {
  doctors: { person_id: string; name_ar: string; specialty: string | null }[];
  comments: { text: string; month: string; overall: number }[] }

function FacilityPage({ id, origin, ref_, onBack, onDoctor }: { id: string; origin: Origin; ref_: Reference | null; onBack: () => void; onDoctor: (id: string) => void }) {
  const [f, setF] = useState<FacilityPageData | null>(null);
  const [err, setErr] = useState<unknown>(null);
  useEffect(() => {
    api<FacilityPageData>(`/directory/facilities/${id}` + qs(origin.precise ? { lat: origin.lat, lon: origin.lon } : {})).then(setF).catch(setErr);
  }, [id]); // eslint-disable-line react-hooks/exhaustive-deps
  return (
    <>
      <button className="btn sm" onClick={onBack} style={{ alignSelf: "flex-start" }}>‹ رجوع</button>
      <ErrorBox error={err} />
      {f && <>
        <div className="c">
          <div className="row"><div className="avatar" style={{ background: KIND[f.kind]?.[1], color: "#fff" }}>{KIND[f.kind]?.[2]}</div>
            <div><div style={{ fontSize: 17, fontWeight: 700 }}>{f.name_ar}</div>
              <div className="small muted">{KIND[f.kind]?.[0]} · {govName(f.governorate)} · {f.opening_hours}</div></div></div>
          <div className="small" style={{ marginTop: 8 }}>{f.address ?? "العنوان قيد التحقق"}
            {f.location_verified && <span className="chip green" style={{ marginInlineStart: 6 }}>✓ عنوان معتمد</span>}
            {f.address_update_pending && <span className="chip amber" style={{ marginInlineStart: 6 }}>تحديث العنوان قيد التحقق</span>}</div>
          <div className="row wrap" style={{ marginTop: 8 }}>
            <button className="btn primary sm" onClick={() => openDirections(f.directions)}>الاتجاهات</button>
            {f.phone && <a className="btn sm" href={`tel:${f.phone}`}>اتصال</a>}
            {f.distance_km != null && <span className="small num">{f.distance_km} كم · {f.eta_minutes} د تقريباً</span>}
          </div>
        </div>
        <div className="c"><h4>الخدمات</h4><div className="row wrap" style={{ gap: 6 }}>{f.services.map((s) => <span key={s} className="chip teal">{label(ref_?.services, s)}</span>)}</div></div>
        <div className="c"><h4>تسهيلات ذوي الإعاقة وكبار السن</h4>
          {f.accessibility.length ? <div className="row wrap" style={{ gap: 6 }}>{f.accessibility.map((s) => <span key={s} className="chip blue">{label(ref_?.accessibility, s)}</span>)}</div>
            : <div className="small muted">لم تُسجَّل تسهيلات.</div>}</div>
        {f.doctors.length > 0 && <div className="c"><h4>الأطباء</h4>{f.doctors.map((d) => (
          <div key={d.person_id} className="li" style={{ cursor: "pointer" }} onClick={() => onDoctor(d.person_id)}>
            <div className="avatar">{d.name_ar.slice(0, 1)}</div><b>د. {d.name_ar}</b><span className="small muted">{label(ref_?.specialties, d.specialty)}</span><span className="grow" /><span className="muted">‹</span></div>))}</div>}
        <div className="c"><h4>تقييم المؤسسة</h4><RatingDims r={f.rating} /></div>
        <Comments items={f.comments} />
      </>}
    </>
  );
}
