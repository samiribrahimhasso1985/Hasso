using System.Collections.Generic;
using TMPro;
using UnityEngine;

namespace Sinjar.Runtime.UI
{
    /// <summary>
    /// Game fonts, created at runtime as dynamic TextMeshPro font assets (no editor step needed):
    ///   Noto Sans (Latin) as primary, Noto Naskh Arabic as fallback for Arabic glyphs.
    /// Both are SIL Open Font License fonts (Resources/Fonts/OFL-NotoFonts.txt).
    /// Noto Naskh Arabic contains all Arabic Presentation Forms produced by ArabicShaper.
    /// </summary>
    public static class FontLibrary
    {
        private const string LatinPath = "Fonts/NotoSans-Regular";
        private const string ArabicPath = "Fonts/NotoNaskhArabic-Regular";

        private static TMP_FontAsset _default;

        public static TMP_FontAsset Default
        {
            get
            {
                if (_default == null) _default = Build();
                return _default;
            }
        }

        private static TMP_FontAsset Build()
        {
            var latinFont = Resources.Load<Font>(LatinPath);
            var arabicFont = Resources.Load<Font>(ArabicPath);
            if (latinFont == null || arabicFont == null)
            {
                Debug.LogError("[Fonts] Missing fonts in Resources/Fonts. Falling back to TMP default font.");
                return TMP_Settings.defaultFontAsset;
            }

            var latin = TMP_FontAsset.CreateFontAsset(latinFont);
            var arabic = TMP_FontAsset.CreateFontAsset(arabicFont);
            if (latin == null || arabic == null)
            {
                Debug.LogError("[Fonts] Could not create dynamic font assets (TMP shaders missing?). Run Sinjar > Setup.");
                return TMP_Settings.defaultFontAsset;
            }
            latin.name = "NotoSans (dynamic)";
            arabic.name = "NotoNaskhArabic (dynamic)";
            latin.fallbackFontAssetTable = new List<TMP_FontAsset> { arabic };
            return latin;
        }

        [RuntimeInitializeOnLoadMethod(RuntimeInitializeLoadType.SubsystemRegistration)]
        private static void ResetStatics() => _default = null;
    }
}
