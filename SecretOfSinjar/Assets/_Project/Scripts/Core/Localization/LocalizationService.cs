using System;
using System.Collections.Generic;

namespace Sinjar.Core.Localization
{
    public enum Language
    {
        Arabic = 0,
        English = 1
    }

    public static class LanguageInfo
    {
        public static string Code(Language lang) => lang == Language.Arabic ? "ar" : "en";

        public static bool TryParse(string code, out Language lang)
        {
            switch ((code ?? "").Trim().ToLowerInvariant())
            {
                case "ar": lang = Language.Arabic; return true;
                case "en": lang = Language.English; return true;
                default: lang = Language.English; return false;
            }
        }

        public static bool IsRightToLeft(Language lang) => lang == Language.Arabic;
    }

    /// <summary>JSON shape of Resources/Localization/{code}.json (JsonUtility friendly).</summary>
    [Serializable]
    public sealed class LocalizationFile
    {
        public string language = "";
        public List<LocalizationEntry> entries = new List<LocalizationEntry>();
    }

    [Serializable]
    public sealed class LocalizationEntry
    {
        public string key = "";
        public string value = "";
    }

    /// <summary>
    /// Key -> text lookup with English fallback. Missing keys render as "#key#" so they
    /// are visible in testing instead of silently empty.
    /// </summary>
    public sealed class LocalizationService
    {
        public const Language FallbackLanguage = Language.English;

        private readonly Dictionary<Language, Dictionary<string, string>> _tables =
            new Dictionary<Language, Dictionary<string, string>>();

        public Language CurrentLanguage { get; private set; } = FallbackLanguage;
        public bool IsRightToLeft => LanguageInfo.IsRightToLeft(CurrentLanguage);

        public event Action<Language> LanguageChanged;

        public void LoadTable(LocalizationFile file)
        {
            if (file == null) throw new ArgumentNullException(nameof(file));
            if (!LanguageInfo.TryParse(file.language, out var lang))
                throw new ArgumentException($"Unknown language code '{file.language}'");

            var table = new Dictionary<string, string>(StringComparer.Ordinal);
            foreach (var e in file.entries)
            {
                if (string.IsNullOrEmpty(e.key)) continue;
                if (table.ContainsKey(e.key))
                    throw new ArgumentException($"Duplicate localization key '{e.key}' in '{file.language}'");
                table[e.key] = e.value ?? "";
            }
            _tables[lang] = table;
        }

        public bool HasTable(Language lang) => _tables.ContainsKey(lang);

        public void SetLanguage(Language lang)
        {
            if (lang == CurrentLanguage) return;
            CurrentLanguage = lang;
            LanguageChanged?.Invoke(lang);
        }

        public bool HasKey(string key, Language lang) =>
            _tables.TryGetValue(lang, out var t) && t.ContainsKey(key);

        public IEnumerable<string> Keys(Language lang) =>
            _tables.TryGetValue(lang, out var t) ? (IEnumerable<string>)t.Keys : Array.Empty<string>();

        /// <summary>Logical (unshaped) text. Use <see cref="GetDisplay"/> for text going to a TMP label.</summary>
        public string Get(string key, params object[] args)
        {
            string value = null;
            if (_tables.TryGetValue(CurrentLanguage, out var table)) table.TryGetValue(key, out value);
            if (value == null && _tables.TryGetValue(FallbackLanguage, out var fallback)) fallback.TryGetValue(key, out value);
            if (value == null) return "#" + key + "#";
            if (args != null && args.Length > 0)
            {
                try { value = string.Format(value, args); }
                catch (FormatException) { /* keep unformatted text rather than crash */ }
            }
            return value;
        }

        /// <summary>Text ready for a renderer without Arabic shaping (shaped + visually ordered when RTL).</summary>
        public string GetDisplay(string key, params object[] args)
        {
            var text = Get(key, args);
            return IsRightToLeft ? ArabicShaper.ToVisual(text) : text;
        }
    }
}
