using Sinjar.Core.Settings;
using UnityEngine;

namespace Sinjar.Runtime.Rendering
{
    /// <summary>
    /// Applies Low / Medium / High. Quality levels 0,1,2 in Project Settings each point to their
    /// own URP asset (Assets/_Project/Settings/URP), created by "Sinjar/Setup" in the editor.
    /// </summary>
    public static class QualityManager
    {
        public static QualityTier CurrentTier { get; private set; } = QualityTier.Medium;

        public static QualityTier DetectRecommendedTier() =>
            QualityHeuristics.Recommend(SystemInfo.systemMemorySize, SystemInfo.processorCount, SystemInfo.graphicsMemorySize);

        public static void Apply(QualityTier tier, bool allow60Fps)
        {
            CurrentTier = tier;
            int level = Mathf.Clamp((int)tier, 0, QualitySettings.names.Length - 1);
            QualitySettings.SetQualityLevel(level, applyExpensiveChanges: true);

            QualitySettings.vSyncCount = 0; // required on mobile for targetFrameRate to apply
            Application.targetFrameRate = QualityHeuristics.TargetFrameRate(tier, allow60Fps);

            // Keep the screen awake during gameplay; story scenes have long dialogues.
            Screen.sleepTimeout = SleepTimeout.NeverSleep;
        }
    }
}
