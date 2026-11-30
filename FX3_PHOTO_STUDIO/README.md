# FX3 PHOTO STUDIO

Android tablet application for studio photography with a Sony FX3: USB image transfer, experimental USB remote
control, HDMI capture‑card live view, non‑destructive editing with a GPU pipeline, 22 filters, on‑device portrait AI,
customer management, printing (incl. ID/passport layouts), QR sharing and lighting plans.
Kotlin · Jetpack Compose · Clean Architecture + MVVM · Room · DataStore · OpenGL ES 3 · ML Kit (offline).
Languages: English, Deutsch, العربية (RTL).

**1.1.0 adds:** AI Connection Center (Claude · ChatGPT · Gemini through a self‑hosted HTTPS backend – keys never in the APK),
AI Studio Director with an 8‑option provider selector and multi‑provider comparison, AI usage/budget dashboard, and the
AI Smart Background Director (segmentation, edge refinement, lighting match, shadows, approve‑to‑save as a new photo).
Provider setup: [docs/AI_PROVIDER_SETUP.md](docs/AI_PROVIDER_SETUP.md).

> **Hardware status:** camera integration was tested only against a simulated PTP device. It has **not** been
> verified with a real Sony FX3 yet — run [docs/HARDWARE_TEST_PLAN.md](docs/HARDWARE_TEST_PLAN.md).
> See [docs/IMPLEMENTATION_REPORT.md](docs/IMPLEMENTATION_REPORT.md) for what is implemented, tested and unverified.

## Build

Requirements: JDK 17+ (21 used), Android SDK Platform 35 + Build‑Tools 35, internet for Gradle dependencies.

```bash
echo "sdk.dir=/path/to/Android/sdk" > local.properties
./gradlew test                 # JVM + Robolectric tests (all modules)
./gradlew :app:assembleDebug   # -> app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:assembleRelease # -> app/build/outputs/apk/release/app-release(-unsigned).apk
```

### Signed release APK
Create `keystore.properties` in the project root (it is git‑ignored):
```properties
storeFile=release.jks
storePassword=…
keyAlias=fx3studio
keyPassword=…
```
`keytool -genkeypair -v -keystore release.jks -keyalg RSA -keysize 4096 -validity 10000 -alias fx3studio`
then `./gradlew :app:assembleRelease` produces `app/build/outputs/apk/release/app-release.apk`.
Without that file the release APK is unsigned and cannot be installed. Keep the keystore and passwords outside the
repository (they are git‑ignored) and back them up: updates must be signed with the same key.

## Install on the tablet
1. Enable *Developer options → USB debugging* (or allow "Install unknown apps" for your file manager).
2. `adb install -r app/build/outputs/apk/debug/app-debug.apk` — or copy the APK to the tablet and open it.
3. First start: grant Camera permission when Live Studio asks (needed for capture cards only).
The APK contains ARM code only (`arm64-v8a`, `armeabi-v7a`); add `x86_64` to `abiFilters` for an emulator.

## Connect the Sony FX3
| Goal | Camera setting (MENU → Network/USB) | Cable | Notes |
|---|---|---|---|
| Transfer photos | USB Connection Mode = **MTP** | USB‑C ↔ USB‑C data cable to the tablet | Reliable path. Auto‑import of new shots if the camera reports ObjectAdded. |
| Remote shutter & settings | **PC Remote** | same | **Experimental** (Sony PTP extension as implemented by libgphoto2; Sony's Camera Remote SDK has no Android build). Files are delivered to the tablet after each shot. |
| Live picture | HDMI out (turn HDMI info display **off**) | HDMI → **UVC capture card** → tablet USB‑C | Works on tablets whose Android exposes external (USB) cameras. Stills are frame grabs at the feed resolution. |
| — | Mass Storage | — | Not supported; the app explains how to switch. |

Plugging the camera in launches/offers the app (USB device filter). Tick "always open" to remember the choice.
Use **Camera → Reconnect** at any time; unplugging and re‑plugging reconnects automatically.

## Project layout
```
domain/        pure Kotlin: models, repositories, imaging pipeline, analysis, filters, print, RAW, sharing
camera-ptp/    pure Kotlin PTP stack + Sony extension (+ test fixture simulator)
core-usb/      Android USB host gateway and bulk transport
camera-sony/   SonyFx3UsbAdapter, PtpImageTransferAdapter, CameraRemoteControlAdapter
camera-uvc/    UvcCaptureAdapter (HDMI capture cards via Camera2/CameraX)
core-imaging/  GPU (ES 3.0) / CPU renderer, geometry, export
ai/            ML Kit portrait AI (offline) + optional consent-gated cloud client
data/          Room, DataStore, file store, backup/restore
app/           Compose UI, navigation, DI, QR share server, print adapter
ai-core/       pure Kotlin multi-AI contract: providers, schema, validation, routing, orchestration, merging, cost
backend/       self-hosted AI backend (Claude/OpenAI/Gemini), Dockerfile + deploy/ (compose, Caddy TLS, secrets)
feature-background/  Smart Background Director (ui/, domain/, data/, processing/)
docs/          ARCHITECTURE.md, HARDWARE_TEST_PLAN.md, IMPLEMENTATION_REPORT.md, AI_PROVIDER_SETUP.md
```

## Screenshots
Rendered by the automated Robolectric screenshot test (`ScreenshotTest`) on a 1280×800 tablet profile:
[Dashboard](docs/screenshots/en_00_home.png) · [Camera](docs/screenshots/en_01_camera.png) · [Live Studio](docs/screenshots/en_02_live.png) ·
[Filters](docs/screenshots/en_05_filters.png) · [Print](docs/screenshots/en_08_print.png) · [Settings](docs/screenshots/en_09_settings.png) ·
[Lighting](docs/screenshots/en_10_lighting.png) · [Arabic RTL](docs/screenshots/ar_00_home.png) · [German portrait](docs/screenshots/de_08_print.png)
