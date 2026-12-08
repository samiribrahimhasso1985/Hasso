// Build production outputs for SILAVÊ ÇIYAYÊ from project_manifest.json.
// Usage: node build_project.js   (run inside SILAVE_CIYAYE_PROJECT/)
// Outputs in ./dist:
//   scene_timings_report.md  master_shot_sheet.csv  combined_prompts.txt
//   timeline.json  subtitles_en.srt  subtitles_kmr.srt  voice_recording_sheet.md
import fs from "fs";
import path from "path";

const ROOT = path.dirname(new URL(import.meta.url).pathname);
const INPUT_FILE = path.join(ROOT, "project_manifest.json");
const OUT_DIR = path.join(ROOT, "dist");

const tc = (s) => `${String(Math.floor(s / 60)).padStart(2, "0")}:${String(s % 60).padStart(2, "0")}`;
const srtTc = (s) => `00:${tc(s)},000`;
const csv = (v) => `"${String(v ?? "").replace(/"/g, '""')}"`;

function run() {
  if (!fs.existsSync(INPUT_FILE)) {
    console.error("Missing project_manifest.json next to build_project.js.");
    process.exit(1);
  }
  const data = JSON.parse(fs.readFileSync(INPUT_FILE, "utf8"));
  const P = data.project;
  const chars = Object.fromEntries(data.characters.map((c) => [c.id, c]));
  const characterLock = `Consistent character design: ${data.characters.map((c) => c.prompt_lock).join(" and ")}`;
  fs.mkdirSync(OUT_DIR, { recursive: true });

  let cursor = 0;
  let totalShots = 0;
  const md = [];
  const rows = [["Scene_No", "Scene_ID", "Shot_ID", "Start_TC", "End_TC", "Duration_Sec", "Shot_Type", "Audio", "Speaker", "Kurmanji", "English"].join(",")];
  const prompts = [`# ${P.title} — COMBINED SHOT & MOTION PROMPTS`, `Style Lock: ${P.style_lock}`, `Environment Lock: ${P.environment_lock}`, `Character Lock: ${characterLock}`, `Negative: ${P.negative_prompt}`, ""];
  const timeline = { title: P.title, fps: P.fps, aspect_ratio: P.aspect_ratio, clips: [] };
  const srtEn = [];
  const srtKmr = [];
  const voice = [`# Voice Recording Sheet — ${P.title}`, "", "| Shot | Timecode | Max length | Speaker | Kurmanji | English | Delivery |", "| --- | --- | --- | --- | --- | --- | --- |"];

  for (const scene of data.scenes) {
    const sceneStart = cursor;
    md.push(`## Scene ${scene.scene_number}: ${scene.title} (${scene.time_of_day})`, `_Location basis: ${scene.location_basis}_`, "", "| Shot | Start | End | Dur | Camera / Framing | Audio & Dialogue |", "| :--- | :---: | :---: | :---: | :--- | :--- |");
    prompts.push("==================================================", `SCENE ${String(scene.scene_number).padStart(2, "0")}: ${scene.title.toUpperCase()} (${scene.time_of_day})`, "==================================================", "");

    for (const shot of scene.shots) {
      const start = cursor;
      const end = start + shot.duration_sec;
      const d = shot.dialogue;
      const speaker = d ? chars[d.speaker]?.name_ar ?? d.speaker : "";
      const audioText = d ? `${speaker}: "${d.kmr}" (${d.en})` : shot.audio;

      md.push(`| ${shot.shot} | ${tc(start)} | ${tc(end)} | ${shot.duration_sec}s | ${shot.type} | ${audioText} |`);
      rows.push([scene.scene_number, csv(scene.id), csv(shot.shot), tc(start), tc(end), shot.duration_sec, csv(shot.type), csv(shot.audio), csv(speaker), csv(d?.kmr), csv(d?.en)].join(","));
      prompts.push(
        `[SHOT ${shot.shot}] (${tc(start)} -> ${tc(end)} | ${shot.duration_sec}s | ${shot.type})`,
        `Audio / Dialogue: ${audioText}`,
        `Image Prompt: ${P.style_lock}, ${shot.type}, ${scene.environment_prompt}, ${characterLock}, aspect ratio ${P.aspect_ratio}. Negative: ${P.negative_prompt}.`,
        `Motion Prompt: ${shot.motion ?? `Subtle cinematic anime motion for ${shot.type} over ${shot.duration_sec} seconds.`}`,
        ""
      );
      timeline.clips.push({ scene: scene.scene_number, shot: shot.shot, start_sec: start, end_sec: end, start_frame: start * P.fps, end_frame: end * P.fps, type: shot.type, file: `renders/shot_${shot.shot}.mp4`, dialogue: d ?? null });
      if (d) {
        const n = srtEn.length / 4 + 1;
        srtEn.push(String(n), `${srtTc(start)} --> ${srtTc(end)}`, d.en, "");
        srtKmr.push(String(n), `${srtTc(start)} --> ${srtTc(end)}`, d.kmr, "");
        voice.push(`| ${shot.shot} | ${tc(start)} | ${shot.duration_sec}s | ${speaker} | ${d.kmr} | ${d.en} | ${d.delivery ?? ""} |`);
      }
      cursor = end;
      totalShots += 1;
    }
    md.push("", `**Scene Subtotal:** ${cursor - sceneStart}s (${tc(sceneStart)} → ${tc(cursor)})`, "");
  }

  const header = [`# ${P.title} — Timeline & Production Report`, `- **Style:** ${P.style}`, `- **Aspect Ratio / FPS:** ${P.aspect_ratio} @ ${P.fps}fps`, `- **Total Scenes:** ${data.scenes.length}`, `- **Total Shots:** ${totalShots}`, `- **Total Runtime:** ${cursor}s (${tc(cursor)})`, ""];
  timeline.total_sec = cursor;

  const w = (name, text) => fs.writeFileSync(path.join(OUT_DIR, name), text, "utf8");
  w("scene_timings_report.md", [...header, ...md].join("\n"));
  w("master_shot_sheet.csv", "﻿" + rows.join("\n")); // BOM so Excel shows Arabic correctly
  w("combined_prompts.txt", prompts.join("\n"));
  w("timeline.json", JSON.stringify(timeline, null, 2));
  w("subtitles_en.srt", srtEn.join("\n"));
  w("subtitles_kmr.srt", srtKmr.join("\n"));
  w("voice_recording_sheet.md", voice.join("\n") + "\n\nAll Kurmanji lines must be checked by a native Shingal speaker before recording.\n");

  console.log(`Generated 7 files in ./dist (${data.scenes.length} scenes, ${totalShots} shots, ${cursor}s = ${tc(cursor)}).`);
}

run();
