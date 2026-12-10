using UnityEngine;

namespace Sinjar.EditorTools
{
    /// <summary>
    /// Hooks for Unity Build Automation (cloud builds, configured from a browser — no local PC needed).
    /// In the build target's Advanced Settings set:
    ///   Pre-Export Method Name: Sinjar.EditorTools.CloudBuild.PreExport
    /// The scenes are generated from code, so a fresh cloud checkout gets them here before the build.
    /// Generated scenes are kept if they already exist (committed); they are never overwritten in cloud.
    /// </summary>
    public static class CloudBuild
    {
        public static void PreExport()
        {
            Debug.Log("[CloudBuild] Pre-export: running project setup.");
            ProjectSetupWizard.RunAll();
        }
    }
}
