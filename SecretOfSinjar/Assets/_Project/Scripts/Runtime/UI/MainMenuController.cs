using Sinjar.Core.Localization;
using Sinjar.Core.Save;
using Sinjar.Core.Settings;
using Sinjar.Runtime.Bootstrap;
using Sinjar.Runtime.Debugging;
using Sinjar.Runtime.Localization;
using Sinjar.Runtime.Rendering;
using TMPro;
using UnityEngine;
using UnityEngine.UI;

namespace Sinjar.Runtime.UI
{
    /// <summary>
    /// Main menu: title, the two heroes' portraits (cropped from the official model sheets),
    /// New Game, Continue, language, graphics quality, quit (Android only — iOS apps must not quit
    /// themselves) and the historical disclaimer. Built at runtime.
    /// </summary>
    public sealed class MainMenuController : MonoBehaviour
    {
        private Button _continue;
        private TMP_Text _status;
        private LocalizedText _qualityLabel;

        private void Start()
        {
            if (!GameServices.IsReady) return;
            GameServices.Input.SetGameplayEnabled(false);
            Build();
        }

        private void Build()
        {
            var canvas = UiBuilder.CreateCanvas("MainMenuCanvas");
            UiBuilder.Stretch((RectTransform)UiBuilder.Panel(canvas.transform, "Background", UiBuilder.Parchment).transform);
            var safe = UiBuilder.SafeArea(canvas.transform);

            var title = UiBuilder.Label(safe, "game.title", 96, UiBuilder.Ink);
            UiBuilder.Place((RectTransform)title.transform, new Vector2(0.5f, 1f), new Vector2(1400, 130), new Vector2(0, -40));
            var subtitle = UiBuilder.Label(safe, "game.subtitle", 44, UiBuilder.Leather);
            UiBuilder.Place((RectTransform)subtitle.transform, new Vector2(0.5f, 1f), new Vector2(1400, 70), new Vector2(0, -170));

            // Heroes
            Portrait(safe, "Portraits/saeed", "character.saeed.name", new Vector2(0.17f, 0.52f));
            Portrait(safe, "Portraits/matou", "character.matou.name", new Vector2(0.83f, 0.52f));

            // Buttons column
            var column = UiBuilder.Rect(safe, "Buttons");
            UiBuilder.Place(column, new Vector2(0.5f, 0.5f), new Vector2(620, 560), new Vector2(0, -40));
            var layout = column.gameObject.AddComponent<VerticalLayoutGroup>();
            layout.spacing = 22;
            layout.childForceExpandHeight = true;
            layout.childControlHeight = true;
            layout.childControlWidth = true;

            UiBuilder.TextButton(column, "menu.new_game", OnNewGame);
            _continue = UiBuilder.TextButton(column, "menu.continue", OnContinue);
            UiBuilder.TextButton(column, "menu.language", OnToggleLanguage);
            var quality = UiBuilder.TextButton(column, "settings.quality_value", OnCycleQuality, 40f);
            _qualityLabel = quality.GetComponentInChildren<LocalizedText>();
            if (Application.platform != RuntimePlatform.IPhonePlayer)
                UiBuilder.TextButton(column, "menu.quit", Application.Quit);

            _status = UiBuilder.Label(safe, "loading", 34, UiBuilder.Leather);
            UiBuilder.Place((RectTransform)_status.transform, new Vector2(0.5f, 0f), new Vector2(1400, 60), new Vector2(0, 95));
            _status.gameObject.SetActive(false);

            var disclaimer = UiBuilder.Label(safe, "disclaimer.historical", 26, UiBuilder.Leather);
            UiBuilder.Place((RectTransform)disclaimer.transform, new Vector2(0.5f, 0f), new Vector2(1500, 80), new Vector2(0, 12));

            if (Debug.isDebugBuild || Application.isEditor)
            {
                var diag = UiBuilder.TextButton(safe, "debug.stage1_title", ToggleDiagnostics, 26f);
                UiBuilder.Place((RectTransform)diag.transform, new Vector2(1f, 1f), new Vector2(300, 64), new Vector2(-10, -10));
            }

            RefreshState();
        }

        private static void Portrait(Transform parent, string resource, string nameKey, Vector2 anchor)
        {
            var frame = UiBuilder.Panel(parent, "Frame_" + nameKey, UiBuilder.Leather);
            UiBuilder.Place((RectTransform)frame.transform, anchor, new Vector2(360, 360));
            var img = UiBuilder.PortraitImage(frame.transform, resource, "Portrait");
            var rt = (RectTransform)img.transform;
            UiBuilder.Stretch(rt);
            rt.offsetMin = new Vector2(8, 8);
            rt.offsetMax = new Vector2(-8, -8);

            var label = UiBuilder.Label(parent, nameKey, 52, UiBuilder.Ink);
            UiBuilder.Place((RectTransform)label.transform, anchor, new Vector2(360, 70), new Vector2(0, -225));
        }

        private void RefreshState()
        {
            _continue.interactable = GameSession.HasContinue;
            UpdateQualityLabel();
        }

        private void UpdateQualityLabel()
        {
            string tierKey = "settings.quality." + QualityManager.CurrentTier.ToString().ToLowerInvariant();
            _qualityLabel.SetArguments(GameServices.Localization.Get(tierKey));
        }

        private void OnNewGame()
        {
            ShowStatus("loading");
            GameSession.StartNewGame();
        }

        private void OnContinue()
        {
            var status = GameSession.Continue();
            switch (status)
            {
                case SaveLoadStatus.Ok: ShowStatus("loading"); break;
                case SaveLoadStatus.RecoveredFromBackup: ShowStatus("save.recovered"); break;
                default: ShowStatus("save.no_save"); break;
            }
        }

        private void OnToggleLanguage()
        {
            var loc = GameServices.Localization;
            loc.SetLanguage(loc.CurrentLanguage == Language.Arabic ? Language.English : Language.Arabic);
            GameServices.SaveSettings();
        }

        private void OnCycleQuality()
        {
            var next = (QualityTier)(((int)QualityManager.CurrentTier + 1) % 3);
            GameServices.Settings.qualityTier = (int)next;
            QualityManager.Apply(next, GameServices.Settings.allow60Fps);
            GameServices.SaveSettings();
            UpdateQualityLabel();
        }

        private void ShowStatus(string key)
        {
            _status.gameObject.SetActive(true);
            _status.GetComponent<LocalizedText>().Key = key;
        }

        private void ToggleDiagnostics()
        {
            var existing = FindFirstObjectByType<Stage1DiagnosticsOverlay>();
            if (existing != null) Destroy(existing.gameObject);
            else new GameObject("Diagnostics").AddComponent<Stage1DiagnosticsOverlay>();
        }
    }
}
