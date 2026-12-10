using Sinjar.Core.Characters;
using Sinjar.Core.Events;
using Sinjar.Core.Scenes;
using Sinjar.Runtime.Bootstrap;
using Sinjar.Runtime.Characters;
using Sinjar.Runtime.Localization;
using UnityEngine;
using UnityEngine.InputSystem.OnScreen;
using UnityEngine.UI;

namespace Sinjar.Runtime.UI
{
    /// <summary>
    /// Gameplay touch interface (landscape):
    ///   left thumb  — virtual joystick (Input System OnScreenStick → Gamepad left stick)
    ///   right side  — drag anywhere to look around (TouchLookArea)
    ///   right thumb — Jump, Interact, Switch hero (portrait of the hero you will switch to)
    ///   top         — active hero name, pause
    /// On-screen controls emit the same Gamepad controls as a real controller, so gameplay code
    /// is identical for touch, gamepad and keyboard testing.
    /// </summary>
    public sealed class HudController : MonoBehaviour
    {
        [SerializeField] private PartyController party;

        private Image _switchPortrait;
        private LocalizedText _activeName;
        private GameObject _pausePanel;
        private Sprite _saeedSprite, _matouSprite;

        public void Configure(PartyController partyController) => party = partyController;

        private void Start()
        {
            if (!GameServices.IsReady) return;
            Build();
            GameServices.Input.SetGameplayEnabled(true);
            GameServices.Input.PausePressed += TogglePause;
            GameServices.Events.Subscribe<ActiveCharacterChangedEvent>(OnCharacterChanged);
            RefreshCharacter();
        }

        private void OnDestroy()
        {
            if (!GameServices.IsReady) return;
            GameServices.Input.PausePressed -= TogglePause;
            GameServices.Events.Unsubscribe<ActiveCharacterChangedEvent>(OnCharacterChanged);
            Time.timeScale = 1f;
        }

        private void Build()
        {
            var canvas = UiBuilder.CreateCanvas("HudCanvas", 10);

            // Look area first so the buttons drawn after it receive touches on top of it.
            var look = UiBuilder.Panel(canvas.transform, "TouchLookArea", Color.clear);
            var lookRt = (RectTransform)look.transform;
            lookRt.anchorMin = new Vector2(0.35f, 0f);
            lookRt.anchorMax = Vector2.one;
            lookRt.offsetMin = lookRt.offsetMax = Vector2.zero;
            look.gameObject.AddComponent<TouchLookArea>();

            var safe = UiBuilder.SafeArea(canvas.transform);

            // Joystick: background ring + knob carrying OnScreenStick.
            var ring = UiBuilder.Panel(safe, "JoystickRing", UiBuilder.TouchFill);
            ring.sprite = UiBuilder.Circle;
            UiBuilder.Place((RectTransform)ring.transform, new Vector2(0f, 0f), new Vector2(300, 300), new Vector2(90, 70));
            var knob = UiBuilder.Panel(ring.transform, "JoystickKnob", new Color(1f, 1f, 1f, 0.75f));
            knob.sprite = UiBuilder.Circle;
            UiBuilder.Place((RectTransform)knob.transform, new Vector2(0.5f, 0.5f), new Vector2(130, 130));
            var stick = knob.gameObject.AddComponent<OnScreenStick>();
            stick.controlPath = "<Gamepad>/leftStick";
            stick.movementRange = 110f;

            RoundButton(safe, "hud.jump", "<Gamepad>/buttonSouth", new Vector2(1f, 0f), new Vector2(-90, 80), 190);
            RoundButton(safe, "hud.interact", "<Gamepad>/buttonWest", new Vector2(1f, 0f), new Vector2(-310, 70), 160);

            // Switch hero: shows the portrait of the hero you will switch TO.
            var sw = UiBuilder.Panel(safe, "SwitchButton", UiBuilder.Leather);
            sw.sprite = UiBuilder.Circle;
            UiBuilder.Place((RectTransform)sw.transform, new Vector2(1f, 0f), new Vector2(170, 170), new Vector2(-120, 330)); // label clears the jump button
            var mask = sw.gameObject.AddComponent<Mask>();
            mask.showMaskGraphic = true;
            _switchPortrait = UiBuilder.PortraitImage(sw.transform, "Portraits/matou", "Portrait");
            var pr = (RectTransform)_switchPortrait.transform;
            UiBuilder.Stretch(pr);
            pr.offsetMin = new Vector2(8, 8);
            pr.offsetMax = new Vector2(-8, -8);
            _switchPortrait.raycastTarget = false;
            var swButton = sw.gameObject.AddComponent<OnScreenButton>();
            swButton.controlPath = "<Gamepad>/buttonNorth";
            var swLabel = UiBuilder.Label(sw.transform, "hud.switch_character", 30, UiBuilder.Ink);
            UiBuilder.Place((RectTransform)swLabel.transform, new Vector2(0.5f, 0f), new Vector2(220, 44), new Vector2(0, -50));

            _saeedSprite = SpriteFrom("Portraits/saeed");
            _matouSprite = SpriteFrom("Portraits/matou");

            // Top bar: active hero, pause.
            var activeLabel = UiBuilder.Label(safe, "hud.active_character", 40, Color.white);
            UiBuilder.Place((RectTransform)activeLabel.transform, new Vector2(0f, 1f), new Vector2(700, 64), new Vector2(30, -20));
            activeLabel.alignment = TMPro.TextAlignmentOptions.Left;
            _activeName = activeLabel.GetComponent<LocalizedText>();

            var pause = UiBuilder.TextButton(safe, "pause.title", TogglePause, 32f);
            UiBuilder.Place((RectTransform)pause.transform, new Vector2(1f, 1f), new Vector2(220, 80), new Vector2(-20, -20));

            BuildPausePanel(canvas.transform);
        }

        private static void RoundButton(Transform parent, string key, string controlPath, Vector2 anchor, Vector2 offset, float size)
        {
            var img = UiBuilder.Panel(parent, "Button_" + key, UiBuilder.TouchFill);
            img.sprite = UiBuilder.Circle;
            UiBuilder.Place((RectTransform)img.transform, anchor, new Vector2(size, size), offset);
            var button = img.gameObject.AddComponent<OnScreenButton>();
            button.controlPath = controlPath;
            var label = UiBuilder.Label(img.transform, key, size * 0.2f, Color.white);
            UiBuilder.Stretch((RectTransform)label.transform);
        }

        private void BuildPausePanel(Transform canvas)
        {
            var dim = UiBuilder.Panel(canvas, "PausePanel", new Color(0f, 0f, 0f, 0.6f));
            UiBuilder.Stretch((RectTransform)dim.transform);
            _pausePanel = dim.gameObject;

            var box = UiBuilder.Panel(dim.transform, "Box", UiBuilder.Parchment);
            UiBuilder.Place((RectTransform)box.transform, new Vector2(0.5f, 0.5f), new Vector2(640, 600));
            var layout = box.gameObject.AddComponent<VerticalLayoutGroup>();
            layout.padding = new RectOffset(40, 40, 40, 40);
            layout.spacing = 24;
            layout.childControlHeight = layout.childControlWidth = true;
            layout.childForceExpandHeight = true;

            UiBuilder.Label(box.transform, "pause.title", 60, UiBuilder.Ink);
            UiBuilder.TextButton(box.transform, "pause.resume", TogglePause);
            UiBuilder.TextButton(box.transform, "pause.save", SaveGame);
            UiBuilder.TextButton(box.transform, "pause.main_menu", QuitToMenu);
            _pausePanel.SetActive(false);
        }

        private void TogglePause()
        {
            bool show = !_pausePanel.activeSelf;
            _pausePanel.SetActive(show);
            Time.timeScale = show ? 0f : 1f;
            // Pause stays available while paused; movement/look are suspended by timeScale + the overlay.
        }

        private void SaveGame()
        {
            if (party != null) GameSession.SaveNow(party.WriteTo);
            TogglePause();
        }

        private void QuitToMenu()
        {
            Time.timeScale = 1f;
            GameServices.Input.SetGameplayEnabled(false);
            GameServices.Scenes.Load(SceneIds.MainMenu);
        }

        private void OnCharacterChanged(ActiveCharacterChangedEvent e) => RefreshCharacter();

        private void RefreshCharacter()
        {
            if (party == null || party.State == null) return;
            var active = party.State.Active;
            _activeName.SetArguments(GameServices.Localization.Get(CharacterDefinitions.Get(active).NameKey));
            _switchPortrait.sprite = active == CharacterId.Saeed ? _matouSprite : _saeedSprite;
        }

        private static Sprite SpriteFrom(string path)
        {
            var tex = Resources.Load<Texture2D>(path);
            return tex == null ? null : Sprite.Create(tex, new Rect(0, 0, tex.width, tex.height), new Vector2(0.5f, 0.5f));
        }
    }
}
