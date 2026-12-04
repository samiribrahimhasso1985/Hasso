import { useEffect, useState } from "react";
import { api, type PatientRecord } from "../api";
import { ErrorBox, LangSwitch, Modal, PortalSwitch, fmtDate, fmtTime, interpChip } from "../components/ui";
import { fmtDay, fmtSlot, openDirections } from "../labels";
import Directory from "./Directory";
import { roleName, t } from "../i18n";
import { useSession } from "../session";

interface Insurance { card_number: string; issuer: string; status: string; issued_at: string; coverage_note: string; is_synthetic: boolean }
interface AccessRow { at: string; role: string; facility: string | null; action: string; purpose: string | null }

export default function Citizen() {
  const { me, signOut, refresh } = useSession();
  const [tab, setTab] = useState("home");
  const [rec, setRec] = useState<PatientRecord | null>(null);
  const [ins, setIns] = useState<Insurance | null | undefined>(undefined);
  const [err, setErr] = useState<unknown>(null);

  useEffect(() => {
    api<PatientRecord>("/me/record").then(setRec).catch(setErr);
    api<Insurance | null>("/me/insurance").then(setIns).catch(() => setIns(null));
  }, []);

  const tabs: [string, string][] = [["home", t("home")], ["directory", t("directory")], ["file", t("myFile")],
    ["results", t("results")], ["family", t("family")]];

  return (
    <div className="mobile">
      <div className="m-head">
        <div className="avatar">{me.name_ar.slice(0, 1)}</div>
        <div><div className="small muted">{t("hello")}</div><b>{me.name_ar}</b></div>
        <div className="grow" />
        <LangSwitch onChange={refresh} />
      </div>
      <div className="row wrap" style={{ padding: "0 14px 8px", gap: 6 }}>
        <span className="synthetic">{t("synthetic")}</span>
        {me.portals.filter((p) => p.usable).length > 1 && <PortalSwitch />}
        <button className="btn sm" onClick={signOut}>{t("signOut")}</button>
      </div>
      <div className="m-body">
        <ErrorBox error={err} />
        {tab === "home" && <Home rec={rec} ins={ins} onResults={() => setTab("results")} onFind={() => setTab("directory")} />}
        {tab === "directory" && <Directory homeGovernorate={rec?.patient.governorate ?? null} />}
        {tab === "file" && rec && <><FileView rec={rec} /><AccessLog /></>}
        {tab === "results" && rec && <Results rec={rec} />}
        {tab === "family" && <Family />}
      </div>
      <nav className="m-nav">
        {tabs.map(([k, l]) => (
          <button key={k} className={tab === k ? "on" : ""} onClick={() => setTab(k)}><i />{l}</button>))}
      </nav>
    </div>
  );
}

function Home({ rec, ins, onResults, onFind }: { rec: PatientRecord | null; ins: Insurance | null | undefined; onResults: () => void; onFind: () => void }) {
  const { me } = useSession();
  const recent = rec?.observations.filter((o) => o.released_at && Date.now() - new Date(o.released_at).getTime() < 30 * 864e5) ?? [];
  return (
    <>
      <div className="idcard">
        <div className="small" style={{ opacity: 0.85 }}>{t("myHealthFile")}</div>
        <div className="n num">{me.health_id}</div>
        <div className="row" style={{ justifyContent: "space-between", marginTop: 8, fontSize: 12, opacity: 0.9 }}>
          <span>{rec?.patient.governorate ?? ""}</span>
          <span>{me.verification_level === "verified" ? "✓ موثّق" : "هوية مؤقتة"}</span>
        </div>
      </div>

      <Appointments onFind={onFind} />

      <div className="c">
        <h4>{t("insuranceCard")}</h4>
        {ins === undefined ? <div className="small muted">{t("loading")}</div> : ins ? (
          <>
            <div className="li"><b className="num" dir="ltr">{ins.card_number}</b><span className="grow" /><span className="chip green">{ins.status}</span></div>
            <div className="small muted">{t("coverageNote")}</div>
          </>
        ) : <div className="small muted">{t("noInsurance")}</div>}
      </div>

      <div className="c">
        <h4>{t("resultsAfterApproval")}</h4>
        {recent.length === 0 ? <div className="small muted">{t("none")}</div> : (
          <div className="li" style={{ border: 0, cursor: "pointer" }} onClick={onResults}>
            <div className="avatar" style={{ background: "var(--green2)", color: "var(--green)" }}>✓</div>
            <div>{recent.length} · {recent.slice(0, 3).map((o) => o.display).join(" · ")}</div>
            <span className="grow" /><span className="muted">‹</span>
          </div>
        )}
      </div>

      {rec && rec.medications.filter((m) => m.status === "active").length > 0 && (
        <div className="c"><h4>{t("medications")}</h4>
          {rec.medications.filter((m) => m.status === "active").map((m) => (
            <div key={m.id} className="li"><b dir="ltr">{m.name}</b><span className="grow" /><span className="small muted">{m.dosage}</span></div>))}
        </div>
      )}
      <div className="warn">{t("disclaimer")}</div>
    </>
  );
}

function FileView({ rec }: { rec: PatientRecord }) {
  const sec = (title: string, rows: React.ReactNode[]) => (
    <div className="c"><h4>{title}</h4>{rows.length ? rows : <div className="small muted">{t("none")}</div>}</div>);
  return (
    <>
      {sec(t("allergies"), rec.allergies.map((a) => <div key={a.id} className="li"><span className="chip red">{a.substance}</span><span className="small muted">{a.reaction}</span></div>))}
      {sec(t("conditions"), rec.conditions.map((c) => <div key={c.id} className="li"><b>{c.display}</b><span className="grow" /><span className="small muted num">{c.code}</span></div>))}
      {sec(t("medications"), rec.medications.map((m) => <div key={m.id} className="li"><b dir="ltr">{m.name}</b><span className="grow" /><span className="small muted">{m.dosage}</span></div>))}
      {sec(t("immunizations"), rec.immunizations.map((i) => <div key={i.id} className="li">{i.vaccine}<span className="grow" /><span className="small muted">{fmtDate(i.administered_on)}</span></div>))}
      {sec(t("visits"), rec.encounters.map((e) => <div key={e.id} className="li"><span className="num">{fmtDate(e.started_at)}</span><span>{e.reason}</span></div>))}
    </>
  );
}

function Results({ rec }: { rec: PatientRecord }) {
  return (
    <div className="c">
      <h4>{t("results")}</h4>
      <div className="small muted" style={{ marginBottom: 6 }}>{t("resultsAfterApproval")}</div>
      {rec.observations.length === 0 && <div className="small muted">{t("none")}</div>}
      {rec.observations.map((o) => (
        <div key={o.id} className="li">
          <div><b>{o.display}</b><div className="small muted">{fmtTime(o.effective_at)}</div></div>
          <span className="grow" />
          <span className="num">{o.value_number ?? o.value_text} {o.unit}</span>
          {interpChip(o.interpretation)}
        </div>
      ))}
    </div>
  );
}

function Family() {
  const { me } = useSession();
  const [open, setOpen] = useState<string | null>(null);
  const [rec, setRec] = useState<PatientRecord | null>(null);
  const [err, setErr] = useState<unknown>(null);
  useEffect(() => {
    setRec(null);
    if (open) api<PatientRecord>(`/me/wards/${open}/record`).then(setRec).catch(setErr);
  }, [open]);
  if (me.wards.length === 0) return <div className="c"><h4>{t("children")}</h4><div className="small muted">{t("noChildren")}</div></div>;
  return (
    <>
      <div className="c"><h4>{t("children")}</h4>
        {me.wards.map((w) => (
          <div key={w.person_id} className="li" style={{ cursor: "pointer" }} onClick={() => setOpen(w.person_id)}>
            <div className="avatar">{w.name_ar.slice(0, 1)}</div>
            <div><b>{w.name_ar}</b><div className="small muted num">{w.health_id}</div></div>
            <span className="grow" /><span className="chip gray">{w.relationship}</span>
          </div>))}
      </div>
      <ErrorBox error={err} />
      {rec && <><FileView rec={rec} /><Results rec={rec} /></>}
    </>
  );
}

function AccessLog() {
  const [rows, setRows] = useState<AccessRow[] | null>(null);
  const [err, setErr] = useState<unknown>(null);
  useEffect(() => { api<AccessRow[]>("/me/access-log").then(setRows).catch(setErr); }, []);
  return (
    <div className="c">
      <h4>{t("whoAccessed")}</h4>
      <ErrorBox error={err} />
      {rows?.length === 0 && <div className="small muted">{t("none")}</div>}
      {rows?.map((r, i) => (
        <div key={i} className="li">
          <div><b>{roleName(r.role)}</b> · {r.action}{r.purpose === "break_glass" || r.action === "break_glass" ? <span className="chip red" style={{ marginInlineStart: 6 }}>طارئ</span> : null}
            <div className="small muted">{r.facility ?? ""}</div></div>
          <span className="grow" /><span className="small muted">{fmtTime(r.at)}</span>
        </div>
      ))}
    </div>
  );
}

interface Appt { id: string; start_at: string; status: string; doctor_name: string; facility_name: string;
  directions: { web: string; geo: string } | null; can_rate: boolean; rated: boolean; patient_id: string }

function Appointments({ onFind }: { onFind: () => void }) {
  const { me } = useSession();
  const [rows, setRows] = useState<Appt[]>([]);
  const [rate, setRate] = useState<Appt | null>(null);
  const [err, setErr] = useState<unknown>(null);
  const load = () => api<Appt[]>("/appointments/mine").then(setRows).catch(setErr);
  useEffect(() => { load(); }, []);
  const now = Date.now();
  const upcoming = rows.filter((a) => a.status === "booked" && new Date(a.start_at).getTime() > now - 3600e3)
    .sort((a, b) => a.start_at.localeCompare(b.start_at));
  const toRate = rows.filter((a) => a.can_rate);
  const whose = (a: Appt) => (a.patient_id === me.person_id ? "" : ` · ${me.wards.find((w) => w.person_id === a.patient_id)?.name_ar ?? ""}`);
  return (
    <div className="c">
      <div className="row"><h4 className="grow">{t("appointments")}</h4><button className="btn sm primary" onClick={onFind}>{t("findDoctor")}</button></div>
      <ErrorBox error={err} />
      {upcoming.length === 0 && <div className="small muted">{t("none")}</div>}
      {upcoming.map((a) => (
        <div key={a.id} className="li">
          <div className="avatar" style={{ background: "var(--blue2)", color: "var(--blue)" }}>{new Date(a.start_at).getDate()}</div>
          <div className="grow"><b>د. {a.doctor_name}</b>{whose(a)}<div className="small muted">{fmtDay(a.start_at)} · <span className="num">{fmtSlot(a.start_at)}</span> · {a.facility_name}</div></div>
          <button className="btn sm" onClick={() => openDirections(a.directions)}>↗</button>
          <button className="btn sm" onClick={() => api(`/appointments/${a.id}/cancel`, { body: {} }).then(load).catch(setErr)}>{t("cancel")}</button>
        </div>))}
      {toRate.map((a) => (
        <div key={a.id} className="li">
          <span className="chip amber">★</span>
          <div className="grow">قيّم زيارتك لـ د. {a.doctor_name}<div className="small muted">{fmtDay(a.start_at)} · {a.facility_name}</div></div>
          <button className="btn sm primary" onClick={() => setRate(a)}>{t("rateVisit")}</button>
        </div>))}
      {rate && <RateModal appt={rate} onClose={() => { setRate(null); load(); }} />}
    </div>
  );
}

function StarRow({ label, value, onChange }: { label: string; value: number; onChange: (n: number) => void }) {
  return (
    <div className="row"><span style={{ width: 110 }}>{label}</span>
      {[1, 2, 3, 4, 5].map((n) => (
        <button key={n} onClick={() => onChange(n)} aria-label={`${n}`}
                style={{ border: 0, background: "none", fontSize: 26, cursor: "pointer", color: n <= value ? "var(--amber)" : "#d5dce2" }}>★</button>))}
    </div>
  );
}

function RateModal({ appt, onClose }: { appt: Appt; onClose: () => void }) {
  const [v, setV] = useState({ courtesy: 0, explanation: 0, waiting: 0, service: 0, comment: "" });
  const [err, setErr] = useState<unknown>(null);
  const [sent, setSent] = useState(false);
  const ready = v.courtesy && v.explanation && v.waiting && v.service;
  async function send() {
    try { await api(`/appointments/${appt.id}/rating`, { body: { ...v, comment: v.comment || null } }); setSent(true); }
    catch (e) { setErr(e); }
  }
  return (
    <Modal title={`تقييم زيارة د. ${appt.doctor_name}`} onClose={onClose}>
      {sent ? <div className="stack"><div className="ok">شكراً. يُعرض التقييم ضمن المعدل دون اسمك.</div><button className="btn" onClick={onClose}>{t("done")}</button></div> : (
        <div className="stack">
          <StarRow label="التعامل" value={v.courtesy} onChange={(n) => setV({ ...v, courtesy: n })} />
          <StarRow label="الشرح الطبي" value={v.explanation} onChange={(n) => setV({ ...v, explanation: n })} />
          <StarRow label="الانتظار" value={v.waiting} onChange={(n) => setV({ ...v, waiting: n })} />
          <StarRow label="جودة الخدمة" value={v.service} onChange={(n) => setV({ ...v, service: n })} />
          <div><label>ملاحظة (اختياري، دون أسماء أو أرقام هواتف)</label><textarea rows={2} maxLength={500} value={v.comment} onChange={(e) => setV({ ...v, comment: e.target.value })} /></div>
          <ErrorBox error={err} />
          <div className="row"><button className="btn primary" disabled={!ready} onClick={send}>{t("send")}</button><button className="btn" onClick={onClose}>{t("cancel")}</button></div>
        </div>)}
    </Modal>
  );
}
