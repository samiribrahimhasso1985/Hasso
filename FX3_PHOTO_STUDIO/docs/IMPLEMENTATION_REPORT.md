# Implementation Report – FX3 Photo Studio 1.0.0

Build environment: Linux container, JDK 21, Gradle 8.14.3, AGP 8.11.1, Kotlin 2.1.21, compileSdk/targetSdk 35, minSdk 29.
No Android device, emulator or Sony FX3 was available to the build environment.

## Build results (actual Gradle output)
| Artifact | Result |
|---|---|
| `./gradlew clean … test … assembleDebug assembleRelease` | **BUILD SUCCESSFUL** |
| `app/build/outputs/apk/debug/app-debug.apk` | ~95 MB, signed with the Android debug key, verified with `apksigner` |
| `app/build/outputs/apk/release/app-release-unsigned.apk` | ~27 MB (R8 shrinking). **Unsigned** – no signing configuration was provided (see README). |

## Automated tests (all passing)
| Module | Tests | Kind | What they cover |
|---|---|---|---|
| domain | 29 | JVM unit | Pipeline identity & input preservation, exposure/WB/contrast/saturation/HSL/curves/vignette/grain/NR/sharpen, all 22 filters change the image, intensity scaling, curve composition, JSON round‑trips, preset import/export, blur & exposure warnings, dHash duplicates, bursts & best shot, auto colour, USB class detection, re‑plug identity, RAW embedded‑JPEG extraction, print layout & pagination, share token expiry/validation, masks, compositing, skin smoothing confinement |
| camera-ptp | 10 | JVM unit, **simulated device** | Container codec, strings, OpenSession/DeviceInfo, 3 MB multi‑packet transfer, mid‑transfer disconnect, error propagation, ObjectAdded events, Sony handshake/properties/ISO change/shutter/captured‑image download/live‑view frame, non‑Sony rejection, value formatting |
| camera-sony | 10 | JVM unit, **simulated device** | Auto‑connect on attach, permission grant/deny, duplicate‑connection prevention, detach → auto‑reconnect on new device node, Mass Storage guidance, UVC card not claimed, import with progress + dedupe + disconnect mid‑file (partial removed) + resume, remote capture & writable‑only settings, remote unavailable without Sony extension |
| data | 10 | Robolectric | Read‑only originals never modified by edits, no overwrite on same name, failed transfer leaves no file, RAW preview extraction on import, import ledger, customers/sessions/search/secure delete, favorites/albums/custom filters, backup → restore round‑trip, storage stats/secure delete, settings persistence |
| app | 6 | Robolectric + Compose | Real `MainActivity` launches and every one of 12 destinations opens; Camera screen never shows "Connected" without a camera; QR share server over real HTTP (token required, HTML escaping, image served, out‑of‑share index rejected, expiry); screenshots EN landscape / AR RTL / DE portrait |
| **Total** | **65** | | |

## Feature status
Legend: ✅ implemented & automatically tested · 🟡 implemented, compiled, **not verified on a device** · 🔶 implemented, **experimental / unverified with FX3** · ⛔ not supported (documented)

### Camera connection
| Feature | Status |
|---|---|
| USB attach/detach detection, permission request, "always open" via device filter, auto launch to Camera screen | ✅ logic (simulated) · 🟡 on Android hardware |
| PTP session, DeviceInfo, capability detection, duplicate‑connection prevention, auto‑reconnect, manual reconnect, connection log | ✅ simulated · 🟡 real FX3 |
| MTP image transfer with progress, RAW+JPEG filters, dedupe ledger, interrupted‑transfer cleanup, auto‑import on ObjectAdded | ✅ simulated · 🟡 real FX3 |
| Sony PC Remote: properties (ISO, shutter, aperture, EV, WB, focus, battery), set writable values, shutter + download | 🔶 |
| USB (PTP) live view | 🔶 (off by default) |
| HDMI → UVC capture‑card live view, histogram, focus peaking, grid, safe frames, zoom, full screen, still/frame grab | 🟡 (requires tablet external‑camera HAL) |
| Mass Storage mode | ⛔ (explained in UI) |
| Sony Camera Remote SDK | ⛔ no Android version exists |

### Imaging & AI
| Feature | Status |
|---|---|
| Non‑destructive editor: exposure, contrast, highlights, shadows, temperature, tint, saturation, vibrance, sharpness, clarity, vignette, grain, fade, B&W, RGB/per‑channel curves, 8‑band HSL, crop ratios & insets, straighten, 90° rotate, flip, keystone, noise reduction; undo/redo; hold‑to‑compare; save; export | ✅ CPU pipeline · 🟡 GPU path & UI on device |
| GPU acceleration (OpenGL ES 3.0, falls back to CPU) | 🟡 |
| 22 filters in 5 categories + custom, favorites, intensity, live previews, JSON import/export, batch apply | ✅ pipeline · 🟡 UI on device |
| Face detection, skin retouch, eye enhancement, portrait lighting, background removal/replacement (colour/image/blur) – ML Kit bundled models, offline | 🟡 (algorithms unit‑tested; ML Kit models need a device) |
| Photo enhancement & automatic colour correction (algorithmic, produce editable parameters) | ✅ |
| Quality analysis (blur, face sharpness, exposure warnings), duplicates, burst grouping, best‑shot recommendation (never deletes) | ✅ |
| Optional cloud AI with per‑upload consent and HTTPS‑only endpoint | 🟡 (no server contract tested) |
| RAW (ARW) organisation with embedded JPEG preview | ✅ (synthetic TIFF) · 🟡 real FX3 ARW files |
| Full RAW demosaicing | ⛔ |

### Studio management
| Feature | Status |
|---|---|
| Customers, sessions, notes, search, active customer for captures, export customer photos, secure delete | ✅ data · 🟡 UI on device |
| Gallery: albums, customer folders, search, favorites, edited/RAW/unassigned filters, multi‑select, export originals/edited, storage stats, file import | ✅ data · 🟡 UI |
| Backup/restore ZIP via Storage Access Framework | ✅ |
| Printing via Android Print Framework: paper sizes, margins, spacing, grid or fixed image size, fit/fill, copies, cut marks, preview, multi‑photo; ID/passport templates (no compliance claim) | ✅ layout · 🟡 real printers |
| QR sharing: token‑protected LAN server with expiry & revoke, optional HTTPS share‑link server, Android share sheet | ✅ server · 🟡 phones on Wi‑Fi |
| Lighting presets with draggable diagrams and camera/lens data (planning only) | 🟡 |
| Settings (USB, import, export quality, storage, AI, offline, language EN/DE/AR with RTL, theme, backup, privacy) | ✅ persistence · 🟡 UI |

## Known limitations / honest notes
* Camera behaviour on real hardware (USB mode names, ObjectAdded events in MTP mode, PC Remote property encoding, live view) is **unverified**. Execute docs/HARDWARE_TEST_PLAN.md.
* Changing the storage location applies to new imports; existing files keep their paths.
* Secure delete overwrites file contents before deletion; on flash storage, wear levelling may retain old blocks (Android's file‑based encryption protects them).
* The LAN share server uses plain HTTP inside the studio network; access requires a 128‑bit expiring token. Use the HTTPS share‑link server for internet delivery.
* Some technical camera/log messages are English only; all navigation, labels and actions are translated.
* The debug APK is large because debug builds are not shrunk; the release build is ~27 MB.
