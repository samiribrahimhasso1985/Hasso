# Offline acceptance test — report

> **Status: passed in desktop Chromium (web/PWA, 15/15) and in the desktop app (Electron, 9/9). NOT yet run on a real target device (Android phone).**
> Following the project rule, offline functionality is **not marked complete** until these steps pass on a real phone.

Script: `tests/e2e/offline-acceptance.mjs`.
* Chromium (Playwright, headless, SwiftShader WebGL) with a **persistent profile**, the same “device” across restarts.
* Network disabled with `context.setOffline(true)`, which sets `navigator.onLine = false` and fails every network request.
* Every request to a host other than the local app origin is recorded.
* Raw results: `docs/samples/offline-acceptance-run1.json`, `offline-acceptance-run2.json`. Screenshots: `docs/screenshots/offline/`.

## Results — run 2: **15 / 15 passed**, 711 s

**Run 3 on the final build** (after the router, desktop and no-internet changes): **15 / 15 passed again**, 543 s, 0 external requests. The numbers are identical except the video size (6.8 MB). Raw result: `docs/samples/offline-acceptance-run3.json`.

| # | Step | Result | Evidence |
|---|---|---|---|
| 1 | Download maps while online | PASS | Rectangle drawn in the UI, Standard level, 18.6 km² → server build → OPFS download → SHA-256 verified. Real size **6.61 MB**: 35 vector + 14 DEM tiles, 16 routes, 363 graph edges, 34 search entries. |
| 2 | Close the application | PASS | Browser context closed |
| 3 | Disable network access | PASS | `navigator.onLine = false` |
| 4 | Reopen the application | PASS | App shell from the service-worker precache (80 files, 6.8 MB) |
| 5 | Open the downloaded map | PASS | Local PMTiles from OPFS; 138 distinct colours rendered; “● Offline Mode · Schafberg acceptance test” |
| 6 | Search a downloaded place | PASS | “Schafberg ▲ 1783 m · peak (offline package)” from the local search index |
| 7 | Select a trail, view trail information | PASS | 16 OSM routes in the package. Voralpenweg 04: full length 334.4 km, 10.6 km inside the package (clipped), network, ref, SAC; profile from the package DEM |
| 8 | Calculate a route offline | PASS | Mittersee → Schafberg: **1.34 km, ↑384 m, ↓68 m, max 1,778 m, SAC ≤ 4**; routing “Offline graph” |
| 9 | Use GPS | PASS | Position and accuracy shown (**emulated geolocation**) |
| 10 | Record and save a journey | PASS | Off-route detected → **rerouted on the offline graph** → “Stop & save” → recorded journey in IndexedDB |
| 11 | View the area in 3D terrain | PASS | World Explorer offline → local MapLibre 3D terrain (package DEM), 165 colours |
| 12 | Play / generate a video | PASS | Video rendered offline from the package: **H.264 High + Opus, 315 frames, 6.7 MB**; saved to the device library (OPFS) and played back |
| 13 | Restart the application (still offline) | PASS | Context closed and reopened offline |
| 14 | Confirm all offline data persists | PASS | `{packages: 1, journeys: 2, videos: 1}`; package re-verified (SHA-256) offline; map opens again |
| — | No request left the device while offline | PASS | **0 external requests** |

### Run 1 (earlier build): 12 / 15

The three failures were real findings, all fixed before run 2:
* Steps 5 and 11: the test's own pixel check read an undrawn WebGL buffer, while the map was rendering correctly (screenshots). The check now analyses real screenshots.
* Network check: **12 requests to fonts.googleapis.com / fonts.gstatic.com.** The web fonts were loaded from Google even offline. Fixed by bundling the fonts (`@fontsource`). Run 2 recorded 0 external requests.

## Desktop app (Electron)

Script: `tests/e2e/electron-offline.mjs` (Electron 37, Xvfb, SwiftShader). Raw result: `docs/samples/electron-offline.json`. **9 / 9 passed.**

| Step | Result |
|---|---|
| App opens on the **stable origin `ssbn://app`** | PASS |
| API reachable through the `ssbn://` protocol | PASS: `/api/trails-db/countries` → 200 |
| OPFS available (secure context) | PASS |
| Configure an SSBN server address (Settings → Server), reached via CORS | PASS |
| Download a map package in the desktop app | PASS: 8.3 km², 6.4 MB, ready + verified |
| **After an app restart the package is still there** (same origin) | PASS: ready + SHA-256 verified after relaunch |
| No internet (external requests to an unreachable proxy; `navigator.onLine` stays `true`) → app detects the failing map, offers Offline Mode → map from package | PASS: 142 colours, “● Offline Mode · Desktop test package” |
| Reload the window without internet | PASS: app shell served by the embedded local server |
| No external request while Offline Mode is active | PASS: 0 (72 failed online attempts *before* detection, as expected) |

Defects found by this test and fixed:
1. **Unstable origin.** The window used `http://127.0.0.1:<random port>`, so IndexedDB/OPFS data would vanish on every start. Now `ssbn://app`.
2. The `ssbn://` protocol handler forwarded browser headers (Origin, Sec-Fetch-*), so `net.fetch` rejected module and CSS loads and the app never left the splash screen. Now only required headers are forwarded, and the scheme is CORS-enabled.
3. **Package builder never started inside Electron** (`process.execPath` is Electron), and the job stayed “queued” forever. Now `ELECTRON_RUN_AS_NODE=1`, and a crashed builder marks the job failed.
4. The SSBN server sent no CORS headers, so the desktop app could not use a remote server. A strict allowlist was added (`ssbn://app`, Capacitor origins, `CORS_ORIGINS`).
5. With Wi-Fi but no internet (`navigator.onLine === true`) the map stayed empty. The map now detects repeated load errors and offers Offline Mode when a package exists.

The desktop app cannot build packages by itself on a normal PC (no osmium/PostGIS/extracts). It now says so (`/api/offline/capabilities`) and uses a configured SSBN server. The installer itself (NSIS) could not be built in this environment (Wine fails), so the test ran the unpacked app.

## Android (Capacitor APK)

**Not tested on a device.** No phone or emulator is available in this build environment.

What is known:
* The APK bundles the web app, so the app shell is available offline without a service worker.
* OPFS and IndexedDB are available in current Android System WebView versions.
* Building packages requires an SSBN server address in Settings → Server.
* Not verified: resumable streaming downloads through the CapacitorHttp fetch patch, real GPS, battery use, and performance with large packages.

## What this test does *not* prove

* Real satellite GPS behaviour (positions were emulated).
* Phone performance and storage limits (the test ran on a server CPU with software WebGL).
* Long hikes, background tracking with the screen off, and low-battery behaviour.
* Interrupting a download mid-file through a network failure; only the pause/resume code path exists.
