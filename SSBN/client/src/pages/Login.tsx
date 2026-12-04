import { useEffect, useMemo, useState } from "react";
import { api, serverUrl, setServerUrl, setToken } from "../api";
import { ErrorBox, LangSwitch } from "../components/ui";
import { roleName, t } from "../i18n";

interface DirEntry { health_id: string; name: string; role: string; specialty: string | null;
  facility_code: string | null; authority: string; assignment_id: string }

export default function Login({ onSignedIn, onLang }: { onSignedIn: () => Promise<void>; onLang: () => void }) {
  const [server, setServer] = useState(serverUrl());
  const [status, setStatus] = useState<"idle" | "ok" | "fail">("idle");
  const [dir, setDir] = useState<DirEntry[]>([]);
  const [hid, setHid] = useState("");
  const [filter, setFilter] = useState("");
  const [err, setErr] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);

  async function connect() {
    setErr(null);
    setServerUrl(server);
    try {
      await api("/health");
      setStatus("ok");
      setDir(await api<DirEntry[]>("/auth/dev-directory"));
    } catch (e) {
      setStatus("fail");
      setErr(e);
    }
  }
  useEffect(() => { connect(); }, []); // eslint-disable-line react-hooks/exhaustive-deps

  async function signIn(healthId: string, assignmentId: string | null) {
    setBusy(true);
    setErr(null);
    try {
      const r = await api<{ access_token: string }>("/auth/dev-token", { body: { health_id: healthId } });
      setToken(r.access_token);
      if (assignmentId) {
        const s = await api<{ access_token: string }>("/auth/switch", { body: { assignment_id: assignmentId } });
        setToken(s.access_token);
      }
      await onSignedIn();
    } catch (e) {
      setToken(null);
      setErr(e);
    } finally {
      setBusy(false);
    }
  }

  // National accounts first, then by facility.
  const shown = useMemo(() => {
    const f = filter.trim().toLowerCase();
    return dir.filter((d) => !f || `${d.facility_code} ${d.role} ${roleName(d.role)} ${d.name}`.toLowerCase().includes(f))
      .sort((a, b) => (a.facility_code ?? "").localeCompare(b.facility_code ?? ""));
  }, [dir, filter]);

  return (
    <div className="login">
      <div className="card">
        <div className="hero">
          <div className="brand" style={{ fontSize: 26 }}><div className="logo" style={{ width: 46, height: 46, fontSize: 20 }}>S</div>
            <div>SSBN<div className="small" style={{ color: "#7fa0b5", fontWeight: 500 }}>{t("appSubtitle")}</div></div></div>
          <p style={{ marginTop: 24, lineHeight: 1.9 }}>
            حساب واحد لكل شخص، مع بوابة لكل دور موثق: المواطن، الطبيب، الممرض، المختبر، الصيدلي، مسجّل وزارة الصحة، والمخطط الوطني.
          </p>
          <p style={{ marginTop: 16 }} className="small">العراق · العربية · کوردی · English</p>
          <div style={{ marginTop: 28 }}><span className="synthetic">{t("synthetic")}</span></div>
        </div>
        <div className="form">
          <div className="row" style={{ justifyContent: "space-between", marginBottom: 14 }}>
            <h2 style={{ fontSize: 20 }}>{t("signIn")}</h2>
            <LangSwitch onChange={onLang} />
          </div>

          <div className="field">
            <label>{t("server")}</label>
            <div className="row">
              <input dir="ltr" value={server} onChange={(e) => setServer(e.target.value)} placeholder="http://192.168.1.10:8000" />
              <button className="btn" onClick={connect}>{t("connect")}</button>
              {status === "ok" ? <span className="chip green">✓</span> : status === "fail" ? <span className="chip red">✕</span> : null}
            </div>
            <div className="small muted" style={{ marginTop: 4 }}>{t("serverHelp")}</div>
          </div>
          <ErrorBox error={err} />

          <div className="field" style={{ marginTop: 12 }}>
            <label>{t("healthId")}</label>
            <div className="row">
              <input dir="ltr" value={hid} onChange={(e) => setHid(e.target.value)} placeholder="9xxx-xxxx-xxxx" />
              <button className="btn primary" disabled={!hid || busy} onClick={() => signIn(hid, null)}>{t("asCitizen")}</button>
            </div>
          </div>

          {dir.length > 0 && (
            <>
              <div className="row" style={{ justifyContent: "space-between", margin: "14px 0 6px" }}>
                <b>{t("staffDirectory")}</b>
                <input style={{ width: 180 }} value={filter} onChange={(e) => setFilter(e.target.value)} placeholder={t("search")} />
              </div>
              <div className="small muted" style={{ marginBottom: 8 }}>{t("devOnly")}</div>
              <div className="stack" style={{ gap: 6 }}>
                {shown.slice(0, 80).map((d) => (
                  <button key={d.assignment_id} className="dir-item" disabled={busy} onClick={() => signIn(d.health_id, d.assignment_id)}>
                    <span className="chip teal">{roleName(d.role)}</span>
                    <span>{d.name}</span>
                    <span className="grow" />
                    <span className="small muted num">{d.facility_code ?? (d.authority === "krg_moh" ? "KRG" : "national")}</span>
                  </button>
                ))}
              </div>
            </>
          )}
        </div>
      </div>
    </div>
  );
}
