using System;

namespace Sinjar.Core.Settings
{
    public enum QualityTier
    {
        Low = 0,
        Medium = 1,
        High = 2
    }

    /// <summary>Player preferences, stored separately from save slots (settings.json).</summary>
    [Serializable]
    public sealed class GameSettings
    {
        public const string FileName = "settings.json";

        public string language = "";          // "" = not chosen yet -> ask on first launch
        public int qualityTier = -1;          // -1 = auto-detect
        public bool allow60Fps = false;
        public float masterVolume = 1f;
        public float musicVolume = 0.8f;
        public float sfxVolume = 1f;
        public float voiceVolume = 1f;
        public bool subtitles = true;
        public float subtitleScale = 1f;
        public float cameraSensitivity = 1f;
        public bool invertCameraY = false;
    }

    public static class QualityHeuristics
    {
        /// <summary>
        /// Picks a starting tier from device specs. The player can always override it.
        /// Thresholds are initial estimates and will be tuned with real-device profiling (Stage 8).
        /// </summary>
        public static QualityTier Recommend(int systemMemoryMb, int processorCount, int graphicsMemoryMb)
        {
            if (systemMemoryMb >= 7000 && processorCount >= 8 && graphicsMemoryMb >= 2000) return QualityTier.High;
            if (systemMemoryMb >= 3500 && processorCount >= 6) return QualityTier.Medium;
            return QualityTier.Low;
        }

        public static int TargetFrameRate(QualityTier tier, bool allow60Fps) =>
            tier == QualityTier.High && allow60Fps ? 60 : 30;
    }
}
