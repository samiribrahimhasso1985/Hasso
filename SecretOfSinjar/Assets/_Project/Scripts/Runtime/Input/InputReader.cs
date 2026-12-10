using System;
using UnityEngine;
using UnityEngine.InputSystem;

namespace Sinjar.Runtime.Input
{
    /// <summary>
    /// The only class that talks to the Input System. Gameplay reads values/events from here,
    /// so touch controls, gamepads and keyboard (editor testing) all work the same way.
    /// Actions live in Resources/Input/SinjarControls.inputactions.
    /// Stage 4 on-screen joystick/buttons bind to the Gamepad paths used in that asset.
    /// </summary>
    public sealed class InputReader : MonoBehaviour
    {
        public const string AssetPath = "Input/SinjarControls";

        public Vector2 Move { get; private set; }
        public Vector2 Look { get; private set; }
        public bool SprintHeld { get; private set; }

        public event Action JumpPressed;
        public event Action InteractPressed;
        public event Action SwitchCharacterPressed;
        public event Action PausePressed;

        private InputActionAsset _asset;
        private InputActionMap _gameplay;
        private InputAction _move, _look, _sprint, _jump, _interact, _switch, _pause;

        public bool GameplayEnabled => _gameplay != null && _gameplay.enabled;

        private void Awake()
        {
            var source = Resources.Load<InputActionAsset>(AssetPath);
            if (source == null)
            {
                Debug.LogError($"[Input] Missing Resources/{AssetPath}.inputactions");
                enabled = false;
                return;
            }
            // Clone so runtime rebinding never modifies the project asset.
            _asset = Instantiate(source);
            _gameplay = _asset.FindActionMap("Gameplay", throwIfNotFound: true);

            _move = _gameplay.FindAction("Move", true);
            _look = _gameplay.FindAction("Look", true);
            _sprint = _gameplay.FindAction("Sprint", true);
            _jump = _gameplay.FindAction("Jump", true);
            _interact = _gameplay.FindAction("Interact", true);
            _switch = _gameplay.FindAction("SwitchCharacter", true);
            _pause = _gameplay.FindAction("Pause", true);

            _jump.performed += OnJump;
            _interact.performed += OnInteract;
            _switch.performed += OnSwitch;
            _pause.performed += OnPause;
        }

        private void OnEnable() => _gameplay?.Enable();
        private void OnDisable() => _gameplay?.Disable();

        private void OnDestroy()
        {
            if (_jump != null) _jump.performed -= OnJump;
            if (_interact != null) _interact.performed -= OnInteract;
            if (_switch != null) _switch.performed -= OnSwitch;
            if (_pause != null) _pause.performed -= OnPause;
            if (_asset != null) Destroy(_asset);
        }

        private void Update()
        {
            if (_gameplay == null) return;
            Move = Vector2.ClampMagnitude(_move.ReadValue<Vector2>(), 1f);
            Look = _look.ReadValue<Vector2>();
            SprintHeld = _sprint.IsPressed();
        }

        /// <summary>Disable during cutscenes, dialogue choices and menus.</summary>
        public void SetGameplayEnabled(bool value)
        {
            if (_gameplay == null) return;
            if (value) _gameplay.Enable(); else _gameplay.Disable();
            if (!value) { Move = Vector2.zero; Look = Vector2.zero; SprintHeld = false; }
        }

        private void OnJump(InputAction.CallbackContext _) => JumpPressed?.Invoke();
        private void OnInteract(InputAction.CallbackContext _) => InteractPressed?.Invoke();
        private void OnSwitch(InputAction.CallbackContext _) => SwitchCharacterPressed?.Invoke();
        private void OnPause(InputAction.CallbackContext _) => PausePressed?.Invoke();
    }
}
