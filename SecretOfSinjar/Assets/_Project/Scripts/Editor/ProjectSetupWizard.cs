using System.IO;
using System.Linq;
using Sinjar.Core.Characters;
using Sinjar.Core.Scenes;
using Sinjar.Runtime.Debugging;
using Sinjar.Runtime.Scenes;
using UnityEditor;
using UnityEditor.Build;
using UnityEditor.SceneManagement;
using UnityEngine;
using UnityEngine.Rendering;
using UnityEngine.Rendering.Universal;

namespace Sinjar.EditorTools
{
    /// <summary>
    /// One-click project configuration: Sinjar ▸ Setup ▸ Run Full Setup.
    /// Every step is idempotent (safe to run again) and logs what it changed.
    /// Doing this in code (instead of committing hand-edited ProjectSettings YAML) keeps the
    /// configuration reviewable and reproducible across Unity 6 patch versions.
    /// </summary>
    public static class ProjectSetupWizard
    {
        public const string CompanyName = "Hasso";
        public const string ProductName = "The Secret of Sinjar";
        public const string ApplicationId = "com.hasso.secretofsinjar";
        public const string Version = "0.1.0";

        private const string UrpFolder = "Assets/_Project/Settings/URP";
        private const string ScenesFolder = "Assets/_Project/Scenes";

        private static readonly string[] TierNames = { "Low", "Medium", "High" };

        [MenuItem("Sinjar/Setup/Run Full Setup", priority = 0)]
        public static void RunAll()
        {
            ApplyAndroidPlayerSettings();
            CreateUrpQualityTiers();
            CreateCoreScenes();
            AssetDatabase.SaveAssets();
            Debug.Log("[Setup] Done. If 'Active Input Handling' changed, Unity will ask to restart — accept it.");
        }

        // ------------------------------------------------------------------ Player / Android

        [MenuItem("Sinjar/Setup/1. Android Player Settings", priority = 20)]
        public static void ApplyAndroidPlayerSettings()
        {
            var android = NamedBuildTarget.Android;

            PlayerSettings.companyName = CompanyName;
            PlayerSettings.productName = ProductName;
            PlayerSettings.bundleVersion = Version;
            PlayerSettings.SetApplicationIdentifier(android, ApplicationId);

            PlayerSettings.SetScriptingBackend(android, ScriptingImplementation.IL2CPP);
            PlayerSettings.SetManagedStrippingLevel(android, ManagedStrippingLevel.Low);
            PlayerSettings.Android.targetArchitectures = AndroidArchitecture.ARM64; // required by Google Play
            PlayerSettings.Android.minSdkVersion = AndroidSdkVersions.AndroidApiLevel26; // Android 8.0
            PlayerSettings.Android.targetSdkVersion = AndroidSdkVersions.AndroidApiLevelAuto;
            if (PlayerSettings.Android.bundleVersionCode < 1) PlayerSettings.Android.bundleVersionCode = 1;
            PlayerSettings.Android.optimizedFramePacing = true;

            PlayerSettings.colorSpace = ColorSpace.Linear;
            PlayerSettings.SetUseDefaultGraphicsAPIs(BuildTarget.Android, false);
            PlayerSettings.SetGraphicsAPIs(BuildTarget.Android, new[] { GraphicsDeviceType.Vulkan, GraphicsDeviceType.OpenGLES3 });

            // Landscape only (a third-person game with joystick + buttons).
            PlayerSettings.defaultInterfaceOrientation = UIOrientation.AutoRotation;
            PlayerSettings.allowedAutorotateToPortrait = false;
            PlayerSettings.allowedAutorotateToPortraitUpsideDown = false;
            PlayerSettings.allowedAutorotateToLandscapeLeft = true;
            PlayerSettings.allowedAutorotateToLandscapeRight = true;

            SetActiveInputHandlingToNewSystem();

            Debug.Log($"[Setup] Android player settings applied: {ApplicationId}, IL2CPP, ARM64, API 26+, Vulkan/GLES3, Linear, landscape.");
        }

        private static void SetActiveInputHandlingToNewSystem()
        {
            var playerSettings = AssetDatabase.LoadAllAssetsAtPath("ProjectSettings/ProjectSettings.asset").FirstOrDefault();
            if (playerSettings == null) return;
            var so = new SerializedObject(playerSettings);
            var prop = so.FindProperty("activeInputHandler");
            if (prop == null) { Debug.LogWarning("[Setup] Could not find activeInputHandler; set it to 'Input System Package (New)' manually."); return; }
            if (prop.intValue != 1)
            {
                prop.intValue = 1; // 0 = old Input Manager, 1 = Input System package, 2 = both
                so.ApplyModifiedProperties();
                Debug.Log("[Setup] Active Input Handling -> Input System Package (restart required).");
            }
        }

        // ------------------------------------------------------------------ URP quality tiers

        [MenuItem("Sinjar/Setup/2. URP Quality Tiers (Low-Medium-High)", priority = 21)]
        public static void CreateUrpQualityTiers()
        {
            Directory.CreateDirectory(UrpFolder);
            var tiers = new UniversalRenderPipelineAsset[3];
            for (int i = 0; i < 3; i++)
            {
                tiers[i] = GetOrCreateUrpAsset($"{UrpFolder}/URP_{TierNames[i]}.asset");
                ConfigureTier(tiers[i], i);
            }

            GraphicsSettings.defaultRenderPipeline = tiers[1];
            AssignQualityLevels(tiers);
            AssetDatabase.SaveAssets();
            Debug.Log("[Setup] URP tiers created and assigned to quality levels 0=Low, 1=Medium, 2=High. Android default = Medium.");
        }

        private static UniversalRenderPipelineAsset GetOrCreateUrpAsset(string path)
        {
            var existing = AssetDatabase.LoadAssetAtPath<UniversalRenderPipelineAsset>(path);
            if (existing != null) return existing;

            // Prefer duplicating the URP template's mobile asset (complete, valid renderer setup).
            var template = AssetDatabase.FindAssets("t:UniversalRenderPipelineAsset")
                .Select(AssetDatabase.GUIDToAssetPath)
                .Where(p => !p.StartsWith(UrpFolder))
                .OrderByDescending(p => p.Contains("Mobile"))
                .FirstOrDefault();

            if (template != null && AssetDatabase.CopyAsset(template, path))
                return AssetDatabase.LoadAssetAtPath<UniversalRenderPipelineAsset>(path);

            // Fallback: build from scratch.
            var rendererPath = Path.ChangeExtension(path, null) + "_Renderer.asset";
            var renderer = AssetDatabase.LoadAssetAtPath<UniversalRendererData>(rendererPath);
            if (renderer == null)
            {
                renderer = ScriptableObject.CreateInstance<UniversalRendererData>();
                AssetDatabase.CreateAsset(renderer, rendererPath);
            }
            var asset = UniversalRenderPipelineAsset.Create(renderer);
            AssetDatabase.CreateAsset(asset, path);
            return asset;
        }

        /// <summary>Initial mobile budgets. Final values come from device profiling in Stage 8.</summary>
        private static void ConfigureTier(UniversalRenderPipelineAsset asset, int tier)
        {
            var so = new SerializedObject(asset);
            //                         Low     Medium  High
            Set(so, "m_RenderScale", new[] { 0.75f, 0.9f, 1.0f }[tier]);
            Set(so, "m_MSAA", new[] { 1, 2, 4 }[tier]);
            Set(so, "m_SupportsHDR", tier == 2);
            Set(so, "m_ShadowDistance", new[] { 20f, 35f, 60f }[tier]);
            Set(so, "m_ShadowCascadeCount", new[] { 1, 1, 2 }[tier]);
            Set(so, "m_MainLightShadowmapResolution", new[] { 512, 1024, 2048 }[tier]);
            Set(so, "m_MainLightShadowsSupported", true);
            Set(so, "m_SoftShadowsSupported", tier >= 1);
            Set(so, "m_AdditionalLightsRenderingMode", tier == 0 ? 0 : 1); // 0 = disabled, 1 = per pixel
            Set(so, "m_AdditionalLightsPerObjectLimit", new[] { 0, 2, 4 }[tier]);
            Set(so, "m_AdditionalLightShadowsSupported", false);
            Set(so, "m_SupportsCameraDepthTexture", tier >= 1); // needed for soft particles / outline later
            Set(so, "m_SupportsCameraOpaqueTexture", false);
            so.ApplyModifiedPropertiesWithoutUndo();
            EditorUtility.SetDirty(asset);
        }

        private static void Set(SerializedObject so, string name, float v) { var p = Find(so, name); if (p != null) p.floatValue = v; }
        private static void Set(SerializedObject so, string name, int v) { var p = Find(so, name); if (p != null) p.intValue = v; }
        private static void Set(SerializedObject so, string name, bool v) { var p = Find(so, name); if (p != null) p.boolValue = v; }

        private static SerializedProperty Find(SerializedObject so, string name)
        {
            var p = so.FindProperty(name);
            if (p == null) Debug.LogWarning($"[Setup] URP property '{name}' not found in this URP version; left unchanged.");
            return p;
        }

        private static void AssignQualityLevels(UniversalRenderPipelineAsset[] tiers)
        {
            var qualityAsset = AssetDatabase.LoadAllAssetsAtPath("ProjectSettings/QualitySettings.asset").FirstOrDefault();
            if (qualityAsset == null) { Debug.LogError("[Setup] QualitySettings.asset not found."); return; }

            var so = new SerializedObject(qualityAsset);
            var levels = so.FindProperty("m_QualitySettings");
            levels.arraySize = 3; // extra levels are removed; missing ones are copied from the last
            for (int i = 0; i < 3; i++)
            {
                var level = levels.GetArrayElementAtIndex(i);
                level.FindPropertyRelative("name").stringValue = TierNames[i];
                var rp = level.FindPropertyRelative("customRenderPipeline");
                if (rp != null) rp.objectReferenceValue = tiers[i];
                var vsync = level.FindPropertyRelative("vSyncCount");
                if (vsync != null) vsync.intValue = 0;
                var aa = level.FindPropertyRelative("antiAliasing");
                if (aa != null) aa.intValue = 0; // MSAA is controlled by the URP asset
            }

            var current = so.FindProperty("m_CurrentQuality");
            if (current != null) current.intValue = 1;

            var perPlatform = so.FindProperty("m_PerPlatformDefaultQuality");
            if (perPlatform != null)
            {
                for (int i = 0; i < perPlatform.arraySize; i++)
                {
                    var entry = perPlatform.GetArrayElementAtIndex(i);
                    var platform = entry.FindPropertyRelative("first");
                    var value = entry.FindPropertyRelative("second");
                    if (platform == null || value == null) continue;
                    value.intValue = platform.stringValue == "Android" ? 1 : 2;
                }
            }
            so.ApplyModifiedPropertiesWithoutUndo();
        }

        // ------------------------------------------------------------------ Scenes

        [MenuItem("Sinjar/Setup/3. Core Scenes + Build Settings", priority = 22)]
        public static void CreateCoreScenes()
        {
            if (!EditorSceneManager.SaveCurrentModifiedScenesIfUserWantsTo()) return;
            Directory.CreateDirectory(ScenesFolder);

            CreateSceneIfMissing(SceneIds.Boot, BuildBoot);
            CreateSceneIfMissing(SceneIds.MainMenu, BuildMainMenu);
            CreateSceneIfMissing(SceneIds.Sandbox, BuildSandbox);

            EditorBuildSettings.scenes = SceneIds.BuildOrder
                .Select(id => new EditorBuildSettingsScene($"{ScenesFolder}/{id}.unity", true))
                .ToArray();

            EditorSceneManager.OpenScene($"{ScenesFolder}/{SceneIds.Boot}.unity");
            Debug.Log("[Setup] Scenes ready. Build order: " + string.Join(" → ", SceneIds.BuildOrder));
        }

        private static void CreateSceneIfMissing(string id, System.Action build)
        {
            var path = $"{ScenesFolder}/{id}.unity";
            if (File.Exists(path)) { Debug.Log($"[Setup] Scene exists, kept: {path}"); return; }
            var scene = EditorSceneManager.NewScene(NewSceneSetup.DefaultGameObjects, NewSceneMode.Single);
            build();
            EditorSceneManager.SaveScene(scene, path);
            Debug.Log($"[Setup] Created {path}");
        }

        private static void BuildBoot()
        {
            var light = Object.FindFirstObjectByType<Light>();
            if (light != null) Object.DestroyImmediate(light.gameObject);
            var camera = Camera.main;
            if (camera != null)
            {
                camera.clearFlags = CameraClearFlags.SolidColor;
                camera.backgroundColor = new Color(0.93f, 0.89f, 0.80f); // parchment tone of the model sheets
            }
            new GameObject("BootEntry").AddComponent<BootEntry>();
        }

        private static void BuildMainMenu()
        {
            var camera = Camera.main;
            if (camera != null)
            {
                camera.clearFlags = CameraClearFlags.SolidColor;
                camera.backgroundColor = new Color(0.93f, 0.89f, 0.80f);
            }
            new GameObject("Stage1Diagnostics").AddComponent<Stage1DiagnosticsOverlay>();
            // The real main menu UI is built in the interface stage.
        }

        private static void BuildSandbox()
        {
            var ground = GameObject.CreatePrimitive(PrimitiveType.Plane);
            ground.name = "Ground (test)";
            ground.transform.localScale = new Vector3(10, 1, 10);

            // Scale-reference proxies ONLY (not character models): exact heights from the sheets,
            // used to calibrate camera, doorways and climb heights until the real models arrive.
            CreateHeightProxy("SCALE_PROXY_Saeed_142cm", CharacterDefinitions.Saeed.HeightMeters, new Vector3(-0.6f, 0, 0));
            CreateHeightProxy("SCALE_PROXY_Matou_156cm", CharacterDefinitions.Matou.HeightMeters, new Vector3(0.6f, 0, 0));

            var camera = Camera.main;
            if (camera != null)
            {
                camera.transform.position = new Vector3(0, 1.6f, -4.5f);
                camera.transform.rotation = Quaternion.Euler(8, 0, 0);
            }
            new GameObject("Stage1Diagnostics").AddComponent<Stage1DiagnosticsOverlay>();
        }

        private static void CreateHeightProxy(string name, float height, Vector3 position)
        {
            var proxy = GameObject.CreatePrimitive(PrimitiveType.Capsule);
            proxy.name = name;
            // Unity capsule is 2 m tall at scale 1.
            proxy.transform.localScale = new Vector3(0.35f, height / 2f, 0.35f);
            proxy.transform.position = position + Vector3.up * (height / 2f);
        }
    }
}
