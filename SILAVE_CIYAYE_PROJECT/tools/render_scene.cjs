// Render an animatic MP4 for one scene from keyframes + project_manifest.json.
// Usage: node tools/render_scene.cjs <sceneNumber>
// Needs keyframes/shot_<id>.png (e.g. keyframes/shot_01_01.png). Missing keyframes reuse the previous one.
// Output: renders/scene_<NN>.mp4 (1920x1080, manifest fps, English subtitles, wind ambience).
const fs = require("fs");
const path = require("path");
const { execFileSync } = require("child_process");
const { chromium } = require("playwright");

const ROOT = path.resolve(__dirname, "..");
const data = JSON.parse(fs.readFileSync(path.join(ROOT, "project_manifest.json"), "utf8"));
const sceneNo = Number(process.argv[2]);
const scene = data.scenes.find((s) => s.scene_number === sceneNo);
if (!scene) { console.error("Unknown scene", process.argv[2]); process.exit(1); }
const FPS = data.project.fps;
const NN = String(sceneNo).padStart(2, "0");

// camera move per shot type: [scaleFrom, scaleTo, xFrom, xTo, yFrom, yTo] (x/y in % of frame)
function move(type) {
  const t = type.toLowerCase();
  if (t.includes("extreme wide")) return [1.18, 1.0, 0, 0, 0, 0];            // pull back
  if (t.includes("establishing") || t.includes("high side")) return [1.1, 1.1, 3, -3, 0, 0]; // pan
  if (t.includes("tracking")) return [1.04, 1.14, 0, 0, 1, -1];             // push follow
  if (t.includes("low-angle")) return [1.12, 1.12, 0, 0, 3, -3];            // tilt up
  if (t.includes("close-up")) return [1.04, 1.1, 0, 0, 0, 0];               // slow push-in
  return [1.03, 1.09, 0, 0, 0, 0];                                          // gentle push
}

const kfDir = path.join(ROOT, "keyframes");
let last = null;
const shots = scene.shots.map((s) => {
  const f = path.join(kfDir, `shot_${s.shot}.png`);
  const img = fs.existsSync(f) ? f : last;
  if (!img) { console.error(`No keyframe for ${s.shot} (and none before it).`); process.exit(1); }
  last = img;
  return { id: s.shot, dur: s.duration_sec, img: "file://" + img, mv: move(s.type), sub: s.dialogue?.en ?? "", walk: !!s.walk };
});

const html = `<!DOCTYPE html><html><head><meta charset="utf-8"><style>
*{margin:0;padding:0}html,body{width:1920px;height:1080px;overflow:hidden;background:#000;font-family:"Noto Sans","DejaVu Sans",sans-serif}
#v{position:absolute;left:0;top:0;width:1920px;height:1080px;overflow:hidden}
#v img{position:absolute;left:0;top:0;width:1920px;height:1080px;object-fit:cover;display:none}
#sub{position:absolute;left:0;right:0;bottom:92px;text-align:center}
#sub span{display:inline-block;color:#fff;font-size:46px;font-weight:600;padding:6px 18px;text-shadow:0 0 6px #000,0 2px 4px #000,0 0 2px #000}
.bar{position:absolute;left:0;right:0;height:70px;background:#000}#fade{position:absolute;inset:0;background:#000}
</style></head><body><div id="v">${shots.map((s, i) => `<img id="i${i}" src="${s.img}">`).join("")}</div>
<div id="sub"><span id="st"></span></div><div class="bar" style="top:0"></div><div class="bar" style="bottom:0"></div><div id="fade"></div>
<script>
const S=${JSON.stringify(shots.map(({ dur, mv, sub, walk }) => ({ dur, mv, sub, walk })))};
const ease=x=>x<0?0:x>1?1:x*x*(3-2*x);const lerp=(a,b,k)=>a+(b-a)*k;
const total=S.reduce((a,s)=>a+s.dur,0);
function setT(t){let acc=0,idx=S.length-1;for(let i=0;i<S.length;i++){if(t<acc+S[i].dur){idx=i;break;}acc+=S[i].dur;}
 const s=S[idx],k=ease((t-acc)/s.dur),m=s.mv;
 document.querySelectorAll('#v img').forEach((e,i)=>e.style.display=i===idx?'block':'none');
 const el=document.getElementById('i'+idx);
 const lt=t-acc;const by=s.walk?Math.abs(Math.sin(lt*Math.PI*1.9))*0.45:0;const bx=s.walk?Math.sin(lt*Math.PI*0.95)*0.18:0;const rz=s.walk?Math.sin(lt*Math.PI*0.95)*0.12:0;
 el.style.transform='scale('+(lerp(m[0],m[1],k)+(s.walk?0.03:0))+') translate('+(lerp(m[2],m[3],k)+bx)+'%,'+(lerp(m[4],m[5],k)-by)+'%) rotate('+rz+'deg)';
 const sub=s.sub&&(t-acc)>0.3&&(t-acc)<s.dur-0.2?s.sub:'';document.getElementById('st').textContent=sub;
 document.getElementById('fade').style.opacity=Math.max(1-ease(t/0.6),ease((t-(total-0.6))/0.6));}
setT(0);</script></body></html>`;

const work = path.join(ROOT, "renders", `_work_scene_${NN}`);
fs.rmSync(work, { recursive: true, force: true });
fs.mkdirSync(path.join(work, "frames"), { recursive: true });
fs.writeFileSync(path.join(work, "scene.html"), html);

(async () => {
  const total = shots.reduce((a, s) => a + s.dur, 0);
  const n = Math.round(total * FPS);
  const b = await chromium.launch();
  const p = await b.newPage({ viewport: { width: 1920, height: 1080 } });
  await p.goto("file://" + path.join(work, "scene.html"));
  await p.waitForTimeout(500);
  for (let f = 0; f < n; f++) {
    await p.evaluate((t) => setT(t), f / FPS);
    await p.screenshot({ path: path.join(work, "frames", `f${String(f).padStart(5, "0")}.png`) });
  }
  await b.close();
  const out = path.join(ROOT, "renders", `scene_${NN}.mp4`);
  execFileSync("ffmpeg", ["-y", "-loglevel", "error", "-framerate", String(FPS), "-i", path.join(work, "frames", "f%05d.png"),
    "-f", "lavfi", "-i", `anoisesrc=d=${total}:c=brown:a=0.5`,
    "-filter_complex", `[1:a]lowpass=f=500,volume=0.3,afade=t=in:d=0.8,afade=t=out:st=${total - 0.8}:d=0.8,aformat=channel_layouts=stereo[a]`,
    "-map", "0:v", "-map", "[a]", "-c:v", "libx264", "-pix_fmt", "yuv420p", "-crf", "18", "-c:a", "aac", "-shortest", out]);
  fs.rmSync(work, { recursive: true, force: true });
  console.log(`Wrote ${path.relative(ROOT, out)} (${total}s, ${n} frames)`);
})();
