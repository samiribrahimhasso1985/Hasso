# Motion & Animatic Specs (Scenes 01–06)
Per-shot motion prompts live in `project_manifest.json` (`motion` field) and are compiled into `dist/combined_prompts.txt`.

## Global motion rules
- 24 fps. Camera moves slow and motivated (push-in, track, tilt, pull-back). No shaky cam except 01_04 (subtle).
- Wind is the main secondary motion: braids, sleeves, sash, coat hem, dry grass. Strength: 01–02 light · 03 moderate · 04 almost none (gorge) · 05 strong · 06 light breeze.
- Expressions follow the model sheets: Matou calm → gentle smile; Saeed neutral → serious → determined (05_03 is his turn).
- Height difference always visible in two-shots (156 vs 142 cm).
- Lip-sync only on dialogue shots (see voice sheet); mouths closed elsewhere.

## Animatic pipeline (what runs here in Claude Code)
1. `npm run build` → `dist/timeline.json` (shot list with frame ranges, expected file names `renders/shot_XX_YY.mp4`).
2. For each shot: keyframe image (from generation tool) → `keyframes/shot_XX_YY.png`.
3. Animatic: Playwright + ffmpeg pan/zoom on the keyframe with subtitles (method proven in `scenes/scene00_intro`).
4. Assemble: ffmpeg concat in timeline order + voice files from `audio/vo/` + ambience → `renders/animatic_full.mp4`.
5. Final animation/edit in external tools (generation/animation tool, DaVinci Resolve) using `timeline.json` / `master_shot_sheet.csv`.
