using Sinjar.Core.Characters;
using Sinjar.Runtime.Bootstrap;
using Sinjar.Runtime.CameraSystem;
using UnityEngine;

namespace Sinjar.Runtime.Characters
{
    public enum ControlMode
    {
        Player,     // driven by touch joystick
        Companion,  // follows the active hero
        Scripted    // cutscenes / story actions (Stage 5)
    }

    /// <summary>
    /// One hero (Saeed or Matou). Owns movement; who decides the movement depends on <see cref="Mode"/>.
    /// The visual model (Stage 2) is a child object; this component only needs the root transform,
    /// so the final art can be dropped in without changing gameplay code.
    ///
    /// Stage 4 extends this with jumping, climbing, NavMesh-based companion pathing, animation
    /// parameters and the separation-recovery rules from the gameplay-ai skill.
    /// </summary>
    [RequireComponent(typeof(CharacterController))]
    public sealed class PlayableCharacter : MonoBehaviour
    {
        [SerializeField] private CharacterId id = CharacterId.Saeed;

        [Header("Movement (m/s) — child walking/running speeds")]
        [SerializeField] private float walkSpeed = 1.4f;
        [SerializeField] private float runSpeed = 3.6f;
        [SerializeField] private float turnDegreesPerSecond = 720f;
        [SerializeField] private float gravity = -20f;

        [Header("Companion")]
        [SerializeField] private float followStopDistance = 1.6f;
        [SerializeField] private float followRunDistance = 5f;

        private CharacterController _controller;
        private ThirdPersonCameraRig _camera;
        private PlayableCharacter _leader;
        private float _verticalSpeed;

        public CharacterId Id => id;
        public ControlMode Mode { get; private set; } = ControlMode.Companion;
        public float HeightMeters => CharacterDefinitions.Get(id).HeightMeters;
        public Vector3 Velocity { get; private set; }

        public void Configure(CharacterId characterId)
        {
            id = characterId;
            SetupController();
        }

        private void Awake() => SetupController();

        private void SetupController()
        {
            _controller = GetComponent<CharacterController>();
            float h = HeightMeters;
            _controller.height = h;
            _controller.radius = Mathf.Clamp(h * 0.16f, 0.18f, 0.3f);
            _controller.center = new Vector3(0f, h / 2f, 0f);
            _controller.stepOffset = Mathf.Min(0.3f, h * 0.2f);
            _controller.slopeLimit = 45f;
            _controller.skinWidth = 0.03f;
        }

        public void SetPlayerControlled(ThirdPersonCameraRig cameraRig)
        {
            Mode = ControlMode.Player;
            _camera = cameraRig;
            _leader = null;
        }

        public void SetCompanion(PlayableCharacter leader)
        {
            Mode = ControlMode.Companion;
            _leader = leader;
        }

        public void SetScripted() => Mode = ControlMode.Scripted;

        /// <summary>Teleport safely (loading a save, checkpoints). CharacterController must be disabled to move.</summary>
        public void Place(Vector3 position, float yawDegrees)
        {
            _controller.enabled = false;
            transform.SetPositionAndRotation(position, Quaternion.Euler(0f, yawDegrees, 0f));
            _controller.enabled = true;
            _verticalSpeed = 0f;
        }

        private void Update()
        {
            Vector3 planar = Vector3.zero;
            switch (Mode)
            {
                case ControlMode.Player: planar = PlayerVelocity(); break;
                case ControlMode.Companion: planar = CompanionVelocity(); break;
            }

            if (_controller.isGrounded && _verticalSpeed < 0f) _verticalSpeed = -2f;
            _verticalSpeed += gravity * Time.deltaTime;

            Vector3 motion = planar + Vector3.up * _verticalSpeed;
            _controller.Move(motion * Time.deltaTime);
            Velocity = planar;

            if (planar.sqrMagnitude > 0.01f)
            {
                var look = Quaternion.LookRotation(planar, Vector3.up);
                transform.rotation = Quaternion.RotateTowards(transform.rotation, look, turnDegreesPerSecond * Time.deltaTime);
            }
        }

        private Vector3 PlayerVelocity()
        {
            if (!GameServices.IsReady || _camera == null) return Vector3.zero;
            var input = GameServices.Input;
            Vector2 stick = input.Move;
            if (stick.sqrMagnitude < 0.0025f) return Vector3.zero;

            Vector3 dir = _camera.YawRotation * new Vector3(stick.x, 0f, stick.y);
            // Analog: a light push walks, pushing the stick to the edge (or Sprint) runs.
            float t = input.SprintHeld ? 1f : Mathf.InverseLerp(0.6f, 0.95f, stick.magnitude);
            float speed = Mathf.Lerp(walkSpeed * stick.magnitude / 0.6f, runSpeed, t);
            return Vector3.ClampMagnitude(dir, 1f) * Mathf.Min(speed, runSpeed);
        }

        private Vector3 CompanionVelocity()
        {
            if (_leader == null) return Vector3.zero;
            Vector3 toLeader = _leader.transform.position - transform.position;
            toLeader.y = 0f;
            float dist = toLeader.magnitude;
            if (dist <= followStopDistance) return Vector3.zero;

            float speed = dist > followRunDistance ? runSpeed : walkSpeed;
            // Slow down while arriving so the companion does not bump into the hero.
            speed *= Mathf.Clamp01((dist - followStopDistance) / 1.0f);
            return toLeader / dist * speed;
        }
    }
}
