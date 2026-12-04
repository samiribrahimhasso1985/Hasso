import { useEffect, useState } from "react";
import { api, ApiError, type Patient, type PatientRecord, type SafetyAlert } from "../api";
import { ErrorBox, Modal, Shell, errorText, fmtDate, fmtTime, interpChip } from "../components/ui";
import { getLang, t } from "../i18n";
import { useSession } from "../session";

interface Critical { observation_id: string; patient_id: string; patient_name: string; health_id: string;
  display: string; value: number; unit: string; minutes_waiting: number; escalated: boolean;
  escalation_after_minutes: number }

const age = (b: string | null) => (b ? Math.floor((Date.now() - new Date(b).getTime()) / 3.15576e10) : null);

export default function Clinician() {
  const { me } = useSession();
  const isDoctor = me.active_portal.role === "doctor";
  const [view, setView] = useState("patient");
  const [critical, setCritical] = useState<Critical[]>([]);
  const [patientId, setPatientId] = useState<string | null>(null);
  const [incident, setIncident] = useState(false);

  const loadCritical = () => api<Critical[]>("/critical-results").then(setCritical).catch(() => setCritical([]));
  useEffect(() => { loadCritical(); const id = setInterval(loadCritical, 60000); return () => clearInterval(id); }, []);

  return (
    <Shell title={t("patientFile")} subtitle={isDoctor ? "بوابة الطبيب" : "بوابة التمريض"} active={view}
           onNav={(k) => (k === "incident" ? setIncident(true) : setView(k))}
           footer="كل اطلاع وتعديل يُسجَّل في سجل التدقيق"
           nav={[{ key: "patient", label: t("patientFile") },
                 { key: "critical", label: t("criticalResults"), badge: critical.length },
                 { key: "incident", label: t("reportIncident") }]}>
      <div className="content" style={{ gridTemplateColumns: "1fr 360px" }}>
        <div className="stack">
          <PatientSearch onFound={setPatientId} />
          {patientId ? <PatientView key={patientId} id={patientId} isDoctor={isDoctor} onChanged={loadCritical} />
            : <div className="card empty">{t("findPatient")}</div>}
        </div>
        <div className="stack">
          <CriticalPanel items={critical} onOpen={setPatientId} onAck={loadCritical} highlight={view === "critical"} />
          <div className="card pad row" style={{ alignItems: "flex-start" }}>
            <div style={{ width: 34, height: 34, borderRadius: 9, background: "var(--amber2)", color: "var(--amber)", display: "grid", placeItems: "center", fontWeight: 700, flex: "none" }}>⚑</div>
            <div><b>{t("reportIncident")}</b><div className="small muted">{t("incidentHelp")}</div>
              <button className="btn sm" style={{ marginTop: 8 }} onClick={() => setIncident(true)}>{t("reportIncident")}</button></div>
          </div>
        </div>
      </div>
      {incident && <IncidentForm patientId={patientId} onClose={() => setIncident(false)} />}
    </Shell>
  );
}

function PatientSearch({ onFound }: { onFound: (id: string) => void }) {
  const [q, setQ] = useState("");
  const [err, setErr] = useState<unknown>(null);
  async function go() {
    setErr(null);
    try {
      const r = await api<Patient[]>(`/patients?health_id=${encodeURIComponent(q)}`);
      if (r.length) onFound(r[0].id); else setErr(new ApiError(404, "nf", "—", null));
    } catch (e) { setErr(e); }
  }
  return (
    <div className="card pad">
      <label>{t("findPatient")}</label>
      <div className="row">
        <input dir="ltr" value={q} onChange={(e) => setQ(e.target.value)} onKeyDown={(e) => e.key === "Enter" && go()} placeholder="9xxx-xxxx-xxxx" />
        <button className="btn primary" onClick={go}>{t("search")}</button>
      </div>
      <div style={{ marginTop: 8 }}><ErrorBox error={err} /></div>
    </div>
  );
}

function PatientView({ id, isDoctor, onChanged }: { id: string; isDoctor: boolean; onChanged: () => void }) {
  const [rec, setRec] = useState<PatientRecord | null>(null);
  const [demo, setDemo] = useState<Patient | null>(null);
  const [err, setErr] = useState<unknown>(null);
  const [tab, setTab] = useState("summary");

  async function load() {
    setErr(null);
    try { setRec(await api<PatientRecord>(`/patients/${id}/record`)); }
    catch (e) {
      setRec(null);
      setErr(e);
      api<Patient>(`/patients/${id}`).then(setDemo).catch(() => {});
    }
  }
  useEffect(() => { load(); }, [id]); // eslint-disable-line react-hooks/exhaustive-deps

  if (!rec) {
    const noCare = err instanceof ApiError && err.code === "no_care_relationship";
    return (
      <div className="card pad stack">
        {demo && <PatientHeader p={demo} />}
        <ErrorBox error={err} />
        {noCare && <CareActions patientId={id} isDoctor={isDoctor} onDone={load} />}
      </div>
    );
  }

  const p = rec.patient;
  const pending = rec.observations.filter((o) => o.category === "laboratory" && !o.released_at && o.status !== "entered-in-error");
  return (
    <>
      <div className="card pad">
        <PatientHeader p={p} />
        <div className="row wrap" style={{ marginTop: 8 }}>
          {rec.allergies.filter((a) => a.status === "active").map((a) => (
            <span key={a.id} className="chip red">{t("allergies")}: {a.substance}{a.criticality === "high" ? " ⚠" : ""}</span>))}
          {rec.conditions.filter((c) => c.status === "active").map((c) => (
            <span key={c.id} className="chip teal">{c.display} · {c.code}</span>))}
        </div>
      </div>

      {isDoctor && <Prescribe patientId={p.id} onDone={load} />}

      {isDoctor && pending.length > 0 && (
        <div className="card">
          <div className="sec-h"><h2>{t("pendingRelease")}</h2><span className="chip amber">{pending.length}</span></div>
          <table><tbody>
            {pending.map((o) => (
              <tr key={o.id}>
                <td><b>{o.display}</b>{o.critical ? <span className="chip red" style={{ marginInlineStart: 6 }}>!</span> : null}</td>
                <td className="num">{o.value_number} {o.unit}</td>
                <td>{interpChip(o.interpretation)}</td>
                <td className="small muted">{fmtTime(o.effective_at)}</td>
                <td><button className="btn primary sm" onClick={() => api(`/records/observations/${o.id}/release`, { body: {} }).then(load)}>{t("release")}</button></td>
              </tr>))}
          </tbody></table>
        </div>
      )}

      <div className="card">
        <div className="sec-h">
          <div className="tabsbar">
            {[["summary", t("conditions") + " · " + t("medications")], ["results", t("results")], ["visits", t("visits")], ["imm", t("immunizations")]].map(([k, l]) => (
              <button key={k} className={"tab" + (tab === k ? " on" : "")} onClick={() => setTab(k)}>{l}</button>))}
          </div>
        </div>
        {tab === "summary" && (
          <table><thead><tr><th>{t("medications")}</th><th>{t("dosage")}</th><th></th></tr></thead><tbody>
            {rec.medications.length === 0 && <tr><td colSpan={3} className="empty">{t("none")}</td></tr>}
            {rec.medications.map((m) => (
              <tr key={m.id}><td><b>{m.name}</b></td><td>{m.dosage}</td>
                <td>{m.override_reason ? <span className="chip amber" title={m.override_reason}>تجاوز تنبيه: {m.override_reason}</span> : <span className="chip gray">{m.status}</span>}</td></tr>))}
          </tbody></table>
        )}
        {tab === "results" && (
          <table><thead><tr><th>{t("test")}</th><th>{t("value")}</th><th></th><th></th><th></th></tr></thead><tbody>
            {rec.observations.map((o) => (
              <tr key={o.id}><td>{o.display}</td><td className="num">{o.value_number ?? o.value_text} {o.unit}</td>
                <td>{interpChip(o.interpretation)} {o.critical ? <span className="chip red">حرجة</span> : null}</td>
                <td className="small muted">{fmtTime(o.effective_at)}</td>
                <td>{o.released_at ? <span className="chip green">منشورة للمريض</span> : <span className="chip gray">غير منشورة</span>}</td></tr>))}
          </tbody></table>
        )}
        {tab === "visits" && (
          <table><tbody>
            {rec.encounters.map((e) => (
              <tr key={e.id}><td>{fmtDate(e.started_at)}</td><td>{e.encounter_class}</td><td>{e.reason}</td><td className="small muted">{e.discharge_instructions}</td></tr>))}
          </tbody></table>
        )}
        {tab === "imm" && (
          <table><tbody>
            {rec.immunizations.length === 0 && <tr><td className="empty">{t("none")}</td></tr>}
            {rec.immunizations.map((i) => (<tr key={i.id}><td>{i.vaccine}</td><td>{i.dose_number}</td><td>{fmtDate(i.administered_on)}</td></tr>))}
          </tbody></table>
        )}
      </div>
    </>
  );
}

function PatientHeader({ p }: { p: Patient }) {
  return (
    <div className="row">
      <div className="avatar" style={{ width: 48, height: 48, borderRadius: 12, background: "var(--blue2)", color: "var(--blue)", fontSize: 18 }}>{p.name_ar.slice(0, 1)}</div>
      <div>
        <div style={{ fontSize: 18, fontWeight: 700 }}>{p.name_ar}</div>
        <div className="row small muted wrap" style={{ gap: 14 }}>
          <span>{t("healthId")} <b className="num">{p.health_id}</b></span>
          <span>{p.sex === "female" ? "أنثى" : p.sex === "male" ? "ذكر" : ""} · <span className="num">{age(p.birth_date)}</span></span>
          <span>{p.governorate}</span>
          {p.verification_level === "provisional" && <span className="chip amber">هوية مؤقتة</span>}
        </div>
      </div>
    </div>
  );
}

function CareActions({ patientId, isDoctor, onDone }: { patientId: string; isDoctor: boolean; onDone: () => void }) {
  const [reason, setReason] = useState("");
  const [err, setErr] = useState<unknown>(null);
  const openVisit = () => api(`/patients/${patientId}/encounters`, { body: { encounter_class: "outpatient", started_at: new Date().toISOString() } }).then(onDone).catch(setErr);
  const glass = () => api(`/patients/${patientId}/break-glass`, { body: { reason } }).then(onDone).catch(setErr);
  return (
    <div className="stack">
      <div className="row"><button className="btn primary" onClick={openVisit}>{t("openVisit")}</button>
        <span className="small muted">فتح زيارة في مؤسستك ينشئ علاقة رعاية ويُسجَّل.</span></div>
      {isDoctor && (
        <div className="ddi">
          <div className="h">{t("breakGlass")}</div>
          <div className="small" style={{ margin: "4px 0 8px" }}>وصول فوري لأربع ساعات، يُسجَّل مع السبب ويراجعه المدقق.</div>
          <div className="row"><input value={reason} onChange={(e) => setReason(e.target.value)} placeholder="سبب الوصول الطارئ" />
            <button className="btn danger" disabled={reason.length < 10} onClick={glass}>{t("breakGlass")}</button></div>
        </div>
      )}
      <ErrorBox error={err} />
    </div>
  );
}

function Prescribe({ patientId, onDone }: { patientId: string; onDone: () => void }) {
  const [name, setName] = useState("");
  const [dosage, setDosage] = useState("");
  const [alerts, setAlerts] = useState<SafetyAlert[]>([]);
  const [reason, setReason] = useState("");
  const [showOverride, setShowOverride] = useState(false);
  const [err, setErr] = useState<unknown>(null);
  const [okMsg, setOkMsg] = useState("");

  // Check as the prescriber types, before anything is saved.
  useEffect(() => {
    setShowOverride(false);
    if (name.trim().length < 4) { setAlerts([]); return; }
    const h = setTimeout(() => api<{ alerts: SafetyAlert[] }>(`/patients/${patientId}/medication-check`, { body: { name } })
      .then((r) => setAlerts(r.alerts)).catch(() => {}), 350);
    return () => clearTimeout(h);
  }, [name, patientId]);

  async function submit(withReason: boolean) {
    setErr(null);
    try {
      await api(`/patients/${patientId}/medications`, { body: { name, dosage: dosage || null, ...(withReason ? { override_reason: reason } : {}) } });
      setName(""); setDosage(""); setReason(""); setAlerts([]); setShowOverride(false);
      setOkMsg(t("done")); setTimeout(() => setOkMsg(""), 2500);
      onDone();
    } catch (e) {
      if (e instanceof ApiError && e.code === "medication_safety_alert") { setAlerts(e.data.alerts); setShowOverride(true); }
      else setErr(e);
    }
  }

  const ar = getLang() !== "en";
  return (
    <div className="card">
      <div className="sec-h"><h2>{t("newPrescription")}</h2>{okMsg && <span className="chip green">{okMsg}</span>}</div>
      <div className="pad stack">
        <div className="grid2">
          <div><label>{t("drug")}</label><input dir="ltr" value={name} onChange={(e) => setName(e.target.value)} placeholder="Clarithromycin 500 mg" /></div>
          <div><label>{t("dosage")}</label><input value={dosage} onChange={(e) => setDosage(e.target.value)} placeholder="مرتين يومياً لمدة 7 أيام" /></div>
        </div>
        {alerts.map((a, i) => (
          <div key={i} className="ddi">
            <div className="h">! {a.kind === "allergy" ? "حساسية دوائية" : "تداخل دوائي"} · {a.severity === "contraindicated" ? "يُمنع الجمع" : "خطير"}</div>
            <div style={{ marginTop: 4 }}>{ar ? a.message_ar : a.message_en} <b dir="ltr">({a.with_item})</b></div>
            <div className="small muted" style={{ marginTop: 6 }}>المرجع: {a.source} · {a.updated}</div>
          </div>
        ))}
        {showOverride && (
          <div><label>{t("overrideReason")}</label><textarea rows={2} value={reason} onChange={(e) => setReason(e.target.value)} /></div>
        )}
        <div className="row">
          {!showOverride && <button className="btn primary" disabled={!name} onClick={() => submit(false)}>{t("prescribe")}</button>}
          {showOverride && <>
            <button className="btn primary" onClick={() => { setName(""); setShowOverride(false); }}>{t("changeDrug")}</button>
            <button className="btn" style={{ color: "var(--red)" }} disabled={reason.length < 10} onClick={() => submit(true)}>{t("proceed")}</button>
          </>}
        </div>
        <ErrorBox error={err} />
      </div>
    </div>
  );
}

function CriticalPanel({ items, onOpen, onAck, highlight }: { items: Critical[]; onOpen: (id: string) => void; onAck: () => void; highlight: boolean }) {
  const [err, setErr] = useState<unknown>(null);
  if (items.length === 0) return <div className="card pad"><b>{t("criticalResults")}</b><div className="small muted">{t("none")}</div></div>;
  return (
    <div className="stack" style={highlight ? { outline: "3px solid var(--red2)", borderRadius: 14 } : undefined}>
      {items.map((c) => (
        <div key={c.observation_id} className="crit">
          <div className="top"><span>{t("criticalResults")}</span><span className="num">{c.minutes_waiting} د</span></div>
          <div className="pad">
            <div className="row" style={{ justifyContent: "space-between" }}>
              <div><b>{c.patient_name}</b><div className="small muted num">{c.health_id}</div></div>
              <div style={{ fontSize: 22, fontWeight: 700, color: "var(--red)" }} className="num">{c.value} <span className="small">{c.unit}</span></div>
            </div>
            <div className="small muted">{c.display}</div>
            <div className="small" style={{ color: "var(--red)", marginTop: 4 }}>
              {c.escalated ? "صُعّدت إلى رئيس القسم" : `تصعيد تلقائي بعد ${c.escalation_after_minutes} دقيقة`}</div>
            <div className="row" style={{ marginTop: 8 }}>
              <button className="btn danger sm" onClick={() => api(`/records/observations/${c.observation_id}/acknowledge`, { body: {} })
                .then(() => { onAck(); onOpen(c.patient_id); }).catch(setErr)}>{t("acknowledge")}</button>
              <button className="btn sm" onClick={() => onOpen(c.patient_id)}>{t("patientFile")}</button>
            </div>
          </div>
        </div>
      ))}
      {err ? <div className="err">{errorText(err)}</div> : null}
    </div>
  );
}

export function IncidentForm({ patientId, onClose }: { patientId: string | null; onClose: () => void }) {
  const [f, setF] = useState({ category: "medication_error", severity: "near_miss", description: "", anonymous: false, link: false });
  const [err, setErr] = useState<unknown>(null);
  const [sent, setSent] = useState(false);
  const cats: [string, string][] = [["medication_error", "خطأ دوائي"], ["delayed_result", "تأخر نتيجة"], ["wrong_patient", "مريض خطأ"],
    ["fall", "سقوط"], ["infection", "عدوى"], ["equipment", "جهاز"], ["communication", "تواصل"], ["other", "أخرى"]];
  const sevs: [string, string][] = [["near_miss", "حادثة وشيكة"], ["no_harm", "دون ضرر"], ["harm", "ضرر"], ["severe_harm", "ضرر شديد"], ["death", "وفاة"]];
  async function send() {
    try {
      await api("/incidents", { body: { category: f.category, severity: f.severity, description: f.description,
        anonymous: f.anonymous, patient_id: f.link ? patientId : null } });
      setSent(true);
    } catch (e) { setErr(e); }
  }
  return (
    <Modal title={t("reportIncident")} onClose={onClose}>
      {sent ? <div className="stack"><div className="ok">تم إرسال البلاغ إلى وحدة سلامة المرضى.</div><button className="btn" onClick={onClose}>{t("done")}</button></div> : (
        <div className="stack">
          <div className="small muted">{t("incidentHelp")}</div>
          <div className="grid2">
            <div><label>النوع</label><select value={f.category} onChange={(e) => setF({ ...f, category: e.target.value })}>{cats.map(([k, l]) => <option key={k} value={k}>{l}</option>)}</select></div>
            <div><label>الخطورة</label><select value={f.severity} onChange={(e) => setF({ ...f, severity: e.target.value })}>{sevs.map(([k, l]) => <option key={k} value={k}>{l}</option>)}</select></div>
          </div>
          <div><label>الوصف</label><textarea rows={4} value={f.description} onChange={(e) => setF({ ...f, description: e.target.value })} /></div>
          {patientId && <label className="row"><input type="checkbox" style={{ width: "auto" }} checked={f.link} onChange={(e) => setF({ ...f, link: e.target.checked })} /> ربط البلاغ بالمريض المفتوح</label>}
          <label className="row"><input type="checkbox" style={{ width: "auto" }} checked={f.anonymous} onChange={(e) => setF({ ...f, anonymous: e.target.checked })} /> {t("anonymous")}</label>
          <ErrorBox error={err} />
          <div className="row"><button className="btn primary" disabled={f.description.length < 10} onClick={send}>{t("send")}</button><button className="btn" onClick={onClose}>{t("cancel")}</button></div>
        </div>
      )}
    </Modal>
  );
}
