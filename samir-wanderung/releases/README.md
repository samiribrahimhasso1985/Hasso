# SSBN 0.1.0 — App packages (rebuilt 2026-11-29 with the Offline Map System and the Wanderwege engine)

| Platform | File | Size | SHA-256 |
|---|---|---|---|
| Android 6.0+ (APK, debug-signed) | `SSBN-0.1.0-android-debug.apk` (in this folder) | 12.0 MB | `4f2798ca0de947c2b7526a03901b41b1a18f0b5dee1ae3062f12198d4493b064` |
| Windows 10/11 x64 (portable app, zip) | `SSBN-0.1.0-win.zip` (build: `npx electron-builder --win zip --publish never` after `npm run build`) | 135 MB | `a3db63e6b35b6c6a5aaa273c8107b7ed329e0099114d9414d521ae26c067f36a` |
| Linux x64 (AppImage) | `SSBN-0.1.0.AppImage` (build: `npm run dist:desktop:linux -- --publish never`) | 132 MB | `cb253363858f6307a7683b2ff2c1048d853c9060489018742308d0febbb289a4` |

The desktop files exceed GitHub's 100 MB file limit and are not stored in git; rebuild them with the commands above.

## Install
- **Android:** copy the APK to the phone → open it → allow "Install unknown apps" for your file manager/browser → Install.
  On first use of GPS, allow location ("While using the app"). Without a server URL (Settings → Server) the app runs in
  **standalone mode**: maps, 3D terrain, routing, search, weather, atlas, cinematic simulation, GPS recording, GPX,
  offline maps and video export work on the device; Community and the AI assistant need a server.
- **Windows:** unzip `SSBN-0.1.0-win.zip` anywhere → run `SSBN.exe`. Windows SmartScreen will warn because the app is
  not code-signed (More info → Run anyway). Everything, including Community (local), runs inside the app; data is in
  `%APPDATA%\SSBN\data`.
- **Linux:** `chmod +x SSBN-0.1.0.AppImage && ./SSBN-0.1.0.AppImage`.

## Offline maps in the apps
- **Desktop:** offline map packages are built by an SSBN server (it needs PostGIS, osmium and the OSM extracts). Enter the
  server address in Settings → Server, then use Offline Maps → DOWNLOAD MAP. Packages are stored in the app profile
  (origin `ssbn://app`) and survive restarts. Without internet the app offers Offline Mode automatically.
- **Android:** the same, via Settings → Server. In standalone mode (no server) the Offline Map Manager explains that a
  server is needed. Downloaded packages, offline routing and GPS recording run on the phone — **not yet tested on a
  physical phone**.

## What was verified
- APK: built with Gradle (compile/target SDK 35, `com.ssbn.app`), manifest permissions and signature checked with
  `aapt2`/`apksigner`. The app's standalone mode was tested in Chromium with a simulated Capacitor runtime (real route
  computed on-device, 0 server requests). **Not yet installed on a physical Android phone or emulator.**
- Desktop: the packaged Linux build (`linux-unpacked/ssbn`) was launched under Xvfb: origin `ssbn://app`, API 200,
  OPFS available, About shows the SSBN branding. The same app code run with `electron .` passed the desktop offline test
  9/9 (`tests/e2e/electron-offline.mjs`, see docs/OFFLINE_ACCEPTANCE_TEST_REPORT.md); the full offline test was not repeated
  on the packaged binary. Windows `SSBN.exe` is a valid PE32+ x64 GUI executable built from the same app files;
  **it has not been run on Windows.**

## Not included
- **Windows installer (.exe setup):** the NSIS step needs Wine, which crashes in the build environment.
  On a Windows PC: `npm ci && npm run dist:desktop:win` produces `SSBN-Setup-0.1.0.exe`.
- **Play Store release APK/AAB:** needs your own signing key:
  `keytool -genkey -v -keystore ssbn.jks -alias ssbn -keyalg RSA -keysize 2048 -validity 10000`, then
  `cd android && ./gradlew bundleRelease` with the signing config (keep the keystore safe; it cannot be recovered).
- Code-signing certificates for Windows.
