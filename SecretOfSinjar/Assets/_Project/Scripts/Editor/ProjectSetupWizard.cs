using System;
using System.IO;
using System.Linq;
using System.Reflection;
using Sinjar.Core.Characters;
using Sinjar.Core.Scenes;
using Sinjar.Runtime.CameraSystem;
using Sinjar.Runtime.Characters;
using Sinjar.Runtime.Scenes;
using Sinjar.Runtime.UI;
using UnityEditor;
using UnityEditor.Build;
using UnityEditor.SceneManagement;
using UnityEngine;
using UnityEngine.Rendering;
using UnityEngine.Rendering.Universal;
using Object = UnityEngine.Object;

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
            ApplyIosPlayerSettings();
            EnsureTextMeshProResources();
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
            SetIfExists(typeof(PlayerSettings.Android), "optimizedFramePacing", true); // Android Frame Pacing (Swappy)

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

        [MenuItem("Sinjar/Setup/1b. iOS Player Settings", priority = 20)]
        public static void ApplyIosPlayerSettings()
        {
            var ios = NamedBuildTarget.iOS;
            PlayerSettings.SetApplicationIdentifier(ios, ApplicationId);
            PlayerSettings.SetScriptingBackend(ios, ScriptingImplementation.IL2CPP);
            PlayerSettings.SetManagedStrippingLevel(ios, ManagedStrippingLevel.Low);
            PlayerSettings.iOS.targetOSVersionString = "15.0";
            PlayerSettings.iOS.targetDevice = iOSTargetDevice.iPhoneAndiPad;
            PlayerSettings.iOS.requiresFullScreen = true;
            if (string.IsNullOrEmpty(PlayerSettings.iOS.buildNumber)) PlayerSettings.iOS.buildNumber = "1";
            PlayerSettings.SetUseDefaultGraphicsAPIs(BuildTarget.iOS, true); // Metal

            // Signing: automatic, team id from the environment (never committed).
            PlayerSettings.iOS.appleEnableAutomaticSigning = true;
            var team = Environment.GetEnvironmentVariable("SINJAR_APPLE_TEAM_ID");
            if (!string.IsNullOrEmpty(team)) PlayerSettings.iOS.appleDeveloperTeamID = team;

            Debug.Log($"[Setup] iOS player settings applied: {ApplicationId}, IL2CPP, iOS 15+, iPhone+iPad, Metal, landscape.");
        }

        // ------------------------------------------------------------------ TextMeshPro

        private static readonly string[] TmpShaders =
        {
            "TextMeshPro/Distance Field",
            "TextMeshPro/Mobile/Distance Field"
        };

        /// <summary>
        /// Imports "TMP Essential Resources" when missing (needed for runtime font creation) and
        /// marks the TMP shaders "Always Included" so dynamic Arabic/Latin fonts work in builds.
        /// The importer is called by reflection so a TMP API change can never break compilation.
        /// </summary>
        [MenuItem("Sinjar/Setup/1c. TextMeshPro Resources", priority = 20)]
        public static void EnsureTextMeshProResources()
        {
            if (Shader.Find(TmpShaders[1]) == null)
            {
                var importer = AppDomain.CurrentDomain.GetAssemblies()
                    .Select(a => a.GetType("TMPro.TMP_PackageResourceImporter"))
                    .FirstOrDefault(t => t != null);
                var method = importer?.GetMethod("ImportResources", BindingFlags.Public | BindingFlags.Static,
                    null, new[] { typeof(bool), typeof(bool), typeof(bool) }, null);
                if (method != null)
                {
                    method.Invoke(null, new object[] { true, false, false });
                    AssetDatabase.Refresh();
                    Debug.Log("[Setup] Imported TMP Essential Resources.");
                }
                else
                {
                    Debug.LogWarning("[Setup] Import TMP Essentials manually: Window ▸ TextMeshPro ▸ Import TMP Essential Resources.");
                }
            }

            var graphicsSettings = GraphicsSettings.GetGraphicsSettings();
            var so = new SerializedObject(graphicsSettings);
            var list = so.FindProperty("m_AlwaysIncludedShaders");
            if (list == null) { Debug.LogWarning("[Setup] Could not edit Always Included Shaders."); return; }
            foreach (var name in TmpShaders)
            {
                var shader = Shader.Find(name);
                if (shader == null) { Debug.LogWarning($"[Setup] Shader '{name}' not found yet (re-run after TMP import)."); continue; }
                bool present = false;
                for (int i = 0; i < list.arraySize; i++)
                    if (list.GetArrayElementAtIndex(i).objectReferenceValue == shader) present = true;
                if (present) continue;
                list.arraySize++;
                list.GetArrayElementAtIndex(list.arraySize - 1).objectReferenceValue = shader;
                Debug.Log($"[Setup] Always Included Shaders += {name}");
            }
            so.ApplyModifiedPropertiesWithoutUndo();
        }

        /// <summary>Sets an optional static editor setting; missing in some Unity versions, so never a compile error.</summary>
        private static void SetIfExists(Type type, string property, object value)
        {
            var prop = type.GetProperty(property, BindingFlags.Public | BindingFlags.Static);
            if (prop != null && prop.CanWrite) prop.SetValue(null, value);
            else Debug.LogWarning($"[Setup] {type.Name}.{property} not available in this Unity version; skipped.");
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
            Set(so, "m_RequireDepthTexture", tier >= 1); // needed for soft particles / outline later
            Set(so, "m_RequireOpaqueTexture", false);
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
        public static void CreateCoreScenes() => CreateCoreScenes(overwrite: false);

        /// <summary>The three scenes are generated from code; regenerate them after code changes.</summary>
        [MenuItem("Sinjar/Setup/Rebuild Generated Scenes (overwrite)", priority = 40)]
        public static void RebuildGeneratedScenes() => CreateCoreScenes(overwrite: true);

        public static void CreateCoreScenes(bool overwrite)
        {
            if (!Application.isBatchMode && !EditorSceneManager.SaveCurrentModifiedScenesIfUserWantsTo()) return;
            Directory.CreateDirectory(ScenesFolder);

            CreateScene(SceneIds.Boot, BuildBoot, overwrite);
            CreateScene(SceneIds.MainMenu, BuildMainMenu, overwrite);
            CreateScene(SceneIds.Sandbox, BuildSandbox, overwrite);

            EditorBuildSettings.scenes = SceneIds.BuildOrder
                .Select(id => new EditorBuildSettingsScene($"{ScenesFolder}/{id}.unity", true))
                .ToArray();

            EditorSceneManager.OpenScene($"{ScenesFolder}/{SceneIds.Boot}.unity");
            Debug.Log("[Setup] Scenes ready. Build order: " + string.Join(" → ", SceneIds.BuildOrder));
        }

        private static void CreateScene(string id, Action build, bool overwrite)
        {
            var path = $"{ScenesFolder}/{id}.unity";
            if (File.Exists(path) && !overwrite) { Debug.Log($"[Setup] Scene exists, kept: {path}"); return; }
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
            new GameObject("MainMenu").AddComponent<MainMenuController>();
        }

        /// <summary>
        /// Test ground for controls: flat area, obstacles for camera collision, a ramp and steps.
        /// The heroes are represented by SCALE PROXIES with the exact heights from the model sheets
        /// until the real Saeed and Matou models exist (Stage 2) — they are not character designs.
        /// </summary>
        private static void BuildSandbox()
        {
            var ground = GameObject.CreatePrimitive(PrimitiveType.Plane);
            ground.name = "Ground (test)";
            ground.transform.localScale = new Vector3(10, 1, 10);

            var stone = ProxyMaterial("Test_Stone", new Color(0.72f, 0.66f, 0.56f));
            ground.GetComponent<Renderer>().sharedMaterial = ProxyMaterial("Test_Ground", new Color(0.80f, 0.74f, 0.62f));
            Block("Wall (camera collision test)", new Vector3(4, 1.5f, 6), new Vector3(6, 3, 0.6f), stone);
            Block("Rock A", new Vector3(-5, 0.6f, 3), new Vector3(1.6f, 1.2f, 1.6f), stone);
            Block("Rock B", new Vector3(-2, 0.4f, 9), new Vector3(2.4f, 0.8f, 1.2f), stone);
            var ramp = Block("Ramp 20°", new Vector3(8, 0.9f, -2), new Vector3(3, 0.2f, 6), stone);
            ramp.transform.rotation = Quaternion.Euler(-20, 0, 0);
            for (int i = 0; i < 4; i++)
                Block($"Step {i + 1} (0.18 m)", new Vector3(-8, 0.09f + i * 0.18f, -4 + i * 0.5f), new Vector3(2.5f, 0.18f, 0.5f), stone);

            var saeed = CreateHero(CharacterId.Saeed, new Vector3(-0.7f, 0, 0), new Color(0.85f, 0.83f, 0.78f));
            var matou = CreateHero(CharacterId.Matou, new Vector3(0.7f, 0, -0.6f), new Color(0.62f, 0.52f, 0.40f));

            var camera = Camera.main;
            var rig = camera.gameObject.AddComponent<ThirdPersonCameraRig>();
            camera.nearClipPlane = 0.1f;
            camera.farClipPlane = 400f;

            var partyGo = new GameObject("Party");
            var party = partyGo.AddComponent<PartyController>();
            party.Configure(saeed, matou, rig);

            new GameObject("HUD").AddComponent<HudController>().Configure(party);
        }

        private static GameObject Block(string name, Vector3 position, Vector3 size, Material material)
        {
            var go = GameObject.CreatePrimitive(PrimitiveType.Cube);
            go.name = name;
            go.transform.position = position;
            go.transform.localScale = size;
            go.GetComponent<Renderer>().sharedMaterial = material;
            return go;
        }

        private static PlayableCharacter CreateHero(CharacterId id, Vector3 position, Color proxyColor)
        {
            var def = CharacterDefinitions.Get(id);
            var root = new GameObject(id.ToString());
            root.transform.position = position;
            root.AddComponent<CharacterController>();
            var hero = root.AddComponent<PlayableCharacter>();
            hero.Configure(id);

            // Visual stand-in: exact height, clearly marked as a proxy. Replaced by the Stage 2 model.
            var body = GameObject.CreatePrimitive(PrimitiveType.Capsule);
            body.name = $"SCALE_PROXY_{id}_{def.HeightCm}cm (not final art)";
            Object.DestroyImmediate(body.GetComponent<Collider>());
            body.transform.SetParent(root.transform, false);
            body.transform.localScale = new Vector3(0.38f, def.HeightMeters / 2f, 0.38f);
            body.transform.localPosition = new Vector3(0, def.HeightMeters / 2f, 0);
            body.GetComponent<Renderer>().sharedMaterial = ProxyMaterial("Proxy_" + id, proxyColor);

            var facing = GameObject.CreatePrimitive(PrimitiveType.Cube);
            facing.name = "FacingMarker";
            Object.DestroyImmediate(facing.GetComponent<Collider>());
            facing.transform.SetParent(root.transform, false);
            facing.transform.localScale = new Vector3(0.12f, 0.08f, 0.2f);
            facing.transform.localPosition = new Vector3(0, def.HeightMeters * 0.85f, 0.2f);
            facing.GetComponent<Renderer>().sharedMaterial = ProxyMaterial("Proxy_Marker", new Color(0.3f, 0.2f, 0.12f));
            return hero;
        }

        private static Material ProxyMaterial(string name, Color color)
        {
            const string folder = "Assets/_Project/Art/Materials/Test";
            Directory.CreateDirectory(folder);
            var path = $"{folder}/{name}.mat";
            var mat = AssetDatabase.LoadAssetAtPath<Material>(path);
            if (mat != null) return mat;
            var shader = Shader.Find("Universal Render Pipeline/Lit") ?? Shader.Find("Standard");
            mat = new Material(shader) { color = color };
            AssetDatabase.CreateAsset(mat, path);
            return mat;
        }
    }
}
