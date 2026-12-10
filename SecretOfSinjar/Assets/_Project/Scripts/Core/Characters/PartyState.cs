using System;
using System.Collections.Generic;

namespace Sinjar.Core.Characters
{
    public enum SwitchResult
    {
        Switched,
        Blocked,     // story/cutscene/puzzle temporarily forbids switching
        OnCooldown   // pressed again too quickly
    }

    /// <summary>
    /// Rules for which hero the player controls. Engine-independent so it can be unit tested.
    /// Anything may block switching (a cutscene, a dialogue, a one-hero puzzle) by adding a
    /// named blocker; switching is allowed again when every blocker is removed.
    /// </summary>
    public sealed class PartyState
    {
        private readonly HashSet<string> _blockers = new HashSet<string>(StringComparer.Ordinal);
        private float _lastSwitchTime = float.NegativeInfinity;

        public CharacterId Active { get; private set; }
        public CharacterId Inactive => CharacterDefinitions.Other(Active);
        public float CooldownSeconds { get; }

        public bool IsBlocked => _blockers.Count > 0;
        public IReadOnlyCollection<string> Blockers => _blockers;

        /// <summary>(previous, current)</summary>
        public event Action<CharacterId, CharacterId> Switched;

        public PartyState(CharacterId initial = CharacterId.Saeed, float cooldownSeconds = 0.5f)
        {
            if (cooldownSeconds < 0f) throw new ArgumentOutOfRangeException(nameof(cooldownSeconds));
            Active = initial;
            CooldownSeconds = cooldownSeconds;
        }

        public void Block(string reason)
        {
            if (string.IsNullOrEmpty(reason)) throw new ArgumentException("A blocker needs a name", nameof(reason));
            _blockers.Add(reason);
        }

        public void Unblock(string reason)
        {
            if (reason != null) _blockers.Remove(reason);
        }

        public bool CanSwitch(float now) => !IsBlocked && now - _lastSwitchTime >= CooldownSeconds;

        public SwitchResult TrySwitch(float now)
        {
            if (IsBlocked) return SwitchResult.Blocked;
            if (now - _lastSwitchTime < CooldownSeconds) return SwitchResult.OnCooldown;

            var previous = Active;
            Active = Inactive;
            _lastSwitchTime = now;
            Switched?.Invoke(previous, Active);
            return SwitchResult.Switched;
        }

        /// <summary>Set the hero directly (loading a save, story beats). Ignores blockers and cooldown.</summary>
        public void ForceActive(CharacterId id)
        {
            if (id == Active) return;
            var previous = Active;
            Active = id;
            Switched?.Invoke(previous, Active);
        }
    }
}
