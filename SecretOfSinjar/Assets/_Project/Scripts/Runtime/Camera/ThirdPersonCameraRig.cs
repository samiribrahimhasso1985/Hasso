using Sinjar.Runtime.Bootstrap;
using UnityEngine;

namespace Sinjar.Runtime.CameraSystem
{
    /// <summary>
    /// Gameplay camera: orbits the active hero, driven by touch drag (right side of the screen)
    /// or a gamepad right stick. Pulls in when a wall is between camera and hero, and glides
    /// smoothly to the other hero when the player switches.
    ///
    /// Architecture: gameplay uses this lightweight rig (predictable, cheap on mobile);
    /// story cutscenes use Cinemachine + Timeline (Stage 5) and hand control back to this rig.
    /// </summary>
    [RequireComponent(typeof(Camera))]
    public sealed class ThirdPersonCameraRig : MonoBehaviour
    {
        [Header("Framing (metres)")]
        [SerializeField] private float distance = 3.2f;
        [SerializeField] private float minDistance = 0.6f;
        [SerializeField] private float pivotHeightRatio = 0.85f;   // pivot at ~shoulder/head of the hero
        [SerializeField] private float shoulderOffset = 0.35f;     // slight over-the-shoulder framing

        [Header("Rotation")]
        [SerializeField] private float touchDegreesPerPixel = 0.18f;
        [SerializeField] private float stickDegreesPerSecond = 160f;
        [SerializeField] private float minPitch = -20f;
        [SerializeField] private float maxPitch = 65f;

        [Header("Smoothing")]
        [SerializeField] private float followSmoothTime = 0.08f;
        [SerializeField] private float switchBlendSeconds = 0.6f;

        [Header("Collision")]
        [SerializeField] private float collisionRadius = 0.2f;
        [SerializeField] private LayerMask collisionMask = ~0;

        private Transform _target;
        private float _targetHeight = 1.5f;
        private float _yaw;
        private float _pitch = 15f;
        private Vector3 _pivot;
        private Vector3 _pivotVelocity;
        private float _blendRemaining;
        private float _currentDistance;

        public Transform Target => _target;
        /// <summary>Horizontal camera direction; movement input is interpreted relative to it.</summary>
        public Quaternion YawRotation => Quaternion.Euler(0f, _yaw, 0f);

        /// <summary>Follow a new hero. With blend=false the camera snaps (scene start, loading a save).</summary>
        public void SetTarget(Transform target, float targetHeight, bool blend = true)
        {
            _target = target;
            _targetHeight = Mathf.Max(0.5f, targetHeight);
            if (target == null) return;

            if (!blend || _pivot == Vector3.zero)
            {
                _pivot = DesiredPivot();
                _pivotVelocity = Vector3.zero;
                _yaw = target.eulerAngles.y;
                _blendRemaining = 0f;
                _currentDistance = distance;
                Apply(snap: true);
            }
            else
            {
                _blendRemaining = switchBlendSeconds;
            }
        }

        public void ApplySettings(float sensitivity, bool invertY)
        {
            _sensitivity = Mathf.Clamp(sensitivity, 0.2f, 3f);
            _invertY = invertY;
        }

        private float _sensitivity = 1f;
        private bool _invertY;

        private void Start()
        {
            if (GameServices.IsReady)
                ApplySettings(GameServices.Settings.cameraSensitivity, GameServices.Settings.invertCameraY);
            _currentDistance = distance;
        }

        private void LateUpdate()
        {
            if (_target == null) return;
            ReadInput(Time.unscaledDeltaTime);

            float smooth = followSmoothTime;
            if (_blendRemaining > 0f)
            {
                _blendRemaining -= Time.deltaTime;
                smooth = Mathf.Max(followSmoothTime, switchBlendSeconds * 0.35f);
            }
            _pivot = Vector3.SmoothDamp(_pivot, DesiredPivot(), ref _pivotVelocity, smooth);
            Apply(snap: false);
        }

        private void ReadInput(float dt)
        {
            if (!GameServices.IsReady) return;
            var input = GameServices.Input;
            Vector2 touch = input.ConsumeTouchLook() * (touchDegreesPerPixel * _sensitivity);
            Vector2 stick = input.Look * (stickDegreesPerSecond * _sensitivity * dt);
            Vector2 delta = touch + stick;

            _yaw += delta.x;
            _pitch += _invertY ? delta.y : -delta.y;
            _pitch = Mathf.Clamp(_pitch, minPitch, maxPitch);
        }

        private Vector3 DesiredPivot() => _target.position + Vector3.up * (_targetHeight * pivotHeightRatio);

        private void Apply(bool snap)
        {
            var rotation = Quaternion.Euler(_pitch, _yaw, 0f);
            Vector3 pivot = _pivot + rotation * Vector3.right * shoulderOffset;
            Vector3 back = rotation * Vector3.back;

            // Pull the camera in front of walls/rocks between it and the hero.
            float wanted = distance;
            if (Physics.SphereCast(pivot, collisionRadius, back, out var hit, distance, collisionMask, QueryTriggerInteraction.Ignore)
                && !hit.transform.IsChildOf(_target))
            {
                wanted = Mathf.Max(minDistance, hit.distance);
            }
            // Move in quickly (avoid clipping), ease back out slowly (avoid popping).
            _currentDistance = snap || wanted < _currentDistance
                ? wanted
                : Mathf.Lerp(_currentDistance, wanted, 1f - Mathf.Exp(-4f * Time.unscaledDeltaTime));

            transform.SetPositionAndRotation(pivot + back * _currentDistance, rotation);
        }
    }
}
