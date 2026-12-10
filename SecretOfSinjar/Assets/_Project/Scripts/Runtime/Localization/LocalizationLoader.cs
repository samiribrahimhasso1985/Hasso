using Sinjar.Core.Localization;
using UnityEngine;

namespace Sinjar.Runtime.Localization
{
    public static class LocalizationLoader
    {
        public const string ResourcesFolder = "Localization";

        /// <summary>Loads ar.json and en.json from Resources/Localization into the service.</summary>
        public static void LoadAll(LocalizationService service)
        {
            foreach (var lang in new[] { Language.Arabic, Language.English })
            {
                var code = LanguageInfo.Code(lang);
                var asset = Resources.Load<TextAsset>(ResourcesFolder + "/" + code);
                if (asset == null)
                {
                    Debug.LogError($"[Localization] Missing table Resources/{ResourcesFolder}/{code}.json");
                    continue;
                }
                service.LoadTable(JsonUtility.FromJson<LocalizationFile>(asset.text));
            }
        }

        /// <summary>Device language on first launch: Arabic if the system is Arabic, otherwise English.</summary>
        public static Language DetectDeviceLanguage() =>
            Application.systemLanguage == SystemLanguage.Arabic ? Language.Arabic : Language.English;
    }
}
