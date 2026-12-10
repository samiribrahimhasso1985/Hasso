using System.IO;
using System.Linq;
using UnityEditor;
using UnityEditor.Build.Reporting;
using UnityEngine;

namespace Sinjar.EditorTools
{
    /// <summary>
    /// Exports the Xcode project for iOS. Unity cannot produce an .ipa by itself: the exported
    /// project must be archived and signed on macOS (a Mac or Unity Build Automation's Mac builders).
    ///   Unity -batchmode -quit -projectPath . -executeMethod Sinjar.EditorTools.IosBuild.ExportXcodeProject
    /// Signing uses automatic signing with the team id from SINJAR_APPLE_TEAM_ID (never committed).
    /// </summary>
    public static class IosBuild
    {
        public const string OutputFolder = "Builds/iOS";

        [MenuItem("Sinjar/Build/iOS Xcode Project (development)", priority = 110)]
        public static void ExportXcodeProjectDevelopment() =>
            Export(BuildOptions.Development | BuildOptions.AllowDebugging);

        [MenuItem("Sinjar/Build/iOS Xcode Project (release)", priority = 111)]
        public static void ExportXcodeProject() => Export(BuildOptions.None);

        private static void Export(BuildOptions options)
        {
            if (EditorUserBuildSettings.activeBuildTarget != BuildTarget.iOS &&
                !EditorUserBuildSettings.SwitchActiveBuildTarget(BuildTargetGroup.iOS, BuildTarget.iOS))
            {
                Fail("iOS build support is not installed for this Unity version (Unity Hub ▸ Installs ▸ Add modules).");
                return;
            }

            ProjectSetupWizard.ApplyIosPlayerSettings();
            var scenes = EditorBuildSettings.scenes.Where(s => s.enabled).Select(s => s.path).ToArray();
            if (scenes.Length == 0) { Fail("No scenes in Build Settings. Run Sinjar ▸ Setup ▸ Run Full Setup first."); return; }

            Directory.CreateDirectory(OutputFolder);
            var report = BuildPipeline.BuildPlayer(new BuildPlayerOptions
            {
                scenes = scenes,
                locationPathName = OutputFolder,
                target = BuildTarget.iOS,
                targetGroup = BuildTargetGroup.iOS,
                options = options
            });

            var s = report.summary;
            if (s.result == BuildResult.Succeeded) Debug.Log($"[Build] Xcode project exported to {s.outputPath}");
            else Fail($"iOS export {s.result}: {s.totalErrors} error(s).");
        }

        private static void Fail(string message)
        {
            Debug.LogError("[Build] " + message);
            if (Application.isBatchMode) EditorApplication.Exit(1);
        }
    }
}
