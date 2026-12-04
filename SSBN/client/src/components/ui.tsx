import { useState, type ReactNode } from "react";
import { ApiError } from "../api";
import { getLang, roleName, setLang, t, type Lang } from "../i18n";
import { useSession } from "../session";

export function LangSwitch({ onChange }: { onChange?: () => void }) {
  const cur = getLang();
  const opts: [Lang, string][] = [["ar", "عربي"], ["ckb", "کوردی"], ["en", "EN"]];
  return (
    <div className="lang">
      {opts.map(([l, label]) => (
        <span key={l} className={cur === l ? "on" : ""} style={{ cursor: "pointer" }}
              onClick={() => { setLang(l); onChange?.(); }}>{label}</span>
      ))}
    </div>
  );
}

export function errorText(e: unknown): string {
  if (e instanceof ApiError) return e.code === "network" ? t("networkError") : e.message || e.code;
  return String(e);
}

export function ErrorBox({ error }: { error: unknown }) {
  if (!error) return null;
  return <div className="err">{errorText(error)}</div>;
}

export function Modal({ title, onClose, children }: { title: string; onClose: () => void; children: ReactNode }) {
  return (
    <div className="modal-bg" onClick={onClose}>
      <div className="modal" onClick={(e) => e.stopPropagation()}>
        <h2>{title}</h2>
        {children}
      </div>
    </div>
  );
}

export function PortalSwitch() {
  const { me, switchPortal } = useSession();
  const [err, setErr] = useState<unknown>(null);
  const value = me.active_portal.assignment_id ?? "";
  return (
    <>
      <select className="portal-select" value={value} title={t("portal")}
              onChange={(e) => switchPortal(e.target.value || null).catch(setErr)}>
        {me.portals.filter((p) => p.usable).map((p) => (
          <option key={p.assignment_id ?? "citizen"} value={p.assignment_id ?? ""}>
            {p.role === "citizen" ? t("citizenPortal") :
              `${roleName(p.role)}${p.specialty ? " · " + p.specialty.replace(/_/g, " ") : ""}${p.facility_name ? " · " + p.facility_name : ""}`}
          </option>
        ))}
      </select>
      {err ? <span className="chip red">{errorText(err)}</span> : null}
    </>
  );
}

export interface NavItem { key: string; label: string; badge?: number }

export function Shell({ title, subtitle, nav, active, onNav, children, footer }: {
  title: string; subtitle: string; nav: NavItem[]; active: string; onNav: (k: string) => void;
  children: ReactNode; footer?: string;
}) {
  const { me, signOut, refresh } = useSession();
  return (
    <div className="app">
      <aside className="side">
        <div className="brand"><div className="logo">S</div>
          <div>SSBN<div className="small" style={{ color: "#7fa0b5", fontWeight: 500 }}>{subtitle}</div></div></div>
        {nav.map((n) => (
          <div key={n.key} className={"nav" + (n.key === active ? " on" : "")} onClick={() => onNav(n.key)}>
            {n.label}{n.badge ? <span className="badge">{n.badge}</span> : null}
          </div>
        ))}
        <div className="grow" />
        <div className="small" style={{ color: "#6f8799" }}>{footer}</div>
      </aside>
      <main className="main">
        <div className="topbar">
          <h1>{title}</h1>
          <PortalSwitch />
          <div className="grow" />
          <span className="synthetic">{t("synthetic")}</span>
          <LangSwitch onChange={refresh} />
          <div className="avatar" title={me.name_ar}>{me.name_ar.slice(0, 1)}</div>
          <button className="btn sm" onClick={signOut}>{t("signOut")}</button>
        </div>
        {children}
      </main>
    </div>
  );
}

export const fmtDate = (s?: string | null) => (s ? new Date(s).toLocaleDateString(getLang() === "en" ? "en-GB" : "ar-IQ-u-nu-latn") : "");
export const fmtTime = (s?: string | null) =>
  s ? new Date(s).toLocaleString(getLang() === "en" ? "en-GB" : "ar-IQ-u-nu-latn", { dateStyle: "short", timeStyle: "short" }) : "";

export function interpChip(i: string | null) {
  if (i === "H") return <span className="chip amber">↑</span>;
  if (i === "L") return <span className="chip amber">↓</span>;
  if (i === "N") return <span className="chip green">✓</span>;
  return null;
}
