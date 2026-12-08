// Generates concept/storyboard.html from project_manifest.json (simple schematic frames per shot).
// Usage: node tools/build_storyboard.js
import fs from "fs";
import path from "path";

const ROOT = path.resolve(path.dirname(new URL(import.meta.url).pathname), "..");
const data = JSON.parse(fs.readFileSync(path.join(ROOT, "project_manifest.json"), "utf8"));
const names = { MATOU: "مُطو", SAEED: "سعيد" };

const SKY = {
  1: ["#9cc3df", "#f6d7a0", "#e9bd7d"], // early morning
  2: ["#8fbfe3", "#eadcb8", "#d9c39a"], // late morning
  3: ["#86b8de", "#efe1bd", "#d8c094"], // afternoon
  4: ["#6f86a0", "#c9a77a", "#8a6f50"], // gorge, late afternoon
  5: ["#e08a4f", "#f3b468", "#c9814a"], // sunset
  6: ["#2d3d66", "#7b6f9a", "#e3a06a"]  // dusk
};

function boy(x, y, s, who, back = false) {
  const h = who === "MATOU" ? 1 : 0.91;
  const k = s * h;
  const coat = who === "MATOU" ? "#d9d6cc" : "#f4efe3";
  const belt = who === "MATOU" ? `<rect x="${-12 * k}" y="${-8 * k}" width="${24 * k}" height="${4 * k}" fill="#4c3a2a"/>` : `<rect x="${-13 * k}" y="${-12 * k}" width="${26 * k}" height="${8 * k}" fill="#ece4d2" stroke="#c9bda4"/>`;
  const legs = who === "MATOU" ? `<path d="M${-6 * k} ${24 * k} v${12 * k} M${6 * k} ${24 * k} v${12 * k}" stroke="#4a3a2c" stroke-width="${5 * k}"/>` : `<path d="M${-6 * k} ${26 * k} v${8 * k} M${6 * k} ${26 * k} v${8 * k}" stroke="#b9875c" stroke-width="${4.5 * k}"/>`;
  return `<g transform="translate(${x},${y - 36 * k})">${legs}
    <path d="M${-12 * k} ${-28 * k} L${12 * k} ${-28 * k} L${16 * k} ${26 * k} L${-16 * k} ${26 * k}Z" fill="${coat}" stroke="#b8ad96"/>
    ${belt}
    <circle cx="0" cy="${-38 * k}" r="${9 * k}" fill="${back ? "#3a2a1e" : "#c69468"}"/>
    <path d="M${-9.5 * k} ${-40 * k} Q0 ${-56 * k} ${9.5 * k} ${-40 * k}Z" fill="#f4efe4" stroke="#cfc4ae"/>
    <path d="M${-8 * k} ${-36 * k} v${22 * k} M${8 * k} ${-36 * k} v${22 * k}" stroke="#2a1e16" stroke-width="${2.2 * k}"/>
  </g>`;
}

function face(cx, cy, r, who) {
  const brow = who === "SAEED"
    ? `<path d="M${cx - r * .5} ${cy - r * .18} L${cx - r * .15} ${cy - r * .05} M${cx + r * .5} ${cy - r * .18} L${cx + r * .15} ${cy - r * .05}" stroke="#2a1e16" stroke-width="${r * .08}"/>`
    : `<path d="M${cx - r * .5} ${cy - r * .12} Q${cx - r * .32} ${cy - r * .2} ${cx - r * .15} ${cy - r * .12} M${cx + r * .15} ${cy - r * .12} Q${cx + r * .32} ${cy - r * .2} ${cx + r * .5} ${cy - r * .12}" stroke="#2a1e16" stroke-width="${r * .06}" fill="none"/>`;
  const mouth = who === "SAEED" ? `<path d="M${cx - r * .18} ${cy + r * .45} h${r * .36}" stroke="#7a4a3a" stroke-width="${r * .05}"/>` : `<path d="M${cx - r * .2} ${cy + r * .4} Q${cx} ${cy + r * .55} ${cx + r * .2} ${cy + r * .4}" stroke="#7a4a3a" stroke-width="${r * .05}" fill="none"/>`;
  const body = who === "MATOU" ? "#d9d6cc" : "#f4efe3";
  return `<path d="M${cx - r * 1.6} 170 Q${cx} ${cy + r * 1.1} ${cx + r * 1.6} 170Z" fill="${body}" stroke="#b8ad96"/>
  <path d="M${cx - r * .75} ${cy} v${r * 1.9} M${cx + r * .75} ${cy} v${r * 1.9}" stroke="#2a1e16" stroke-width="${r * .14}"/>
  <ellipse cx="${cx}" cy="${cy + r * .1}" rx="${r * .78}" ry="${r * .9}" fill="#c69468"/>
  <path d="M${cx - r * .85} ${cy - r * .2} Q${cx} ${cy - r * 1.55} ${cx + r * .85} ${cy - r * .2}Z" fill="#f4efe4" stroke="#cfc4ae"/>
  ${brow}<circle cx="${cx - r * .32}" cy="${cy + r * .08}" r="${r * .08}" fill="#2a1e16"/><circle cx="${cx + r * .32}" cy="${cy + r * .08}" r="${r * .08}" fill="#2a1e16"/>${mouth}`;
}

function frame(scene, shot) {
  const [a, b, c] = SKY[scene.scene_number];
  const t = shot.type.toLowerCase();
  const n = scene.scene_number;
  let bg = `<defs><linearGradient id="g${shot.shot}" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="${a}"/><stop offset=".65" stop-color="${b}"/><stop offset="1" stop-color="${c}"/></linearGradient></defs>
  <rect width="300" height="170" fill="url(#g${shot.shot})"/>`;
  if (n === 4) bg += `<path d="M0 0 L95 0 L120 170 L0 170Z M300 0 L205 0 L180 170 L300 170Z" fill="#7b6347"/><path d="M150 0 L140 170" stroke="#f3d39a" stroke-width="14" opacity=".35"/>`;
  else bg += `<path d="M0 ${n === 1 ? 95 : 80} C70 ${n === 1 ? 60 : 50} 160 ${n === 1 ? 52 : 40} 300 ${n === 1 ? 72 : 60} L300 125 L0 125Z" fill="${n === 6 ? "#4a4560" : "#c3a77a"}"/>
  <rect y="120" width="300" height="50" fill="${n === 6 ? "#3b3850" : "#d2b07a"}"/>`;
  if (n === 1 || n === 2) bg += `<g fill="#e9dcc3"><rect x="20" y="108" width="40" height="22"/><rect x="66" y="112" width="34" height="18"/></g><rect x="40" y="100" width="8" height="8" fill="#fff"/><line x1="240" y1="70" x2="240" y2="135" stroke="#6b5a44" stroke-width="2"/>`;
  if (n === 2) bg += `<rect x="215" y="98" width="60" height="34" fill="#bfb6a6"/><path d="M222 98 v-10 M235 98 v-10 M248 98 v-10" stroke="#555"/>`;
  if (n === 6) bg += `<g fill="#ffd36b"><circle cx="40" cy="135" r="1.6"/><circle cx="62" cy="140" r="1.6"/><circle cx="90" cy="133" r="1.6"/></g><g transform="translate(250,72)"><path d="M-4 6 L0 -6 L4 6Z" fill="#eee"/></g>`;
  if (shot.shot === "03_02" || shot.shot === "03_03" || shot.shot === "03_04") bg += `<rect x="190" y="128" width="26" height="18" rx="3" fill="#a99a80" stroke="#6b5a44"/><path d="M196 134 l6 6 l6 -6" stroke="#5a4a36" fill="none"/>`;
  if (shot.shot === "04_04") return bg + `<rect width="300" height="170" fill="#8a7253"/><path d="M150 0 C140 60 165 110 150 170" stroke="#4f3e2c" stroke-width="18" opacity=".7"/><g fill="#9fd3ea"><circle cx="152" cy="80" r="3"/><circle cx="148" cy="110" r="3"/><circle cx="153" cy="140" r="3"/></g>`;

  let fig = "";
  const speaker = shot.dialogue?.speaker;
  if (t.includes("close-up") && !t.includes("medium")) {
    const who = t.includes("then") ? speaker || "MATOU" : t.includes("saeed") ? "SAEED" : t.includes("matou") ? "MATOU" : speaker || "SAEED";
    fig = face(150, 80, 34, who);
  } else if (t.includes("medium close-up")) {
    const who = t.includes("saeed") ? "SAEED" : "MATOU";
    fig = face(150, 88, 26, who);
  } else if (t.includes("medium") || t.includes("two-shot")) {
    const solo = t.includes("(matou)") ? "MATOU" : t.includes("(saeed)") ? "SAEED" : null;
    fig = solo ? boy(150, 175, 1.9, solo) : boy(125, 175, 1.7, "MATOU") + boy(178, 175, 1.7, "SAEED");
  } else if (t.includes("low-angle")) {
    fig = boy(130, 165, 1.35, "MATOU") + boy(172, 165, 1.35, "SAEED");
  } else if (t.includes("extreme wide")) {
    fig = boy(146, 120, .35, "MATOU", true) + boy(154, 120, .35, "SAEED", true);
  } else {
    const back = t.includes("behind");
    fig = boy(140, 150, .8, "MATOU", back) + boy(162, 150, .8, "SAEED", back);
  }
  return bg + fig;
}

let cursor = 0;
let html = "";
for (const scene of data.scenes) {
  const dur = scene.shots.reduce((s, x) => s + x.duration_sec, 0);
  html += `<section><h2><span>المشهد ${scene.scene_number}</span> ${scene.title} · ${scene.time_of_day} · ${dur}ث</h2><div class="grid">`;
  for (const shot of scene.shots) {
    const tc = `${String(Math.floor(cursor / 60)).padStart(2, "0")}:${String(cursor % 60).padStart(2, "0")}`;
    const d = shot.dialogue;
    html += `<div class="p"><svg viewBox="0 0 300 170">${frame(scene, shot)}</svg>
      <div class="m"><b>${shot.shot}</b> · ${tc} · ${shot.duration_sec}ث · ${shot.type}</div>
      ${d ? `<div class="d"><b>${names[d.speaker]}:</b> <i dir="ltr">${d.kmr}</i><br><span dir="ltr">${d.en}</span></div>` : `<div class="a">${shot.audio}</div>`}</div>`;
    cursor += shot.duration_sec;
  }
  html += `</div></section>`;
}

const page = `<!DOCTYPE html><html lang="ar"><head><meta charset="utf-8"><title>Storyboard</title><style>
*{box-sizing:border-box;margin:0;padding:0}
body{width:1800px;background:#f3ead8;color:#3a2e22;font-family:"Noto Sans Arabic","Noto Sans","DejaVu Sans",sans-serif;padding:34px;direction:rtl}
h1{text-align:center;font-size:44px}.sub{text-align:center;color:#7a6650;font-size:20px;margin:4px 0 22px}
.steps{display:flex;gap:10px;margin-bottom:24px}.st{flex:1;background:#efe3c9;border-radius:12px;padding:12px 14px;font-size:15px;line-height:1.55}
.st b{display:block;font-size:18px;margin-bottom:2px}.st.me{background:#6f8f5a;color:#fff}.st.you{background:#c99a2e;color:#fff}
section{background:#fbf6ea;border:2px solid #d8c7a6;border-radius:14px;padding:14px;margin-bottom:16px}
h2{font-size:21px;margin-bottom:10px}h2 span{background:#3a2e22;color:#fff;border-radius:8px;padding:2px 10px;margin-left:8px}
.grid{display:grid;grid-template-columns:repeat(5,1fr);gap:12px}
.p svg{width:100%;display:block;border-radius:6px;border:1px solid #cbb994}
.m{font-size:13px;margin-top:5px;direction:ltr;text-align:left}.d{font-size:14px;margin-top:3px;line-height:1.45}.a{font-size:13px;color:#6b5a44;margin-top:3px;direction:ltr;text-align:left}
.legend{display:flex;gap:26px;justify-content:center;font-size:15px;margin-top:6px}
</style></head><body>
<h1>سرّ الجبل — Silavê Çiyayê · لوحة القصة (Storyboard)</h1>
<div class="sub">6 مشاهد · 25 لقطة · 01:35 · رسوم تخطيطية لتحديد الكادر والتوقيت فقط — ليست الرسم النهائي</div>
<div class="steps">
 <div class="st me"><b>1 · أنا</b>ملف المشروع + الأوامر لكل لقطة ✓</div>
 <div class="st you"><b>2 · أنت</b>توليد صورة لكل لقطة بالأوامر (combined_prompts)</div>
 <div class="st you"><b>3 · أنت</b>تسجيل صوت مطو وسعيد (voice sheet)</div>
 <div class="st me"><b>4 · أنا</b>أنيماتيك كل مشهد: حركة كاميرا + ترجمة + ريح</div>
 <div class="st me"><b>5 · أنا</b>تركيب الأصوات + المؤثرات على التايملاين</div>
 <div class="st me"><b>6 · أنا</b>فيلم أنيماتيك كامل 01:35 + ملفات المونتاج</div>
</div>
${html}
<div class="legend"><span>الأطول بمعطف رمادي فاتح وحزام داكن = مُطو</span><span>الأقصر بثوب أبيض ووشاح = سعيد</span><span>الحاجبان المعقودان = سعيد</span></div>
</body></html>`;
fs.writeFileSync(path.join(ROOT, "concept", "storyboard.html"), page, "utf8");
console.log("Wrote concept/storyboard.html");
