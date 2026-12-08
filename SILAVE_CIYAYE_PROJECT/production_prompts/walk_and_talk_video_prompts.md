# Walk-and-Talk — Image-to-Video Instructions
Rule: whenever a boy speaks, both are **walking side by side** (Matou slightly longer stride), camera tracking with them. Applies to shots 02_02, 02_03, 02_04, 03_03, 04_02, 04_03, 05_02, 05_03, 06_02, 06_03. Per-shot motion text is in `dist/combined_prompts.txt`.

## What runs where
| Need | Where |
|---|---|
| Real leg/arm walking cycle, lip movement, clothes physics | An **image-to-video** generator (keyframe + motion prompt → 4 s clip). Not available inside this session. |
| Camera that walks with them (step bob, sway), subtitles, timing, assembly, audio | Here — `tools/render_scene.cjs` (`walk: true` shots) |

## Template motion prompt (paste with the shot's keyframe)
> Realistic 2D anime, the two boys walk side by side at a natural pace toward camera on a dusty path in Sinjar, natural walking cycle with arms swinging, braids and robe hems swaying with each step, camera tracking backward at the same speed, [SPEAKER] speaks with natural lip movement, the other boy turns his head to listen, 4 seconds, no cuts, consistent faces and costumes.

## Realism checklist for every generated frame
- Real proportions for ages 15 and 13 (not adults, not chibi); height 156 vs 142 cm.
- Feet touch the ground, shadows match the sun direction.
- Sinjar terrain: one limestone ridge, plain beyond, dry grass, fig terraces; modern details (poles, tanks, block houses).
- Costumes exactly per `characters/*_spec.md`.

When a clip comes back from a video tool, save it as `renders/clips/shot_<id>.mp4` and it can replace the still keyframe in assembly.
