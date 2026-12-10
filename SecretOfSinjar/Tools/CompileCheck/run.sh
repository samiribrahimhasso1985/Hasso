#!/usr/bin/env bash
# Compile-check Sinjar.Core / Sinjar.Runtime / Sinjar.Editor WITHOUT Unity installed.
# References: UnityEngine 2021.3 modules + UnityEditor 2021.1 (NuGet), Input System 1.11.2 and
# TextMeshPro 3.0.9 and uGUI built from source (github.com/needle-mirror), URP replaced by UrpStub.cs.
# LIMITS: Unity 6-only APIs (e.g. NamedBuildTarget) are reported as KNOWN; obsolete warnings of
# Unity 6 cannot be seen. A clean result here is NOT a substitute for opening the project in Unity 6.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"; P="$(cd "$HERE/../../Assets/_Project/Scripts" && pwd)"
W="${WORK:-${TMPDIR:-/tmp}/sinjar-compilecheck}"; mkdir -p "$W"; cd "$W"
fetch_nupkg() { [ -d "$2" ] || { curl -fsSL -o "$2.nupkg" "https://api.nuget.org/v3-flatcontainer/$1/$3/$1.$3.nupkg"; unzip -q -o "$2.nupkg" -d "$2"; }; }
fetch_nupkg unityengine.modules m 2021.3.33
fetch_nupkg unity3d.sdk s 2021.1.14.1
[ -d ugui ] || { git clone -q --depth 1 https://github.com/needle-mirror/com.unity.ugui ugui
  python3 - ugui/Runtime/UI/Core/Utility/VertexHelper.cs <<'PY'
import sys,re; p=sys.argv[1]; s=open(p).read()
s=re.sub(r'm_Uv([0-3])S, (?=m_Uv|m_Normals)', r'V4(m_Uv\1S), ', s)
s=s.replace('        private List<Vector2> m_Uv0S;','        static List<Vector4> V4(List<Vector2> l){var r=new List<Vector4>(l.Count);foreach(var v in l)r.Add(v);return r;}\n        private List<Vector2> m_Uv0S;')
open(p,'w').write(s)
PY
}
[ -d inputsystem ] || git clone -q --depth 1 --branch 1.11.2 -c advice.detachedHead=false https://github.com/needle-mirror/com.unity.inputsystem inputsystem
[ -d tmp ] || git clone -q --depth 1 --branch 3.0.9 -c advice.detachedHead=false https://github.com/needle-mirror/com.unity.textmeshpro tmp
ENG=$(ls "$W"/m/lib/net35/*.dll | tr '\n' ',')
OLD="UNITY_2020_3_OR_NEWER;UNITY_2020_2_OR_NEWER;UNITY_2020_1_OR_NEWER;UNITY_2019_4_OR_NEWER;UNITY_2019_3_OR_NEWER;UNITY_2019_2_OR_NEWER;UNITY_2019_1_OR_NEWER;UNITY_2018_4_OR_NEWER;UNITY_2018_3_OR_NEWER;UNITY_ANDROID;ENABLE_INPUT_SYSTEM;UNITY_INPUT_SYSTEM_ENABLE_UI;UNITY_INPUT_SYSTEM_ENABLE_PHYSICS;UNITY_INPUT_SYSTEM_ENABLE_PHYSICS2D;UNITY_INPUT_SYSTEM_ENABLE_VR;UNITY_INPUT_SYSTEM_ENABLE_XR;CSHARP_7_3_OR_NEWER;NET_4_6"
NEW="UNITY_6000_0_OR_NEWER;UNITY_2023_1_OR_NEWER;UNITY_2022_3_OR_NEWER;UNITY_2021_3_OR_NEWER;UNITY_2021_2_OR_NEWER;UNITY_2021_1_OR_NEWER;$OLD"
mk() { python3 "$HERE/mkproj.py" "$W/build/$1" "$2" "$3" "$4" "${@:5}"; }
build() { (cd "$W/build/$1" && dotnet build -nologo -v q 2>&1 | grep -E ": error " | sed 's/ \[.*//' | sort -u) || true; }
B="$W/build"
mk ugui UnityEngine.UI "$OLD" "$ENG" "$W/ugui/Runtime/**/*.cs";                               build ugui
mk is Unity.InputSystem "$OLD" "$ENG$B/ugui/bin/UnityEngine.UI.dll" "$W/inputsystem/InputSystem/**/*.cs" "!$W/inputsystem/InputSystem/Editor/**" "!$W/inputsystem/InputSystem/Plugins/InputForUI/**"
sed -i 's|<PackageReference Include="Microsoft.NETFramework|<PackageReference Include="System.Memory" Version="4.5.5" /><PackageReference Include="Microsoft.NETFramework|' "$B/is/Unity.InputSystem.csproj"; build is
mk tmp Unity.TextMeshPro "$OLD" "$ENG$B/ugui/bin/UnityEngine.UI.dll" "$W/tmp/Scripts/Runtime/**/*.cs"; build tmp
mk urp Unity.RenderPipelines.Universal.Runtime "" "$ENG" "$HERE/UrpStub.cs";                    build urp
echo "== Sinjar.Core";    mk core Sinjar.Core "$NEW" "" "$P/Core/**/*.cs"; build core
echo "== Sinjar.Runtime"; mk rt Sinjar.Runtime "$NEW" "$ENG$B/ugui/bin/UnityEngine.UI.dll,$B/is/bin/Unity.InputSystem.dll,$B/tmp/bin/Unity.TextMeshPro.dll,$B/urp/bin/Unity.RenderPipelines.Universal.Runtime.dll,$B/core/bin/Sinjar.Core.dll" "$P/Runtime/**/*.cs"; build rt
echo "== Sinjar.Editor (NamedBuildTarget errors are KNOWN: Unity 6 API absent from the 2021.1 reference)"
mk ed Sinjar.Editor "UNITY_EDITOR;$NEW" "$ENG$W/s/lib/UnityEditor.dll,$B/urp/bin/Unity.RenderPipelines.Universal.Runtime.dll,$B/core/bin/Sinjar.Core.dll,$B/rt/bin/Sinjar.Runtime.dll" "$P/Editor/**/*.cs"; build ed
