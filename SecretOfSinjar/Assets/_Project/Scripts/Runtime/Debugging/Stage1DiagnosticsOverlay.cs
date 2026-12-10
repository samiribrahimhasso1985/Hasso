using Sinjar.Core.Characters;
using Sinjar.Core.Events;
using Sinjar.Core.Localization;
using Sinjar.Core.Save;
using Sinjar.Core.Scenes;
using Sinjar.Core.Settings;
using Sinjar.Runtime.Bootstrap;
using Sinjar.Runtime.Rendering;
using UnityEngine;

namespace Sinjar.Runtime.Debugging
{
    /// <summary>
    /// Stage 1 test panel (IMGUI, no art needed). Lets a tester exercise every foundation
    /// system on a device: language, quality tiers, save/load, scene loading, input events.
    /// Placed in the MainMenu and Sandbox scenes by the setup wizard. Removed from release builds.
    /// </summary>
    public sealed class Stage1DiagnosticsOverlay : MonoBehaviour
    {
        private string _log = "";
        private CharacterId _active = CharacterId.Saeed;
        private float _fps;
        private float _fpsTimer;
        private int _frames;
        private GUIStyle _button, _label, _box;

        private void Awake()
        {
            // Only in the editor and development builds.
            if (!Application.isEditor && !Debug.isDebugBuild) Destroy(this);
        }

        private void OnEnable()
        {
            if (!GameServices.IsReady) return;
            var input = GameServices.Input;
            input.JumpPressed += OnJump;
            input.InteractPressed += OnInteract;
            input.SwitchCharacterPressed += SwitchCharacter;
            input.PausePressed += OnPause;
            GameServices.Events.Subscribe<ActiveCharacterChangedEvent>(OnCharacterChanged);
        }

        private void OnDisable()
        {
            if (!GameServices.IsReady) return;
            var input = GameServices.Input;
            input.JumpPressed -= OnJump;
            input.InteractPressed -= OnInteract;
            input.SwitchCharacterPressed -= SwitchCharacter;
            input.PausePressed -= OnPause;
            GameServices.Events.Unsubscribe<ActiveCharacterChangedEvent>(OnCharacterChanged);
        }

        private void OnJump() => Log("Input: Jump");
        private void OnInteract() => Log("Input: Interact");
        private void OnPause() => Log("Input: Pause");

        private void SwitchCharacter()
        {
            var previous = _active;
            _active = CharacterDefinitions.Other(_active);
            GameServices.Events.Publish(new ActiveCharacterChangedEvent(previous, _active));
        }

        private void OnCharacterChanged(ActiveCharacterChangedEvent e) => Log($"Event: active character {e.Previous} -> {e.Current}");

        private void Log(string line)
        {
            _log = line + "\n" + _log;
            if (_log.Length > 1200) _log = _log.Substring(0, 1200);
            Debug.Log("[Stage1] " + line);
        }

        private void Update()
        {
            _frames++;
            _fpsTimer += Time.unscaledDeltaTime;
            if (_fpsTimer >= 0.5f)
            {
                _fps = _frames / _fpsTimer;
                _frames = 0;
                _fpsTimer = 0f;
            }
        }

        private void EnsureStyles()
        {
            if (_button != null) return;
            int size = Mathf.RoundToInt(Mathf.Max(18, Screen.height / 40f));
            _button = new GUIStyle(GUI.skin.button) { fontSize = size };
            _label = new GUIStyle(GUI.skin.label) { fontSize = size, wordWrap = true };
            _box = new GUIStyle(GUI.skin.box);
        }

        private void OnGUI()
        {
            if (!GameServices.IsReady) return;
            EnsureStyles();

            float w = Mathf.Min(Screen.width * 0.45f, 900f);
            float h = Screen.height - 40f;
            GUILayout.BeginArea(new Rect(20, 20, w, h), _box);

            var loc = GameServices.Localization;
            GUILayout.Label($"THE SECRET OF SINJAR — Stage 1 diagnostics", _label);
            GUILayout.Label($"Scene: {GameServices.Scenes.CurrentScene}   FPS: {_fps:0}   Target: {Application.targetFrameRate}", _label);
            GUILayout.Label($"Quality: {QualityManager.CurrentTier} ({QualitySettings.names[QualitySettings.GetQualityLevel()]})   RAM: {SystemInfo.systemMemorySize} MB", _label);
            GUILayout.Label($"Language: {loc.CurrentLanguage}   Title: {loc.GetDisplay("game.title")}", _label);
            GUILayout.Label($"Active: {loc.Get(CharacterDefinitions.Get(_active).NameKey)} ({CharacterDefinitions.Get(_active).HeightCm} cm)", _label);

            GUILayout.BeginHorizontal();
            if (GUILayout.Button("العربية / Arabic", _button)) SetLanguage(Language.Arabic);
            if (GUILayout.Button("English", _button)) SetLanguage(Language.English);
            GUILayout.EndHorizontal();

            GUILayout.BeginHorizontal();
            foreach (QualityTier tier in System.Enum.GetValues(typeof(QualityTier)))
            {
                if (GUILayout.Button(tier.ToString(), _button))
                {
                    GameServices.Settings.qualityTier = (int)tier;
                    QualityManager.Apply(tier, GameServices.Settings.allow60Fps);
                    GameServices.SaveSettings();
                    Log("Quality -> " + tier);
                }
            }
            GUILayout.EndHorizontal();

            GUILayout.BeginHorizontal();
            if (GUILayout.Button("Switch hero", _button)) SwitchCharacter();
            if (GUILayout.Button("Save slot 1", _button)) SaveTest();
            if (GUILayout.Button("Load slot 1", _button)) LoadTest();
            GUILayout.EndHorizontal();

            GUILayout.BeginHorizontal();
            if (GUILayout.Button("→ MainMenu", _button)) GameServices.Scenes.Load(SceneIds.MainMenu, () => Log("Loaded MainMenu"));
            if (GUILayout.Button("→ Sandbox", _button)) GameServices.Scenes.Load(SceneIds.Sandbox, () => Log("Loaded Sandbox"));
            GUILayout.EndHorizontal();

            if (GameServices.Scenes.IsLoading) GUILayout.Label($"Loading... {GameServices.Scenes.Progress:P0}", _label);
            GUILayout.Label("Move: " + GameServices.Input.Move.ToString("F2") + "  Sprint: " + GameServices.Input.SprintHeld, _label);
            GUILayout.Label(_log, _label);
            GUILayout.EndArea();
        }

        private void SetLanguage(Language lang)
        {
            GameServices.Localization.SetLanguage(lang);
            GameServices.SaveSettings();
            Log("Language -> " + lang);
        }

        private void SaveTest()
        {
            var data = new SaveData
            {
                sceneId = GameServices.Scenes.CurrentScene,
                checkpointId = "stage1_test",
                activeCharacter = _active.ToString(),
                playTimeSeconds = Time.realtimeSinceStartup
            };
            data.SetFlag("stage1_save_test", true);
            GameServices.Saves.Save(1, data);
            GameServices.Events.Publish(new GameSavedEvent(1));
            Log("Saved slot 1 (" + data.activeCharacter + ")");
        }

        private void LoadTest()
        {
            var result = GameServices.Saves.Load(1);
            if (!result.Success)
            {
                Log("Load slot 1: " + result.Status);
                return;
            }
            if (System.Enum.TryParse(result.Data.activeCharacter, out CharacterId id)) _active = id;
            GameServices.Events.Publish(new GameLoadedEvent(1));
            Log($"Loaded slot 1: {result.Status}, scene={result.Data.sceneId}, hero={result.Data.activeCharacter}, saved={result.Data.savedAtUtc}");
        }
    }
}
