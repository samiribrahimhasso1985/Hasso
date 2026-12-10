using System;
using System.IO;
using System.Linq;
using UnityEditor;
using UnityEditor.Build.Reporting;
using UnityEngine;

namespace Sinjar.EditorTools
{
    /// <summary>
    /// APK builds from the menu or the command line:
    ///   Unity -batchmode -quit -projectPath . -executeMethod Sinjar.EditorTools.AndroidBuild.BuildDevelopmentApk -logFile build.log
    /// Release signing reads the keystore from environment variables (never committed):
    ///   SINJAR_KEYSTORE_PATH, SINJAR_KEYSTORE_PASS, SINJAR_KEY_ALIAS, SINJAR_KEY_PASS
    /// </summary>
    public static class AndroidBuild
    {
        public const string OutputFolder = "Builds/Android";

        [MenuItem("Sinjar/Build/Android Development APK", priority = 100)]
        public static void BuildDevelopmentApk() =>
            Build("SecretOfSinjar-dev.apk", BuildOptions.Development | BuildOptions.AllowDebugging, sign: false);

        [MenuItem("Sinjar/Build/Android Release APK (signed)", priority = 101)]
        public static void BuildReleaseApk() =>
            Build("SecretOfSinjar-release.apk", BuildOptions.None, sign: true);

        private static void Build(string fileName, BuildOptions options, bool sign)
        {
            if (EditorUserBuildSettings.activeBuildTarget != BuildTarget.Android &&
                !EditorUserBuildSettings.SwitchActiveBuildTarget(BuildTargetGroup.Android, BuildTarget.Android))
            {
                Fail("Android build support is not installed for this Unity version (Unity Hub ▸ Installs ▸ Add modules).");
                return;
            }

            EditorUserBuildSettings.buildAppBundle = false;

            if (sign && !ConfigureSigning()) return;
            if (!sign) PlayerSettings.Android.useCustomKeystore = false;

            var scenes = EditorBuildSettings.scenes.Where(s => s.enabled).Select(s => s.path).ToArray();
            if (scenes.Length == 0)
            {
                Fail("No scenes in Build Settings. Run Sinjar ▸ Setup ▸ Run Full Setup first.");
                return;
            }

            Directory.CreateDirectory(OutputFolder);
            var report = BuildPipeline.BuildPlayer(new BuildPlayerOptions
            {
                scenes = scenes,
                locationPathName = Path.Combine(OutputFolder, fileName),
                target = BuildTarget.Android,
                targetGroup = BuildTargetGroup.Android,
                options = options
            });

            var s = report.summary;
            if (s.result == BuildResult.Succeeded)
            {
                Debug.Log($"[Build] OK: {s.outputPath} ({s.totalSize / (1024f * 1024f):0.0} MB) in {s.totalTime.TotalSeconds:0}s");
            }
            else
            {
                Fail($"Build {s.result}: {s.totalErrors} error(s). See the Console / log file.");
            }
        }

        private static bool ConfigureSigning()
        {
            string path = Environment.GetEnvironmentVariable("SINJAR_KEYSTORE_PATH");
            string storePass = Environment.GetEnvironmentVariable("SINJAR_KEYSTORE_PASS");
            string alias = Environment.GetEnvironmentVariable("SINJAR_KEY_ALIAS");
            string keyPass = Environment.GetEnvironmentVariable("SINJAR_KEY_PASS");

            if (string.IsNullOrEmpty(path) || !File.Exists(path) || string.IsNullOrEmpty(storePass) ||
                string.IsNullOrEmpty(alias) || string.IsNullOrEmpty(keyPass))
            {
                Fail("Release signing needs SINJAR_KEYSTORE_PATH / SINJAR_KEYSTORE_PASS / SINJAR_KEY_ALIAS / SINJAR_KEY_PASS.");
                return false;
            }

            PlayerSettings.Android.useCustomKeystore = true;
            PlayerSettings.Android.keystoreName = path;
            PlayerSettings.Android.keystorePass = storePass;
            PlayerSettings.Android.keyaliasName = alias;
            PlayerSettings.Android.keyaliasPass = keyPass;
            return true;
        }

        private static void Fail(string message)
        {
            Debug.LogError("[Build] " + message);
            if (Application.isBatchMode) EditorApplication.Exit(1);
        }
    }
}
