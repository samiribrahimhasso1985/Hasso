using Sinjar.Core.Localization;
using Sinjar.Runtime.Bootstrap;
using TMPro;
using UnityEngine;

namespace Sinjar.Runtime.Localization
{
    /// <summary>
    /// Put on any TextMeshPro label. Shows the localized string for <see cref="key"/>, shapes
    /// Arabic, mirrors alignment for RTL and refreshes when the language changes.
    /// The TMP font asset must include Arabic Presentation Forms-B (U+FE70–U+FEFF) and
    /// Forms-A (U+FB50–U+FDFF) — see Docs/ARCHITECTURE.md §6.
    /// </summary>
    [RequireComponent(typeof(TMP_Text))]
    public sealed class LocalizedText : MonoBehaviour
    {
        [SerializeField] private string key = "";
        [SerializeField] private bool mirrorAlignmentForRtl = true;

        private TMP_Text _label;
        private object[] _args;
        private TextAlignmentOptions _ltrAlignment;

        public string Key
        {
            get => key;
            set { key = value; Refresh(); }
        }

        public void SetArguments(params object[] args)
        {
            _args = args;
            Refresh();
        }

        private void Awake()
        {
            _label = GetComponent<TMP_Text>();
            _ltrAlignment = _label.alignment;
        }

        private void OnEnable()
        {
            if (GameServices.IsReady) GameServices.Localization.LanguageChanged += OnLanguageChanged;
            Refresh();
        }

        private void OnDisable()
        {
            if (GameServices.IsReady) GameServices.Localization.LanguageChanged -= OnLanguageChanged;
        }

        private void OnLanguageChanged(Language _) => Refresh();

        public void Refresh()
        {
            if (_label == null || !GameServices.IsReady || string.IsNullOrEmpty(key)) return;
            var loc = GameServices.Localization;
            _label.isRightToLeftText = false; // we provide visual order ourselves
            _label.text = loc.GetDisplay(key, _args);
            if (mirrorAlignmentForRtl) _label.alignment = loc.IsRightToLeft ? Mirror(_ltrAlignment) : _ltrAlignment;
        }

        private static TextAlignmentOptions Mirror(TextAlignmentOptions a)
        {
            switch (a)
            {
                case TextAlignmentOptions.TopLeft: return TextAlignmentOptions.TopRight;
                case TextAlignmentOptions.Left: return TextAlignmentOptions.Right;
                case TextAlignmentOptions.BottomLeft: return TextAlignmentOptions.BottomRight;
                case TextAlignmentOptions.TopRight: return TextAlignmentOptions.TopLeft;
                case TextAlignmentOptions.Right: return TextAlignmentOptions.Left;
                case TextAlignmentOptions.BottomRight: return TextAlignmentOptions.BottomLeft;
                default: return a;
            }
        }
    }
}
