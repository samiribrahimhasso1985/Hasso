using System;
using Sinjar.Core.Events;
using Sinjar.Core.Localization;
using Sinjar.Core.Save;
using Sinjar.Core.Settings;
using Sinjar.Runtime.Input;
using Sinjar.Runtime.Localization;
using Sinjar.Runtime.Rendering;
using Sinjar.Runtime.Save;
using Sinjar.Runtime.Scenes;
using UnityEngine;

namespace Sinjar.Runtime.Bootstrap
{
    /// <summary>
    /// Single access point to game-wide services. Created once before the first scene loads
    /// (see <see cref="GameBootstrap"/>) and lives for the whole session.
    /// Gameplay code reads services from here instead of using FindObjectOfType or singletons.
    /// </summary>
    public static class GameServices
    {
        public static bool IsReady { get; private set; }

        public static EventBus Events { get; private set; }
        public static LocalizationService Localization { get; private set; }
        public static SaveService Saves { get; private set; }
        public static GameSettings Settings { get; private set; }
        public static SceneLoader Scenes { get; private set; }
        public static InputReader Input { get; private set; }

        private static ISaveStorage _storage;
        private static ISaveSerializer _serializer;

        internal static void Initialize(GameObject host)
        {
            if (IsReady) return;

            Events = new EventBus();
            _serializer = new UnityJsonSerializer();
            _storage = new FileSaveStorage();
            Saves = new SaveService(_storage, _serializer);

            Settings = LoadSettings();

            Localization = new LocalizationService();
            LocalizationLoader.LoadAll(Localization);
            var language = LanguageInfo.TryParse(Settings.language, out var saved)
                ? saved
                : LocalizationLoader.DetectDeviceLanguage();
            Localization.SetLanguage(language);
            Localization.LanguageChanged += l => Events.Publish(new LanguageChangedEvent(l));

            var tier = Settings.qualityTier >= 0
                ? (QualityTier)Settings.qualityTier
                : QualityManager.DetectRecommendedTier();
            QualityManager.Apply(tier, Settings.allow60Fps);

            Scenes = host.AddComponent<SceneLoader>();
            Input = host.AddComponent<InputReader>();

            IsReady = true;
            Debug.Log($"[GameServices] Ready. Language={language}, Quality={tier}, Saves={((FileSaveStorage)_storage).RootPath}");
        }

        public static void SaveSettings()
        {
            if (!IsReady) return;
            Settings.language = LanguageInfo.Code(Localization.CurrentLanguage);
            _storage.Write(GameSettings.FileName, _serializer.Serialize(Settings));
        }

        private static GameSettings LoadSettings()
        {
            try
            {
                var text = _storage.Read(GameSettings.FileName);
                if (!string.IsNullOrEmpty(text))
                {
                    var loaded = _serializer.Deserialize<GameSettings>(text);
                    if (loaded != null) return loaded;
                }
            }
            catch (Exception e)
            {
                Debug.LogWarning("[GameServices] Settings unreadable, using defaults: " + e.Message);
            }
            return new GameSettings();
        }

        /// <summary>Editor "Enter Play Mode" without domain reload keeps statics; reset them.</summary>
        [RuntimeInitializeOnLoadMethod(RuntimeInitializeLoadType.SubsystemRegistration)]
        private static void ResetStatics()
        {
            IsReady = false;
            Events = null;
            Localization = null;
            Saves = null;
            Settings = null;
            Scenes = null;
            Input = null;
            _storage = null;
            _serializer = null;
        }
    }
}
