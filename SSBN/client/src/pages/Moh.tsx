// Ministry of Health officer portal: professional credentialing, identity
// verification, insurance card, and verification of workplace addresses.
import { useEffect, useState } from "react";
import { api, ApiError, type Patient } from "../api";
import { ErrorBox, Shell, fmtDate, fmtTime } from "../components/ui";
import { roleName, t } from "../i18n";
import { DOC_KIND, STATE, govName, label, reference, type Reference } from "../labels";

interface Facility { id: string; code: string; name_ar: string; governorate: string; authority: string; kind: string }
interface QueueRow { id: string; role: string; specialty: string | null; state: string; name_ar: string; health_id: string;
  facility_id: string | null; opened_at: string }
interface Doc { id: string; kind: string; title: string | null; reference: string; issuer: string; issued_on: string | null;
  expires_on: string | null; status: string; verification_method: string | null; verification_ref: string | null;
  rejection_reason: string | null }
interface Detail { assignment: { id: string; role: string; specialty: string | null; state: string; license_number: string | null;
    requested_by: string | null; approved_by: string | null; valid_until: string | null; revoked_reason: string | null };
  person: { id: string; health_id: string; name_ar: string; verification_level: string };
  facility: { id: string; code: string; name_ar: string } | null; documents: Doc[];
  check: { required: string[]; missing: string[]; complete: boolean; valid_until: string | null } }

const StateChip = ({ s }: { s: string }) => <span className={`chip ${STATE[s]?.[1] ?? "gray"}`}>{STATE[s]?.[0] ?? s}</span>;
const STEPS = ["pending", "documents_verified", "professionally_approved", "active"];

export function MohRegistrar() {
  const [view, setView] = useState("queue");
  const [open, setOpen] = useState<string | null>(null);
  const [pending, setPending] = useState(0);
  const [addr, setAddr] = useState(0);
  useEffect(() => {
    api<QueueRow[]>("/credentialing/queue").then((r) => setPending(r.filter((x) => x.state !== "active" && x.state !== "revoked").length)).catch(() => {});
    api<unknown[]>("/location-changes").then((r) => setAddr(r.length)).catch(() => {});
  }, [view, open]);
  return (
    <Shell title={view === "addresses" ? t("addressChanges") : view === "person" ? "الأشخاص والأدوار" : t("credentialing")}
           subtitle={roleName("moh_registrar")} active={view} onNav={(k) => { setView(k); setOpen(null); }}
           nav={[{ key: "queue", label: t("credentialing"), badge: pending }, { key: "person", label: "الأشخاص والأدوار" },
                 { key: "addresses", label: t("addressChanges"), badge: addr }]}
           footer="لا يُفعَّل أي حساب مهني دون وثائق متحقق منها لدى الجهة المصدرة وموافقة موظف ثانٍ">
      {view === "queue" && (open ? <Application id={open} onBack={() => setOpen(null)} /> : <Queue onOpen={setOpen} />)}
      {view === "person" && <People onOpenApplication={(id) => { setView("queue"); setOpen(id); }} />}
      {view === "addresses" && <Addresses />}
    </Shell>
  );
}

function Queue({ onOpen }: { onOpen: (id: string) => void }) {
  const [rows, setRows] = useState<QueueRow[] | null>(null);
  const [filter, setFilter] = useState("pending");
  const [err, setErr] = useState<unknown>(null);
  const [ref, setRef] = useState<Reference | null>(null);
  useEffect(() => { reference().then(setRef).catch(() => {}); }, []);
  useEffect(() => { setRows(null); api<QueueRow[]>(`/credentialing/queue${filter ? `?status=${filter}` : ""}`).then(setRows).catch(setErr); }, [filter]);
  return (
    <div className="content" style={{ gridTemplateColumns: "1fr" }}>
      <div className="card">
        <div className="sec-h">
          <div className="tabsbar">
            {["pending", "documents_verified", "professionally_approved", "active", "suspended", "expired", ""].map((s) => (
              <button key={s} className={"tab" + (filter === s ? " on" : "")} onClick={() => setFilter(s)}>{s ? STATE[s][0] : "الكل"}</button>))}
          </div>
        </div>
        <table><thead><tr><th>الاسم</th><th>الدور</th><th>الحالة</th><th>فُتح</th></tr></thead><tbody>
          {rows === null ? <tr><td>…</td></tr> : rows.length === 0 ? <tr><td colSpan={4} className="empty">{t("none")}</td></tr> : rows.map((r) => (
            <tr key={r.id} style={{ cursor: "pointer" }} onClick={() => onOpen(r.id)}>
              <td><b>{r.name_ar}</b><div className="small muted num">{r.health_id}</div></td>
              <td>{roleName(r.role)} {r.specialty && <span className="small muted">· {label(ref?.specialties, r.specialty)}</span>}</td>
              <td><StateChip s={r.state} /></td><td className="small">{fmtDate(r.opened_at)}</td></tr>))}
        </tbody></table>
        <ErrorBox error={err} />
      </div>
    </div>
  );
}

function Application({ id, onBack }: { id: string; onBack: () => void }) {
  const [d, setD] = useState<Detail | null>(null);
  const [err, setErr] = useState<unknown>(null);
  const [msg, setMsg] = useState("");
  const [confirm, setConfirm] = useState<Record<string, string>>({});
  const [nd, setNd] = useState({ kind: "practice_license", title: "", reference: "", issuer: "", issued_on: "", expires_on: "" });
  const load = () => api<Detail>(`/roles/${id}/credentials`).then(setD).catch(setErr);
  useEffect(() => { load(); }, [id]); // eslint-disable-line react-hooks/exhaustive-deps
  const run = (p: Promise<unknown>, m: string) => p.then(() => { setErr(null); setMsg(m); load(); }).catch((e) => { setMsg(""); setErr(e); });
  if (!d) return <div className="content"><ErrorBox error={err} /></div>;
  const a = d.assignment;
  const step = STEPS.indexOf(a.state === "expired" ? "active" : a.state);
  return (
    <div className="content" style={{ gridTemplateColumns: "1fr 340px" }}>
      <div className="stack">
        <button className="btn sm" style={{ alignSelf: "flex-start" }} onClick={onBack}>‹ رجوع</button>
        <div className="card pad">
          <div className="row wrap"><b style={{ fontSize: 17 }}>{d.person.name_ar}</b><span className="num muted">{d.person.health_id}</span>
            <StateChip s={a.state} /></div>
          <div className="small muted" style={{ marginTop: 4 }}>{roleName(a.role)} {a.specialty ? `· ${a.specialty.replace(/_/g, " ")}` : ""} · {d.facility?.name_ar ?? "—"}
            {a.valid_until && <> · صالح حتى <span className="num">{a.valid_until}</span></>}</div>
          <div className="row" style={{ marginTop: 12, gap: 4 }}>
            {STEPS.map((s, i) => (
              <div key={s} className="grow" style={{ textAlign: "center" }}>
                <div style={{ height: 6, borderRadius: 3, background: i <= step && step >= 0 ? "var(--teal)" : "#e3e8ec" }} />
                <div className="small" style={{ marginTop: 4, color: i <= step && step >= 0 ? "var(--teal)" : "var(--ink3)" }}>{STATE[s][0]}</div></div>))}
          </div>
          {a.revoked_reason && <div className="warn" style={{ marginTop: 8 }}>{a.revoked_reason}</div>}
        </div>

        <div className="card">
          <div className="sec-h"><h2>الوثائق</h2>
            <span className="small muted">مطلوب: {d.check.required.map((k) => DOC_KIND[k]).join("، ")}</span></div>
          <table><tbody>
            {d.documents.map((doc) => (
              <tr key={doc.id}>
                <td><b>{DOC_KIND[doc.kind] ?? doc.kind}</b>{doc.title && <div className="small">{doc.title}</div>}
                  <div className="small muted">{doc.issuer} · <span className="num" dir="ltr">{doc.reference}</span>
                    {doc.expires_on && <> · ينتهي <span className="num">{doc.expires_on}</span></>}</div>
                  {doc.kind === "employment_letter" && <div className="small" style={{ color: "var(--amber)" }}>كتاب التعيين لا يُغني عن إجازة الممارسة.</div>}</td>
                <td>{doc.status === "verified" ? <span className="chip green">✓ {doc.verification_method === "registry_check" ? "سجل الجهة المصدرة" : "تأكيد خطي"}</span>
                  : doc.status === "rejected" ? <span className="chip red" title={doc.rejection_reason ?? ""}>مرفوضة</span>
                  : <span className="chip amber">بانتظار التحقق</span>}</td>
                <td>{doc.status === "submitted" && (
                  <div className="stack" style={{ gap: 4 }}>
                    <div className="row">
                      <button className="btn primary sm" onClick={() => run(api(`/credential-documents/${doc.id}/verify`, { body: { method: "registry_check" } }), "تم التحقق من السجل.")}>تحقق من السجل</button>
                      <button className="btn sm" onClick={() => { const r = prompt("سبب الرفض"); if (r) run(api(`/credential-documents/${doc.id}/reject`, { body: { reason: r } }), "رُفضت الوثيقة."); }}>رفض</button>
                    </div>
                    <div className="row"><input placeholder="رقم التأكيد الخطي" value={confirm[doc.id] ?? ""} onChange={(e) => setConfirm({ ...confirm, [doc.id]: e.target.value })} />
                      <button className="btn sm" disabled={!confirm[doc.id]} onClick={() => run(api(`/credential-documents/${doc.id}/verify`, { body: { method: "issuer_confirmation", confirmation_ref: confirm[doc.id] } }), "سُجّل التأكيد.")}>تأكيد خطي</button></div>
                  </div>)}</td>
              </tr>))}
          </tbody></table>
          {d.check.missing.length > 0 && <div className="pad small" style={{ color: "var(--red)" }}>ناقص أو غير متحقق منه: {d.check.missing.map((k) => DOC_KIND[k]).join("، ")}</div>}
        </div>

        <div className="card pad stack">
          <b>إضافة وثيقة (أو تجديدها)</b>
          <div className="grid2">
            <div><label>النوع</label><select value={nd.kind} onChange={(e) => setNd({ ...nd, kind: e.target.value })}>
              {Object.entries(DOC_KIND).map(([k, l]) => <option key={k} value={k}>{l}</option>)}</select></div>
            <div><label>الجهة المصدرة</label><input value={nd.issuer} onChange={(e) => setNd({ ...nd, issuer: e.target.value })} /></div>
            <div><label>رقم الوثيقة</label><input dir="ltr" value={nd.reference} onChange={(e) => setNd({ ...nd, reference: e.target.value })} placeholder="SYN-..." /></div>
            <div><label>العنوان (مثل MBChB)</label><input value={nd.title} onChange={(e) => setNd({ ...nd, title: e.target.value })} /></div>
            <div><label>تاريخ الإصدار</label><input type="date" value={nd.issued_on} onChange={(e) => setNd({ ...nd, issued_on: e.target.value })} /></div>
            <div><label>تاريخ الانتهاء</label><input type="date" value={nd.expires_on} onChange={(e) => setNd({ ...nd, expires_on: e.target.value })} /></div>
          </div>
          <div><button className="btn" disabled={nd.reference.length < 3 || nd.issuer.length < 2}
            onClick={() => run(api(`/roles/${id}/documents`, { body: { ...nd, title: nd.title || null, issued_on: nd.issued_on || null, expires_on: nd.expires_on || null } })
              .then(() => setNd({ ...nd, reference: "", title: "" })), "أُضيفت الوثيقة.")}>إضافة</button></div>
        </div>
      </div>

      <div className="stack">
        <div className="card pad stack">
          <b>الخطوة التالية</b>
          {a.state === "pending" && <div className="small muted">تحقق من كل الوثائق المطلوبة لدى الجهات المصدرة. صورة الشهادة وحدها لا تكفي.</div>}
          {a.state === "documents_verified" && <>
            <div className="small muted">الموافقة المهنية يمنحها موظف غير الذي فتح الطلب.</div>
            <button className="btn primary" onClick={() => run(api(`/roles/${id}/approve`, { body: {} }), "تمت الموافقة المهنية.")}>منح الموافقة المهنية</button></>}
          {(a.state === "professionally_approved" || a.state === "suspended" || a.state === "expired") && <>
            <div className="small muted">{a.state === "professionally_approved" ? "التفعيل يفتح البوابة والصلاحيات." : "إعادة التفعيل تتطلب وثائق سارية."}</div>
            <button className="btn primary" onClick={() => run(api(`/roles/${id}/activate`, { body: {} }), "الحساب مفعّل.")}>{a.state === "professionally_approved" ? "تفعيل الحساب" : "إعادة التفعيل"}</button></>}
          {a.state === "active" && <button className="btn danger" onClick={() => { const r = prompt("سبب الإيقاف"); if (r) run(api(`/roles/${id}/revoke`, { body: { reason: r, status: "suspended" } }), "أُوقف الحساب."); }}>إيقاف الحساب</button>}
          {a.state !== "revoked" && <button className="btn" style={{ color: "var(--red)" }} onClick={() => { const r = prompt("سبب الإلغاء"); if (r) run(api(`/roles/${id}/revoke`, { body: { reason: r, status: "revoked" } }), "أُلغي."); }}>إلغاء نهائي</button>}
          <ErrorBox error={err} />
          {msg && <div className="ok">{msg}</div>}
        </div>
        <div className="card pad small muted">
          كل خطوة تُسجَّل في سجل التدقيق مع اسم الموظف ووقتها. لا يستطيع أي شخص التصرف في طلبه الخاص.
        </div>
      </div>
    </div>
  );
}

function People({ onOpenApplication }: { onOpenApplication: (id: string) => void }) {
  const [facilities, setFacilities] = useState<Facility[]>([]);
  const [ref, setRef] = useState<Reference | null>(null);
  const [q, setQ] = useState("");
  const [p, setP] = useState<Patient | null>(null);
  const [roles, setRoles] = useState<{ id: string; role: string; specialty: string | null; facility_id: string | null; state: string }[]>([]);
  const [err, setErr] = useState<unknown>(null);
  const [msg, setMsg] = useState("");
  const [civil, setCivil] = useState("");
  const [g, setG] = useState({ role: "doctor", specialty: "", facility_id: "", license_number: "", evidence_ref: "" });
  useEffect(() => { api<Facility[]>("/facilities").then(setFacilities).catch(() => {}); reference().then(setRef).catch(() => {}); }, []);
  const loadRoles = (id: string) => api<typeof roles>(`/persons/${id}/roles`).then(setRoles).catch(setErr);
  async function find() {
    setErr(null); setMsg("");
    try { const r = await api<Patient[]>(`/patients?health_id=${encodeURIComponent(q)}`); if (!r.length) throw new ApiError(404, "nf", "—", null); setP(r[0]); loadRoles(r[0].id); }
    catch (e) { setErr(e); }
  }
  const run = (pr: Promise<unknown>, m: string) => pr.then(() => { setMsg(m); setErr(null); if (p) loadRoles(p.id); }).catch(setErr);
  return (
    <div className="content" style={{ gridTemplateColumns: "minmax(0,900px)" }}>
      <div className="stack">
        <div className="card pad"><label>{t("findPatient")}</label>
          <div className="row"><input dir="ltr" value={q} onChange={(e) => setQ(e.target.value)} onKeyDown={(e) => e.key === "Enter" && find()} placeholder="9xxx-xxxx-xxxx" />
            <button className="btn primary" onClick={find}>{t("search")}</button></div></div>
        {p && <>
          <div className="card pad stack">
            <div className="row wrap"><b style={{ fontSize: 16 }}>{p.name_ar}</b><span className="num muted">{p.health_id}</span>
              <span className={`chip ${p.verification_level === "verified" ? "green" : "amber"}`}>{p.verification_level === "verified" ? "هوية موثقة" : "هوية مؤقتة"}</span></div>
            {p.verification_level !== "verified" && <div className="row"><input dir="ltr" value={civil} onChange={(e) => setCivil(e.target.value)} placeholder="SYN0123456789" />
              <button className="btn" onClick={() => api<Patient>(`/persons/${p.id}/verify`, { body: { civil_id: civil } }).then((x) => { setP(x); setMsg("وُثّقت الهوية."); }).catch(setErr)}>توثيق بالبطاقة الوطنية</button></div>}
            <div className="row"><button className="btn" onClick={() => run(api(`/persons/${p.id}/insurance`, { body: {} }), "صدرت بطاقة الضمان.")}>{t("issueCard")}</button>
              <span className="small muted">{t("coverageNote")}</span></div>
          </div>
          <div className="card"><div className="sec-h"><h2>الأدوار المهنية</h2></div>
            <table><tbody>
              {roles.length === 0 && <tr><td className="empty">{t("none")}</td></tr>}
              {roles.map((r) => (
                <tr key={r.id} style={{ cursor: "pointer" }} onClick={() => onOpenApplication(r.id)}>
                  <td>{roleName(r.role)} {r.specialty && <span className="small muted">· {label(ref?.specialties, r.specialty)}</span>}</td>
                  <td>{facilities.find((f) => f.id === r.facility_id)?.name_ar ?? "—"}</td><td><StateChip s={r.state} /></td><td className="muted">‹</td></tr>))}
            </tbody></table></div>
          <div className="card pad stack">
            <b>فتح طلب اعتماد مهني</b>
            <div className="small muted">يبدأ الطلب بحالة "قيد مراجعة الوثائق"، ولا تُفتح البوابة إلا بعد التحقق والموافقة والتفعيل.</div>
            <div className="grid2">
              <div><label>الدور</label><select value={g.role} onChange={(e) => setG({ ...g, role: e.target.value })}>
                {["doctor", "nurse", "lab_tech", "pharmacist", "registrar", "trainer"].map((r) => <option key={r} value={r}>{roleName(r)}</option>)}</select></div>
              <div><label>الاختصاص</label><select value={g.specialty} onChange={(e) => setG({ ...g, specialty: e.target.value })}>
                <option value="">—</option>{ref?.specialties.map((s) => <option key={s.code} value={s.code}>{label(ref.specialties, s.code)}</option>)}</select></div>
              <div><label>مكان العمل</label><select value={g.facility_id} onChange={(e) => setG({ ...g, facility_id: e.target.value })}>
                <option value="">—</option>{facilities.map((f) => <option key={f.id} value={f.id}>{f.code} · {f.name_ar}</option>)}</select></div>
              <div><label>رقم الترخيص</label><input dir="ltr" value={g.license_number} onChange={(e) => setG({ ...g, license_number: e.target.value })} /></div>
            </div>
            <div><label>رقم الكتاب الرسمي / القرار الوزاري</label><input value={g.evidence_ref} onChange={(e) => setG({ ...g, evidence_ref: e.target.value })} /></div>
            <div><button className="btn primary" disabled={g.evidence_ref.length < 3}
              onClick={() => api<{ id: string }>(`/persons/${p.id}/roles`, { body: { ...g, specialty: g.specialty || null, facility_id: g.facility_id || null, license_number: g.license_number || null } })
                .then((r) => onOpenApplication(r.id)).catch(setErr)}>فتح الطلب وإضافة الوثائق</button></div>
          </div>
        </>}
        <ErrorBox error={err} />
        {msg && <div className="ok">{msg}</div>}
      </div>
    </div>
  );
}

interface LocChange { facility_id: string; code: string; name_ar: string; governorate: string;
  current: { address: string | null; lat: number | null; lon: number | null; verified: boolean };
  requested: { address: string; lat: number; lon: number; evidence_ref: string; requested_at: string } }

function Addresses() {
  const [rows, setRows] = useState<LocChange[]>([]);
  const [err, setErr] = useState<unknown>(null);
  const load = () => api<LocChange[]>("/location-changes").then(setRows).catch(setErr);
  useEffect(() => { load(); }, []);
  const decide = (id: string, approve: boolean) => api(`/facilities/${id}/location-change/decision`, { body: { approve } }).then(load).catch(setErr);
  return (
    <div className="content" style={{ gridTemplateColumns: "minmax(0,1000px)" }}>
      <div className="card">
        <div className="sec-h"><h2>{t("addressChanges")}</h2><span className="small muted">لا يُعرض عنوان للجمهور قبل اعتماده. يبقى العنوان المعتمد السابق ظاهراً حتى البت.</span></div>
        <table><thead><tr><th>المؤسسة</th><th>العنوان الحالي</th><th>العنوان المطلوب</th><th>السند</th><th></th></tr></thead><tbody>
          {rows.length === 0 && <tr><td colSpan={5} className="empty">{t("none")}</td></tr>}
          {rows.map((r) => (
            <tr key={r.facility_id}>
              <td><b>{r.name_ar}</b><div className="small muted">{govName(r.governorate)} · {r.code}</div></td>
              <td className="small">{r.current.address ?? "—"}</td>
              <td className="small">{r.requested.address}<div className="muted num" dir="ltr">{r.requested.lat}, {r.requested.lon}</div>
                <a className="small" href={`https://www.openstreetmap.org/?mlat=${r.requested.lat}&mlon=${r.requested.lon}#map=17/${r.requested.lat}/${r.requested.lon}`} target="_blank" rel="noreferrer">عرض على الخريطة</a></td>
              <td className="small num" dir="ltr">{r.requested.evidence_ref}<div className="muted">{fmtTime(r.requested.requested_at)}</div></td>
              <td><div className="row"><button className="btn primary sm" onClick={() => decide(r.facility_id, true)}>اعتماد</button>
                <button className="btn sm" onClick={() => decide(r.facility_id, false)}>رفض</button></div></td>
            </tr>))}
        </tbody></table>
        <ErrorBox error={err} />
      </div>
    </div>
  );
}
