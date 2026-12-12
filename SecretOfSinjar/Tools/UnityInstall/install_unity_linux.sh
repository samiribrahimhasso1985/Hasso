#!/usr/bin/env bash
# Installs Unity 6000.0.32f1 (Linux editor) + Android Build Support (SDK/NDK/OpenJDK) headlessly,
# the same files and layout Unity Hub would install. Idempotent: skips finished steps.
#   UNITY_ROOT=/opt/unity/6000.0.32f1 DL=/opt/unity-dl Tools/UnityInstall/install_unity_linux.sh
# Needs hosts: download.unity3d.com, dl.google.com. Needs: curl unzip xz-utils p7zip-full cpio.
set -euo pipefail
VER=6000.0.32f1; REV=b2e806cf271c
U="${UNITY_ROOT:-/opt/unity/$VER}"; DL="${DL:-/opt/unity-dl}"
BASE="https://download.unity3d.com/download_unity/$REV"
G=https://dl.google.com/android/repository
mkdir -p "$U" "$DL"
get() { [ -f "$DL/$2.ok" ] || { curl -fsSL -C - --retry 5 -o "$DL/$2" "$1"; touch "$DL/$2.ok"; }; }

echo "[1/4] Editor"; get "$BASE/LinuxEditorInstaller/Unity-$VER.tar.xz" editor.tar.xz
[ -x "$U/Editor/Unity" ] || tar -xJf "$DL/editor.tar.xz" -C "$U"

AP="$U/Editor/Data/PlaybackEngines/AndroidPlayer"
echo "[2/4] Android Build Support"; get "$BASE/MacEditorTargetInstaller/UnitySetup-Android-Support-for-Editor-$VER.pkg" android.pkg
if [ ! -f "$AP/.installed" ]; then
  T=$(mktemp -d); (cd "$T" && 7z x -y "$DL/android.pkg" >/dev/null && P=$(find . -name Payload~ -o -name Payload | head -1) && \
    { [ -f "$P" ] && { 7z x -y "$P" -so 2>/dev/null | cpio -idm --quiet 2>/dev/null || (zcat "$P" | cpio -idm --quiet); }; })
  SRC=$(find "$T" -type d -name AndroidPlayer | head -1); [ -n "$SRC" ] || SRC=$(dirname "$(find "$T" -name 'modules.asset' | head -1)")
  mkdir -p "$AP" && cp -a "$SRC"/. "$AP"/ && rm -rf "$T" && touch "$AP/.installed"
fi

echo "[3/4] OpenJDK 17"
get "https://download.unity3d.com/download_unity/open-jdk/open-jdk-linux-x64/jdk17.0.9-9_8d1cbcce56285f3146cf7761353a643fe573b39e45bd94f35590dca39277f667.zip" jdk.zip
[ -x "$AP/OpenJDK/bin/java" ] || { mkdir -p "$AP/OpenJDK" && unzip -q -o "$DL/jdk.zip" -d "$AP/OpenJDK"; }

echo "[4/4] Android SDK / NDK"
S="$AP/SDK"; mkdir -p "$S"
unz() { # url name dest [from to]
  get "$1" "$2"; [ -f "$DL/$2.inst" ] && return; mkdir -p "$3"; unzip -q -o "$DL/$2" -d "$3"
  if [ $# -ge 5 ] && [ -d "$4" ]; then rm -rf "$5"; mv "$4" "$5"; fi; touch "$DL/$2.inst"; }
unz $G/sdk-tools-linux-4333796.zip sdktools.zip "$S"
unz $G/platform-tools_r34.0.5-linux.zip platformtools.zip "$S"
unz $G/build-tools_r34-linux.zip buildtools.zip "$S/build-tools" "$S/build-tools/android-14" "$S/build-tools/34.0.0"
unz $G/platform-33_r02.zip p33.zip "$S/platforms" "$S/platforms/android-13" "$S/platforms/android-33"
unz $G/platform-34-ext7_r02.zip p34.zip "$S/platforms"
unz $G/platform-35_r01.zip p35.zip "$S/platforms"
unz $G/commandlinetools-linux-8092744_latest.zip cmdline.zip "$S/cmdline-tools" "$S/cmdline-tools/cmdline-tools" "$S/cmdline-tools/6.0"
unz $G/cmake-3.22.1-linux.zip cmake.zip "$S/cmake/cmake" "$S/cmake/cmake" "$S/cmake/3.22.1"
unz $G/android-ndk-r23b-linux.zip ndk.zip "$AP/NDK" "$AP/NDK/android-ndk-r23b" "$AP/NDK.tmp"
[ -d "$AP/NDK.tmp" ] && { rm -rf "$AP/NDK"; mv "$AP/NDK.tmp" "$AP/NDK"; }
echo "Unity installed: $U/Editor/Unity"
