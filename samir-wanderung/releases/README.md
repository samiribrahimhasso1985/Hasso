# SSBN 0.1.0 — App packages (rebuilt 2026-11-29 with the Alpine Demo and Europe hiking layer)

| Platform | File | Size | SHA-256 |
|---|---|---|---|
| Android 6.0+ (APK, debug-signed) | `SSBN-0.1.0-android-debug.apk` (in this folder) | 10.3 MB | `353d0e4bd27c17cf710a311e19ad205509250d4a85461af529bfc21e725c7304` |
| Windows 10/11 x64 (portable app, zip) | `SSBN-0.1.0-win.zip` (build: `npm run dist:desktop:win`) | 127 MB | `fa47dc3516c1995d6ad63aabe249cafb348886815386c249bc0cc53751ec6334` |
| Linux x64 (AppImage) | `SSBN-0.1.0.AppImage` (build: `npm run dist:desktop:linux`) | 124 MB | `7a28c0b56edcedd4223857f108eca703321fa5c7e453d399fbfd6a9a6aa572af` |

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

## What was verified
- APK: built with Gradle (compile/target SDK 35, `com.ssbn.app`), manifest permissions and signature checked with
  `aapt2`/`apksigner`. The app's standalone mode was tested in Chromium with a simulated Capacitor runtime (real route
  computed on-device, 0 server requests). **Not yet installed on a physical Android phone or emulator.**
- Desktop: the packaged Linux build was launched (Xvfb): built-in server started on 127.0.0.1, 3D map rendered,
  live geocoding worked. Windows `SSBN.exe` is a valid PE32+ x64 GUI executable built from the same app files;
  **it has not been run on Windows.**

## Not included
- **Windows installer (.exe setup):** the NSIS step needs Wine, which crashes in the build environment.
  On a Windows PC: `npm ci && npm run dist:desktop:win` produces `SSBN-Setup-0.1.0.exe`.
- **Play Store release APK/AAB:** needs your own signing key:
  `keytool -genkey -v -keystore ssbn.jks -alias ssbn -keyalg RSA -keysize 2048 -validity 10000`, then
  `cd android && ./gradlew bundleRelease` with the signing config (keep the keystore safe; it cannot be recovered).
- Code-signing certificates for Windows.
