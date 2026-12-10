using System;
using Sinjar.Core.Characters;
using Sinjar.Core.Events;
using Sinjar.Core.Save;
using Sinjar.Runtime.Bootstrap;
using Sinjar.Runtime.CameraSystem;
using UnityEngine;

namespace Sinjar.Runtime.Characters
{
    /// <summary>
    /// Owns both heroes. Turns the "switch" button into: rules check (PartyState) → the new hero
    /// becomes player-controlled, the other becomes the companion → camera glides over →
    /// ActiveCharacterChangedEvent for UI, audio and missions.
    /// </summary>
    public sealed class PartyController : MonoBehaviour
    {
        [SerializeField] private PlayableCharacter saeed;
        [SerializeField] private PlayableCharacter matou;
        [SerializeField] private ThirdPersonCameraRig cameraRig;
        [SerializeField] private CharacterId startingCharacter = CharacterId.Saeed;
        [SerializeField] private float switchCooldownSeconds = 0.5f;

        public PartyState State { get; private set; }
        public PlayableCharacter Active => Get(State.Active);
        public PlayableCharacter Companion => Get(State.Inactive);

        public event Action<SwitchResult> SwitchAttempted;

        public void Configure(PlayableCharacter saeedCharacter, PlayableCharacter matouCharacter, ThirdPersonCameraRig rig)
        {
            saeed = saeedCharacter;
            matou = matouCharacter;
            cameraRig = rig;
        }

        public PlayableCharacter Get(CharacterId id) => id == CharacterId.Saeed ? saeed : matou;

        private void Awake()
        {
            State = new PartyState(startingCharacter, switchCooldownSeconds);
        }

        private void Start()
        {
            if (saeed == null || matou == null || cameraRig == null)
            {
                Debug.LogError("[Party] Saeed, Matou and the camera rig must be assigned.");
                enabled = false;
                return;
            }
            RestoreFromSession();
            ApplyControl(blendCamera: false);
        }

        private void OnEnable()
        {
            if (GameServices.IsReady) GameServices.Input.SwitchCharacterPressed += OnSwitchPressed;
        }

        private void OnDisable()
        {
            if (GameServices.IsReady) GameServices.Input.SwitchCharacterPressed -= OnSwitchPressed;
        }

        private void OnSwitchPressed() => RequestSwitch();

        /// <summary>Also called by the on-screen switch button.</summary>
        public SwitchResult RequestSwitch()
        {
            var previous = State.Active;
            var result = State.TrySwitch(Time.time);
            if (result == SwitchResult.Switched)
            {
                ApplyControl(blendCamera: true);
                GameServices.Events?.Publish(new ActiveCharacterChangedEvent(previous, State.Active));
            }
            SwitchAttempted?.Invoke(result);
            return result;
        }

        private void ApplyControl(bool blendCamera)
        {
            var active = Active;
            active.SetPlayerControlled(cameraRig);
            Companion.SetCompanion(active);
            cameraRig.SetTarget(active.transform, active.HeightMeters, blendCamera);
        }

        /// <summary>Writes both heroes' positions and the active hero into save data.</summary>
        public void WriteTo(SaveData data)
        {
            data.activeCharacter = State.Active.ToString();
            Write(saeed, data.saeed);
            Write(matou, data.matou);
        }

        private static void Write(PlayableCharacter c, CharacterSaveState s)
        {
            var p = c.transform.position;
            s.posX = p.x; s.posY = p.y; s.posZ = p.z;
            s.rotationY = c.transform.eulerAngles.y;
        }

        private void RestoreFromSession()
        {
            var data = GameSession.Current;
            if (data == null || !GameSession.RestorePositions) return;
            if (Enum.TryParse(data.activeCharacter, out CharacterId id)) State.ForceActive(id);
            Place(saeed, data.saeed);
            Place(matou, data.matou);
            GameSession.RestorePositions = false;
        }

        private static void Place(PlayableCharacter c, CharacterSaveState s) =>
            c.Place(new Vector3(s.posX, s.posY, s.posZ), s.rotationY);
    }
}
