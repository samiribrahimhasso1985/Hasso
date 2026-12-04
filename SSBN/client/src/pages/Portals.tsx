import { useEffect, useState } from "react";
import { api, ApiError, type Patient } from "../api";
import { ErrorBox, Shell, fmtTime } from "../components/ui";
import { roleName, t } from "../i18n";
import { useSession } from "../session";
import { IncidentForm } from "./Clinician";

interface Facility { id: string; code: string; name_ar: string; governorate: string; authority: string; kind: string }

function useFacilities() {
  const [f, setF] = useState<Facility[]>([]);
  useEffect(() => { api<Facility[]>("/facilities").then(setF).catch(() => {}); }, []);
  return f;
}

function FindPerson({ onFound }: { onFound: (p: Patient) => void }) {
  const [q, setQ] = useState("");
  const [err, setErr] = useState<unknown>(null);
  async function go() {
    setErr(null);
    try {
      const r = await api<Patient[]>(`/patients?health_id=${encodeURIComponent(q)}`);
      if (r.length) onFound(r[0]); else setErr(new ApiError(404, "nf", "—", null));
    } catch (e) { setErr(e); }
  }
  return (
    <div className="card pad">
      <label>{t("findPatient")}</label>
      <div className="row"><input dir="ltr" value={q} onChange={(e) => setQ(e.target.value)} onKeyDown={(e) => e.key === "Enter" && go()} placeholder="9xxx-xxxx-xxxx" />
        <button className="btn primary" onClick={go}>{t("search")}</button></div>
      <div style={{ marginTop: 8 }}><ErrorBox error={err} /></div>
    </div>
  );
}

function PersonLine({ p }: { p: Patient }) {
  return (
    <div className="row wrap">
      <b style={{ fontSize: 16 }}>{p.name_ar}</b>
      <span className="num muted">{p.health_id}</span>
      <span className={`chip ${p.verification_level === "verified" ? "green" : "amber"}`}>{p.verification_level}</span>
      <span className="chip gray">{p.identity_basis} · {p.registration_channel}</span>
    </div>
  );
}

// ------------------------------------------------------------------ lab --

const LAB_TESTS: [string, string, string][] = [
  ["2823-3", "Potassium", "mmol/L"], ["2951-2", "Sodium", "mmol/L"], ["2345-7", "Glucose", "mg/dL"],
  ["4548-4", "HbA1c", "%"], ["718-7", "Haemoglobin", "g/dL"], ["2160-0", "Creatinine", "mg/dL"],
  ["777-3", "Platelets", "10*3/uL"], ["6690-2", "WBC", "10*3/uL"],
];

export function Lab() {
  const [p, setP] = useState<Patient | null>(null);
  const [test, setTest] = useState(0);
  const [value, setValue] = useState("");
  const [err, setErr] = useState<unknown>(null);
  const [last, setLast] = useState<{ display: string; value: number; critical: boolean } | null>(null);
  const [incident, setIncident] = useState(false);

  async function save() {
    if (!p) return;
    setErr(null);
    const [code, display, unit] = LAB_TESTS[test];
    try {
      const r = await api<{ critical: boolean }>(`/patients/${p.id}/observations`, { body: {
        category: "laboratory", code, display, value_number: Number(value), unit, effective_at: new Date().toISOString() } });
      setLast({ display, value: Number(value), critical: r.critical });
      setValue("");
    } catch (e) { setErr(e); }
  }

  return (
    <Shell title={t("enterResult")} subtitle={roleName("lab_tech")} active="enter"
           onNav={(k) => k === "incident" && setIncident(true)}
           nav={[{ key: "enter", label: t("enterResult") }, { key: "incident", label: t("reportIncident") }]}
           footer="النتيجة لا تظهر للمريض إلا بعد اعتماد الطبيب">
      <div className="content" style={{ gridTemplateColumns: "minmax(0,640px)" }}>
        <div className="stack">
          <FindPerson onFound={setP} />
          {p && (
            <div className="card pad stack">
              <PersonLine p={p} />
              <div className="grid2">
                <div><label>{t("test")}</label>
                  <select value={test} onChange={(e) => setTest(Number(e.target.value))}>
                    {LAB_TESTS.map(([c, d, u], i) => <option key={c} value={i}>{d} ({u}) · LOINC {c}</option>)}</select></div>
                <div><label>{t("value")}</label><input dir="ltr" type="number" step="any" value={value} onChange={(e) => setValue(e.target.value)} /></div>
              </div>
              <div className="row"><button className="btn primary" disabled={value === ""} onClick={save}>{t("save")}</button></div>
              <ErrorBox error={err} />
              {last && (last.critical
                ? <div className="err">نتيجة حرجة: {last.display} = {last.value}. أُبلغ الطبيب المعالج، وتُصعَّد تلقائياً إن لم تُستلم خلال 60 دقيقة.</div>
                : <div className="ok">حُفظت {last.display} = {last.value}، بانتظار اعتماد الطبيب.</div>)}
            </div>
          )}
        </div>
      </div>
      {incident && <IncidentForm patientId={p?.id ?? null} onClose={() => setIncident(false)} />}
    </Shell>
  );
}

// ------------------------------------------------------------ registrar --

export function Registrar() {
  const { me } = useSession();
  const facilities = useFacilities();
  const empty = { name_ar: "", name_latin: "", sex: "female", birth_date: "", phone: "", governorate: "",
    identity_basis: "civil_id", channel: "facility", civil_id: "", guardian_health_id: "", relationship: "mother",
    case_reference: "", verifying_authority: "", assisted_reason: "", country_of_residence: "IQ" };
  const [f, setF] = useState(empty);
  const [err, setErr] = useState<unknown>(null);
  const [created, setCreated] = useState<Patient | null>(null);
  const set = (k: keyof typeof empty) => (e: { target: { value: string } }) => setF({ ...f, [k]: e.target.value });
  const myFacility = facilities.find((x) => x.id === me.active_portal.facility_id);

  async function submit() {
    setErr(null);
    const body: Record<string, unknown> = {
      name_ar: f.name_ar, name_latin: f.name_latin || null, sex: f.sex, birth_date: f.birth_date || null,
      phone: f.phone || null, governorate: f.governorate || myFacility?.governorate || null,
      identity_basis: f.identity_basis, channel: f.channel, country_of_residence: f.country_of_residence.toUpperCase(),
      primary_facility_id: me.active_portal.facility_id, client_ref: crypto.randomUUID(),
    };
    if (f.identity_basis === "civil_id") body.civil_id = f.civil_id;
    if (f.identity_basis === "guardian") Object.assign(body, { guardian_health_id: f.guardian_health_id, relationship: f.relationship });
    if (f.identity_basis === "alternative") Object.assign(body, { case_reference: f.case_reference, verifying_authority: f.verifying_authority });
    if (f.channel === "field_team" && f.assisted_reason) body.assisted_reason = f.assisted_reason;
    try { setCreated(await api<Patient>("/registration/persons", { body })); setF(empty); }
    catch (e) { setErr(e); }
  }

  return (
    <Shell title={t("register")} subtitle={roleName("registrar")} active="reg" onNav={() => {}}
           nav={[{ key: "reg", label: t("register") }]} footer="يُسجَّل الشخص مرة واحدة مدى الحياة">
      <div className="content" style={{ gridTemplateColumns: "minmax(0,760px)" }}>
        <div className="card pad stack">
          <div className="warn">بيانات اصطناعية فقط. السجل المدني التجريبي يقبل أرقاماً بصيغة SYN متبوعة بعشرة أرقام.</div>
          <div className="grid2">
            <div><label>مسار الهوية</label><select value={f.identity_basis} onChange={set("identity_basis")}>
              <option value="civil_id">البطاقة الوطنية</option><option value="guardian">طفل عبر ولي الأمر</option>
              <option value="alternative">دون وثائق (مسار بديل، هوية مؤقتة)</option></select></div>
            <div><label>قناة التسجيل</label><select value={f.channel} onChange={set("channel")}>
              <option value="facility">في المؤسسة</option><option value="field_team">فريق ميداني (كبار السن، ذوو الإعاقة)</option>
              <option value="consulate">قنصلية (مواطن في الخارج)</option></select></div>
          </div>
          {f.identity_basis === "civil_id" && <div><label>رقم البطاقة الوطنية</label><input dir="ltr" value={f.civil_id} onChange={set("civil_id")} placeholder="SYN0123456789" /></div>}
          {f.identity_basis === "guardian" && <div className="grid2">
            <div><label>الرقم الصحي لولي الأمر</label><input dir="ltr" value={f.guardian_health_id} onChange={set("guardian_health_id")} /></div>
            <div><label>الصلة</label><select value={f.relationship} onChange={set("relationship")}>
              <option value="mother">الأم</option><option value="father">الأب</option><option value="legal_guardian">وصي قانوني</option></select></div></div>}
          {f.identity_basis === "alternative" && <div className="grid2">
            <div><label>رقم القضية لدى الجهة المختصة</label><input value={f.case_reference} onChange={set("case_reference")} /></div>
            <div><label>الجهة المختصة</label><input value={f.verifying_authority} onChange={set("verifying_authority")} /></div></div>}
          {f.channel === "field_team" && <div><label>سبب التسجيل الميداني</label><select value={f.assisted_reason} onChange={set("assisted_reason")}>
            <option value="">—</option><option value="elderly">كبير السن</option><option value="disability">إعاقة</option><option value="remote_area">منطقة نائية</option></select></div>}
          {f.channel === "consulate" && <div><label>بلد الإقامة (رمز من حرفين)</label><input dir="ltr" maxLength={2} value={f.country_of_residence} onChange={set("country_of_residence")} /></div>}
          <div className="grid2">
            <div><label>الاسم الرباعي بالعربية</label><input value={f.name_ar} onChange={set("name_ar")} /></div>
            <div><label>الاسم بالحروف اللاتينية</label><input dir="ltr" value={f.name_latin} onChange={set("name_latin")} /></div>
            <div><label>الجنس</label><select value={f.sex} onChange={set("sex")}><option value="female">أنثى</option><option value="male">ذكر</option></select></div>
            <div><label>تاريخ الميلاد</label><input type="date" value={f.birth_date} onChange={set("birth_date")} /></div>
            <div><label>الهاتف</label><input dir="ltr" value={f.phone} onChange={set("phone")} /></div>
            <div><label>المحافظة</label><input value={f.governorate} onChange={set("governorate")} placeholder={myFacility?.governorate} /></div>
          </div>
          <div className="row"><button className="btn primary" disabled={f.name_ar.length < 2} onClick={submit}>{t("register")}</button>
            <span className="small muted">{myFacility?.name_ar}</span></div>
          <ErrorBox error={err} />
          {created && <div className="ok">سُجّل {created.name_ar}. الرقم الصحي الوطني: <b className="num">{created.health_id}</b> · {created.verification_level}</div>}
        </div>
      </div>
    </Shell>
  );
}

// ---------------------------------------------------- MoH registrar --

interface Role { id: string; role: string; specialty: string | null; facility_id: string | null; authority: string;
  license_number: string | null; status: string; granted_at: string; valid_until: string | null }

export function MohRegistrar() {
  const facilities = useFacilities();
  const [p, setP] = useState<Patient | null>(null);
  const [roles, setRoles] = useState<Role[]>([]);
  const [err, setErr] = useState<unknown>(null);
  const [msg, setMsg] = useState("");
  const [g, setG] = useState({ role: "doctor", specialty: "", facility_id: "", license_number: "", evidence_ref: "" });
  const [civil, setCivil] = useState("");

  const loadRoles = (id: string) => api<Role[]>(`/persons/${id}/roles`).then(setRoles).catch(setErr);
  const open = (x: Patient) => { setP(x); setMsg(""); setErr(null); loadRoles(x.id); };
  const fac = (id: string | null) => facilities.find((x) => x.id === id);
  const done = (m: string) => { setMsg(m); setErr(null); if (p) loadRoles(p.id); };

  async function grant() {
    if (!p) return;
    try {
      await api(`/persons/${p.id}/roles`, { body: { role: g.role, specialty: g.specialty || null, facility_id: g.facility_id || null,
        license_number: g.license_number || null, evidence_ref: g.evidence_ref } });
      done("مُنح الدور.");
    } catch (e) { setErr(e); }
  }
  async function revoke(id: string) {
    const reason = prompt("سبب الإلغاء");
    if (!reason) return;
    try { await api(`/roles/${id}/revoke`, { body: { reason } }); done("أُلغي الدور."); } catch (e) { setErr(e); }
  }
  async function card() {
    if (!p) return;
    try { const r = await api<{ card_number: string }>(`/persons/${p.id}/insurance`, { body: {} }); done(`صدرت البطاقة ${r.card_number}`); }
    catch (e) { setErr(e); }
  }
  async function verify() {
    if (!p) return;
    try { const r = await api<Patient>(`/persons/${p.id}/verify`, { body: { civil_id: civil } }); setP(r); done("وُثّقت الهوية."); }
    catch (e) { setErr(e); }
  }

  return (
    <Shell title={t("grantRole")} subtitle={roleName("moh_registrar")} active="roles" onNav={() => {}}
           nav={[{ key: "roles", label: t("grantRole") }]}
           footer="الأطباء والكوادر يُسجَّلون من وزارة الصحة فقط، ضمن صلاحية الوزارة (الاتحادية أو الإقليم)">
      <div className="content" style={{ gridTemplateColumns: "minmax(0,900px)" }}>
        <div className="stack">
          <FindPerson onFound={open} />
          {p && (<>
            <div className="card pad stack">
              <PersonLine p={p} />
              {p.verification_level !== "verified" && (
                <div className="row"><input dir="ltr" value={civil} onChange={(e) => setCivil(e.target.value)} placeholder="SYN0123456789" />
                  <button className="btn" onClick={verify}>توثيق بالبطاقة الوطنية</button></div>)}
              <div className="row"><button className="btn" onClick={card}>{t("issueCard")}</button>
                <span className="small muted">{t("coverageNote")}</span></div>
            </div>
            <div className="card">
              <div className="sec-h"><h2>الأدوار الموثقة</h2></div>
              <table><tbody>
                {roles.length === 0 && <tr><td className="empty">{t("none")}</td></tr>}
                {roles.map((r) => (
                  <tr key={r.id}><td><span className="chip teal">{roleName(r.role)}</span> {r.specialty?.replace(/_/g, " ")}</td>
                    <td>{fac(r.facility_id)?.name_ar ?? (r.authority === "krg_moh" ? "KRG" : "وطني")}</td>
                    <td className="num small">{r.license_number}</td>
                    <td><span className={`chip ${r.status === "active" ? "green" : "gray"}`}>{r.status}</span></td>
                    <td>{r.status === "active" && <button className="btn sm danger" onClick={() => revoke(r.id)}>إلغاء</button>}</td></tr>))}
              </tbody></table>
            </div>
            <div className="card pad stack">
              <h2 style={{ fontSize: 16 }}>{t("grantRole")}</h2>
              <div className="grid2">
                <div><label>الدور</label><select value={g.role} onChange={(e) => setG({ ...g, role: e.target.value })}>
                  {["doctor", "nurse", "lab_tech", "pharmacist", "registrar", "trainer"].map((r) => <option key={r} value={r}>{roleName(r)}</option>)}</select></div>
                <div><label>الاختصاص</label><input dir="ltr" value={g.specialty} onChange={(e) => setG({ ...g, specialty: e.target.value })} placeholder="internal_medicine" /></div>
                <div><label>المؤسسة</label><select value={g.facility_id} onChange={(e) => setG({ ...g, facility_id: e.target.value })}>
                  <option value="">—</option>
                  {facilities.map((x) => <option key={x.id} value={x.id}>{x.code} · {x.name_ar}</option>)}</select></div>
                <div><label>رقم الترخيص / النقابة</label><input dir="ltr" value={g.license_number} onChange={(e) => setG({ ...g, license_number: e.target.value })} /></div>
              </div>
              <div><label>مرجع القرار الوزاري أو قيد النقابة</label><input value={g.evidence_ref} onChange={(e) => setG({ ...g, evidence_ref: e.target.value })} /></div>
              <div className="row"><button className="btn primary" disabled={g.evidence_ref.length < 3} onClick={grant}>{t("grantRole")}</button></div>
            </div>
          </>)}
          <ErrorBox error={err} />
          {msg && <div className="ok">{msg}</div>}
        </div>
      </div>
    </Shell>
  );
}

// ------------------------------------------------------- safety office --

interface Incident { id: string; reported_at: string; reporter_role: string; anonymous: boolean; category: string;
  severity: string; description: string; status: string; root_cause: string | null; actions: string | null }

const SEV_CHIP: Record<string, string> = { near_miss: "gray", no_harm: "teal", harm: "amber", severe_harm: "red", death: "red" };

export function SafetyOffice() {
  const [rows, setRows] = useState<Incident[]>([]);
  const [err, setErr] = useState<unknown>(null);
  const [edit, setEdit] = useState<Incident | null>(null);
  const load = () => api<Incident[]>("/incidents").then(setRows).catch(setErr);
  useEffect(() => { load(); }, []);

  async function save() {
    if (!edit) return;
    try {
      await api(`/incidents/${edit.id}`, { method: "PATCH", body: { status: edit.status, root_cause: edit.root_cause, actions: edit.actions } });
      setEdit(null); load();
    } catch (e) { setErr(e); }
  }

  return (
    <Shell title={t("incidents")} subtitle={roleName("safety_officer")} active="inc" onNav={() => {}}
           nav={[{ key: "inc", label: t("incidents"), badge: rows.filter((r) => r.status === "open").length }]}
           footer="ثقافة إبلاغ غير عقابية: الهدف تحسين النظام لا معاقبة الأفراد">
      <div className="content" style={{ gridTemplateColumns: "minmax(0,1fr) 380px" }}>
        <div className="card">
          <table><thead><tr><th>التاريخ</th><th>النوع</th><th>الخطورة</th><th>المبلّغ</th><th>الحالة</th></tr></thead><tbody>
            {rows.map((r) => (
              <tr key={r.id} style={{ cursor: "pointer" }} onClick={() => setEdit({ ...r })}>
                <td className="small">{fmtTime(r.reported_at)}</td><td>{r.category.replace(/_/g, " ")}</td>
                <td><span className={`chip ${SEV_CHIP[r.severity] ?? "gray"}`}>{r.severity.replace(/_/g, " ")}</span></td>
                <td>{roleName(r.reporter_role)}{r.anonymous ? " · مجهول" : ""}</td>
                <td><span className="chip gray">{r.status}</span></td></tr>))}
          </tbody></table>
          <ErrorBox error={err} />
        </div>
        <div>
          {edit ? (
            <div className="card pad stack">
              <b>{edit.category.replace(/_/g, " ")}</b>
              <div className="small">{edit.description}</div>
              <div><label>الحالة</label><select value={edit.status} onChange={(e) => setEdit({ ...edit, status: e.target.value })}>
                {["open", "under_review", "rca", "closed"].map((s) => <option key={s} value={s} disabled={s === "open"}>{s}</option>)}</select></div>
              <div><label>السبب الجذري</label><textarea rows={3} value={edit.root_cause ?? ""} onChange={(e) => setEdit({ ...edit, root_cause: e.target.value })} /></div>
              <div><label>الإجراءات التصحيحية</label><textarea rows={3} value={edit.actions ?? ""} onChange={(e) => setEdit({ ...edit, actions: e.target.value })} /></div>
              <div className="row"><button className="btn primary" disabled={edit.status === "open"} onClick={save}>{t("save")}</button>
                <button className="btn" onClick={() => setEdit(null)}>{t("cancel")}</button></div>
            </div>
          ) : <div className="card empty">اختر بلاغاً لمراجعته وتحليل أسبابه.</div>}
        </div>
      </div>
    </Shell>
  );
}

// ----------------------------------------------------------- other --

export function OtherPortal() {
  const { me } = useSession();
  const role = me.active_portal.role;
  return (
    <Shell title={roleName(role)} subtitle={t("portal")} active="x" onNav={() => {}} nav={[{ key: "x", label: roleName(role) }]}>
      <div className="content" style={{ gridTemplateColumns: "minmax(0,640px)" }}>
        <div className="card pad stack">
          <b>بوابة {roleName(role)}</b>
          <div className="small muted">هذه البوابة قيد البناء في هذه النسخة. صلاحيات هذا الدور منفصلة عن أدوارك الأخرى، ويمكنك التبديل بينها من القائمة في الأعلى.</div>
        </div>
      </div>
    </Shell>
  );
}
