# Sony FX3 Hardware Integration Test Plan

**Status: NOT YET EXECUTED.** All camera tests so far ran against `SimulatedPtpCamera` (a protocol simulator in
test fixtures). Nothing in this document has been verified on a real Sony FX3. Record results in the table at the end.

## Equipment
* Sony ILME‑FX3, latest firmware (note the version: MENU → Setup → Setup Option → Version), charged battery, formatted CFexpress A / SD card.
* Android tablet, Android 10+, USB‑C with USB host (OTG) support. Note model, Android version, and whether it lists an external camera in other apps.
* USB‑C ↔ USB‑C data cable (USB 3.x preferred; charge‑only cables will not enumerate).
* HDMI → USB (UVC) capture card + full‑size/micro HDMI cable; USB‑C hub with power delivery if the tablet cannot power the card.
* Optional: a desktop with `gphoto2 --auto-detect` / `--summary` for cross‑checking.

## A. USB detection & permission (camera USB mode: MTP)
| # | Step | Expected |
|---|---|---|
| A1 | Install APK, open app, go to Camera. Plug in FX3 (powered on). | Android shows "Open FX3 Photo Studio?" / USB permission dialog. Log shows `Attached: Sony … (PTP_CAMERA)`. |
| A2 | Tick "Always open…" and allow. | State → Connecting → **Connected · ILME‑FX3**. Firmware + serial shown. "USB image transfer" = Available. |
| A3 | Deny permission instead. | State "USB permission denied"; Reconnect re‑requests. |
| A4 | Unplug cable. | State "Disconnected · USB cable disconnected" within 1 s. No crash. |
| A5 | Re‑plug. | Automatic reconnect (no dialog if "always" was ticked). Open session count increments once. |
| A6 | With app closed, plug camera. | App is offered/launched and opens the Camera screen. |
| A7 | Switch camera to Mass Storage, plug. | Error explaining to switch to MTP / PC Remote. |

## B. Image transfer (MTP)
| # | Step | Expected |
|---|---|---|
| B1 | Shoot 5 JPEG + 5 RAW+JPEG. Camera → Refresh. | All files listed with thumbnails, RAW badge on ARW. |
| B2 | Import new. | Progress bar per file; files appear in Gallery. ARW shows embedded preview. Byte size equals camera file. |
| B3 | Import new again. | 0 imported, all skipped (ledger). |
| B4 | Start import of a large batch, pull cable mid‑file. | "interrupted", no `.part` files left (`Android/data/com.fx3studio.app/files/library/tmp` empty), partial file not in Gallery. Reconnect + Import new transfers the rest only. |
| B5 | Enable "Import new captures automatically", shoot while connected. | New file imported automatically (requires the camera to emit ObjectAdded in MTP mode — record whether it does). |
| B6 | Compare imported ARW with a card‑reader copy (sha256). | Identical. |

## C. PC Remote (experimental)
| # | Step | Expected / record |
|---|---|---|
| C1 | Camera USB mode PC Remote, connect. | Log shows handshake result. Record if "Remote control" = Available. |
| C2 | Live Studio: settings panel. | ISO / shutter / aperture / WB / EV values match the camera display. Only properties the camera reports writable show a dropdown. |
| C3 | Change ISO from tablet. | Camera display updates. Record which properties accept SetControlDeviceA vs need stepping. |
| C4 | Press the shutter button. | Camera fires; image downloaded and shown in Recent within ~3 s. Record JPEG vs RAW behaviour per "PC Remote save destination" setting. |
| C5 | Settings → Enable USB live view; select it in Live Studio. | Record frame rate / whether frames arrive at all. If not, the app must stop with a message — not show a frozen "LIVE". |

## D. HDMI → UVC capture card
| # | Step | Expected |
|---|---|---|
| D1 | Connect card (FX3 HDMI out, info display off). Live Studio. | Card appears as "USB video input". If not listed, the tablet lacks external‑camera HAL support — record model. |
| D2 | Overlays: grid, safe frames, histogram, focus peaking, zoom, full screen. | All work; peaking highlights in‑focus edges. |
| D3 | Shutter with only the card connected. | Frame grab saved at feed resolution, labelled UVC_CAPTURE. |
| D4 | Card + FX3 USB (PC Remote) simultaneously (hub). | Live from card, shutter fires camera via USB. |

## E. Robustness
* 30‑minute session with repeated plug/unplug every 2 min: no duplicate connections (log), no ANR.
* Low battery shutdown of the camera during transfer → handled as disconnect.
* Rotate tablet during transfer → transfer continues.

## Results log
| Date | Tablet / Android | FX3 firmware | Tests passed | Failed / notes |
|---|---|---|---|---|
| | | | | |
