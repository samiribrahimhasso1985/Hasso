# Creates the Android project files and allows the app to reach the studio PC
# over plain HTTP on the local network. Run once from the tablet_app folder:
#   powershell -ExecutionPolicy Bypass -File setup_android.ps1
$ErrorActionPreference = "Stop"
flutter create --platforms=android --org de.nbss --project-name nbss_tablet .
flutter pub get

$manifest = "android\app\src\main\AndroidManifest.xml"
$xml = Get-Content $manifest -Raw
if ($xml -notmatch "android.permission.INTERNET") {
  $xml = $xml -replace "<application", "<uses-permission android:name=`"android.permission.INTERNET`"/>`r`n    <application"
}
if ($xml -notmatch "usesCleartextTraffic") {
  $xml = $xml -replace "<application", "<application android:usesCleartextTraffic=`"true`""
}
[System.IO.File]::WriteAllText((Resolve-Path $manifest), $xml)
Write-Host "Android project ready. Connect the tablet with USB debugging and run: flutter run"
Write-Host "Or build an installable file with: flutter build apk --release"
