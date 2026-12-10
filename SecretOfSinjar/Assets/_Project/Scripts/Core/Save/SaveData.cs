using System;
using System.Collections.Generic;

namespace Sinjar.Core.Save
{
    /// <summary>
    /// Everything needed to restore a play session. Public fields + [Serializable]
    /// so it works with Unity's JsonUtility (no dictionaries: use lists of entries).
    /// Bump <see cref="CurrentVersion"/> and add an ISaveMigration when the shape changes.
    /// </summary>
    [Serializable]
    public sealed class SaveData
    {
        public const int CurrentVersion = 1;

        public int version = CurrentVersion;
        public string savedAtUtc = "";
        public float playTimeSeconds;

        // World position
        public string sceneId = "";
        public string checkpointId = "";

        // Heroes
        public string activeCharacter = "Saeed";
        public CharacterSaveState saeed = new CharacterSaveState();
        public CharacterSaveState matou = new CharacterSaveState();

        // Progression (filled by the mission system in Stage 6)
        public List<MissionSaveState> missions = new List<MissionSaveState>();
        public List<string> inventory = new List<string>();
        public List<string> collectedClues = new List<string>();
        public List<FlagEntry> flags = new List<FlagEntry>();

        public bool GetFlag(string key)
        {
            foreach (var f in flags) if (f.key == key) return f.value;
            return false;
        }

        public void SetFlag(string key, bool value)
        {
            foreach (var f in flags)
            {
                if (f.key == key) { f.value = value; return; }
            }
            flags.Add(new FlagEntry { key = key, value = value });
        }
    }

    [Serializable]
    public sealed class CharacterSaveState
    {
        public float posX, posY, posZ;
        public float rotationY;
    }

    [Serializable]
    public sealed class MissionSaveState
    {
        public string missionId = "";
        public string status = "NotStarted"; // NotStarted | Active | Completed
        public List<string> completedObjectives = new List<string>();
    }

    [Serializable]
    public sealed class FlagEntry
    {
        public string key = "";
        public bool value;
    }

    /// <summary>On-disk wrapper: payload JSON + checksum to detect corruption.</summary>
    [Serializable]
    public sealed class SaveEnvelope
    {
        public int formatVersion = 1;
        public string checksum = "";
        public string payload = "";
    }
}
