# GPS without internet — test report

## What works offline (Live Navigation)

| Function | Offline | Notes |
|---|---|---|
| Current position + accuracy | ✓ | browser/WebView Geolocation API: satellite + device sensors, no network needed |
| Distance travelled, speed, altitude (GPS) | ✓ | |
| Distance remaining, progress % along the planned route | ✓ | |
| Off-route detection | ✓ | |
| Reroute offline | ✓ | uses the package graph (`localRouter`); before this work, rerouting was online-only |
| Record, pause, resume, stop & save | ✓ | stored in IndexedDB; crash recovery through the `activeTrack` store |
| GPX export | ✓ | file generated on the device |
| Map under the position | ✓ | from the downloaded package |

## Privacy and battery (shown in the app)

* Tracks stay on the device. They are **never uploaded automatically**, and no account is needed.
* The permission text explains that GPS needs no internet and that continuous GPS with the screen on uses noticeably more battery. It points to Battery saver in Settings.
* Web app limit: tracking runs while the page is open and the screen is on (Screen Wake Lock is requested). **Background tracking with the screen off is not available** in the web, PWA or current Android WebView build.

## Tests performed

**Chromium, persistent profile, network disabled** (`tests/e2e/offline-acceptance.mjs`):

| Step | Result |
|---|---|
| 9. GPS position without internet | PASS: position and accuracy shown (± 6 m) |
| 10. Track 7 positions, leave the route → off-route warning → **reroute on offline graph** → stop & save | PASS: 1 recorded journey saved locally |
| 14. After an offline restart, journeys are still present | PASS: 2 journeys (planned + recorded) |

**Important:** the positions in these tests were **emulated by the test harness** (Playwright `setGeolocation`), not real satellite fixes.

**Not yet done:** a walk with a real phone and real GPS (accuracy, cold-start fix time, battery drain, screen-off behaviour). Offline GPS is therefore **not** marked complete for a real target device.
