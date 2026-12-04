import { useEffect, useState } from "react";
import { api } from "../api";
import { ErrorBox, Shell, fmtTime } from "../components/ui";
import { t } from "../i18n";

interface Gov { governorate: string; authority: string; facilities: number; beds_total: number; beds_occupied: number;
  icu_free: number; registered: number; doctors: number; stock_below_min: number; critical_pending: number;
  incidents_7d: number; occupancy_pct: number | null; band: string | null; doctors_per_10k_registered: number | null }
interface National { generated_at: string;
  national: { occupancy_pct: number | null; icu_free: number; icu_total: number; stock_below_min: number;
    critical_pending: number; incidents_7d: number; facilities: number; registered: number };
  governorates: Gov[];
  stock_alerts: { governorate: string; item: string; quantity: number; min_level: number; days_of_cover: number | null }[];
  signals: { governorate: string; type: string; text_ar: string; rule: string }[]; note: string }

// Schematic tile map: [English name used by the server, Arabic label, column, row, column span].
const MAP: [string, string, number, number, number][] = [
  ["Duhok", "دهوك", 3, 1, 1], ["Erbil", "أربيل", 4, 1, 1], ["Sulaymaniyah", "السليمانية", 5, 1, 1], ["Halabja", "حلبجة", 6, 1, 1],
  ["Nineveh", "نينوى", 2, 2, 1], ["Saladin", "صلاح الدين", 3, 2, 1], ["Kirkuk", "كركوك", 4, 2, 1], ["Diyala", "ديالى", 5, 2, 1],
  ["Anbar", "الأنبار", 1, 3, 2], ["Baghdad", "بغداد", 3, 3, 1], ["Wasit", "واسط", 4, 3, 1],
  ["Karbala", "كربلاء", 2, 4, 1], ["Babil", "بابل", 3, 4, 1], ["Qadisiyyah", "القادسية", 4, 4, 1], ["Maysan", "ميسان", 5, 4, 1],
  ["Najaf", "النجف", 2, 5, 1], ["Muthanna", "المثنى", 3, 5, 1], ["Dhi Qar", "ذي قار", 4, 5, 1], ["Basra", "البصرة", 5, 5, 1],
];
const AR = Object.fromEntries(MAP.map(([en, ar]) => [en, ar]));
const SIGNAL_CHIP: Record<string, string> = { capacity: "red", medicine: "amber", workforce: "blue" };
const SIGNAL_LABEL: Record<string, string> = { capacity: "سعة", medicine: "دواء", workforce: "قوى عاملة" };

export default function CommandCenter() {
  const [d, setD] = useState<National | null>(null);
  const [err, setErr] = useState<unknown>(null);
  const [sel, setSel] = useState<string | null>(null);
  const load = () => api<National>("/analytics/national").then((x) => { setD(x); setErr(null); }).catch(setErr);
  useEffect(() => { load(); const id = setInterval(load, 120000); return () => clearInterval(id); }, []);

  const byName = Object.fromEntries((d?.governorates ?? []).map((g) => [g.governorate, g]));
  const g = sel ? byName[sel] : null;
  const n = d?.national;

  return (
    <Shell title={t("nationalPicture")} subtitle={t("commandCenter")} active="map" onNav={() => {}}
           footer="أرقام مجمّعة فقط، دون أي هوية مريض. الإشارات قواعد شفافة استشارية، والقرار للسلطة الصحية."
           nav={[{ key: "map", label: t("nationalPicture") }]}>
      <div className="content" style={{ gridTemplateColumns: "1fr" }}>
        <ErrorBox error={err} />
        {n && (
          <div className="card row wrap" style={{ gap: 0 }}>
            {[["إشغال الأسرّة", `${n.occupancy_pct ?? "—"}%`],
              ["أسرّة عناية متاحة", `${n.icu_free} / ${n.icu_total}`],
              ["نتائج حرجة لم تُستلم", n.critical_pending],
              ["أدوية دون الحد الأدنى", n.stock_below_min],
              ["حوادث آخر 7 أيام", n.incidents_7d],
              ["مسجّلون", n.registered.toLocaleString("en")],
              ["مؤسسات", n.facilities]].map(([l, v]) => (
              <div key={String(l)} className="kpi grow"><div className="label">{l}</div><div className="value num">{v}</div></div>))}
          </div>
        )}
        <div style={{ display: "grid", gridTemplateColumns: "minmax(0,1.3fr) minmax(0,1fr)", gap: 14 }}>
          <div className="card">
            <div className="sec-h"><h2>إشغال الأسرّة حسب المحافظة</h2>
              <span className="small muted">{d ? fmtTime(d.generated_at) : t("loading")}</span></div>
            <div className="map">
              {MAP.map(([en, ar, c, r, s]) => {
                const x = byName[en];
                return (
                  <div key={en} className={`tile b-${x?.band ?? "none"} ${x?.authority === "krg_moh" ? "krg" : ""}`}
                       style={{ gridColumn: `${c}/span ${s}`, gridRow: r, cursor: "pointer", outlineColor: sel === en ? "#0b2233" : undefined }}
                       onClick={() => setSel(en)}>
                    <div className="n">{ar}</div>
                    <div><div className="v num">{x?.occupancy_pct ?? "—"}%</div>
                      <div className="s">عناية متاحة <span className="num">{x?.icu_free ?? 0}</span></div></div>
                  </div>);
              })}
            </div>
            <div className="legend row small muted" style={{ padding: "4px 18px 14px", gap: 12 }}>
              <span><i className="b-low" style={{ display: "inline-block", width: 10, height: 10, borderRadius: 3 }} /> &lt;70%</span>
              <span><i className="b-medium" style={{ display: "inline-block", width: 10, height: 10, borderRadius: 3 }} /> 70–85%</span>
              <span><i className="b-high" style={{ display: "inline-block", width: 10, height: 10, borderRadius: 3 }} /> 85–92%</span>
              <span><i className="b-critical" style={{ display: "inline-block", width: 10, height: 10, borderRadius: 3 }} /> &gt;92%</span>
              <span>إطار متقطع: وزارة صحة إقليم كوردستان</span>
            </div>
          </div>

          <div className="stack">
            {g && (
              <div className="card pad">
                <div className="row" style={{ justifyContent: "space-between" }}><h2 style={{ fontSize: 17 }}>{AR[g.governorate]}</h2>
                  <span className="chip gray">{g.authority === "krg_moh" ? "KRG MoH" : "Federal MoH"}</span></div>
                <div className="grid2" style={{ marginTop: 8 }}>
                  {[["الأسرّة", `${g.beds_occupied}/${g.beds_total}`], ["عناية متاحة", g.icu_free], ["الأطباء", g.doctors],
                    ["لكل 10 آلاف مسجّل", g.doctors_per_10k_registered ?? "—"], ["أدوية ناقصة", g.stock_below_min],
                    ["نتائج حرجة معلّقة", g.critical_pending], ["حوادث 7 أيام", g.incidents_7d], ["مسجّلون", g.registered]].map(([l, v]) => (
                    <div key={String(l)}><div className="small muted">{l}</div><b className="num">{v}</b></div>))}
                </div>
              </div>
            )}
            <div className="card">
              <div className="sec-h"><h2>إشارات للتخطيط</h2><span className="small muted">قواعد، لا ذكاء اصطناعي</span></div>
              <table><tbody>
                {d?.signals.map((s, i) => (
                  <tr key={i} style={{ cursor: "pointer" }} onClick={() => setSel(s.governorate)}>
                    <td><span className={`chip ${SIGNAL_CHIP[s.type] ?? "gray"}`}>{SIGNAL_LABEL[s.type] ?? s.type}</span></td>
                    <td>{AR[s.governorate] ?? s.governorate}</td><td>{s.text_ar}</td>
                    <td className="small muted" dir="ltr">{s.rule}</td></tr>))}
              </tbody></table>
            </div>
          </div>
        </div>

        <div className="card">
          <div className="sec-h"><h2>تنبيهات مخزون الأدوية الأساسية</h2></div>
          <table><thead><tr><th>المحافظة</th><th>الدواء</th><th>الكمية</th><th>الحد الأدنى</th><th>يكفي</th></tr></thead><tbody>
            {d?.stock_alerts.map((s, i) => (
              <tr key={i}><td>{AR[s.governorate] ?? s.governorate}</td><td dir="ltr">{s.item}</td><td className="num">{s.quantity}</td>
                <td className="num">{s.min_level}</td>
                <td>{s.days_of_cover == null ? "—" : <span className={`chip ${s.days_of_cover < 14 ? "red" : "amber"}`}>{s.days_of_cover} يوماً</span>}</td></tr>))}
          </tbody></table>
        </div>
        {d && <div className="small muted">{d.note}</div>}
      </div>
    </Shell>
  );
}
