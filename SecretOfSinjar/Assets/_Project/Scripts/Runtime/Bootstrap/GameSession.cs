using Sinjar.Core.Save;
using Sinjar.Core.Scenes;
using UnityEngine;

namespace Sinjar.Runtime.Bootstrap
{
    /// <summary>
    /// The play session in progress: which save data is active and how the next scene should
    /// start. New Game and Continue both go through here.
    /// </summary>
    public static class GameSession
    {
        public static SaveData Current { get; private set; }

        /// <summary>True right after Continue: the next scene places the heroes from the save.</summary>
        public static bool RestorePositions { get; set; }

        /// <summary>First playable scene of a new game. Becomes Ch01 in the story stage.</summary>
        public const string FirstScene = SceneIds.Sandbox;

        public static bool HasContinue =>
            GameServices.IsReady && GameServices.Saves.HasSave(SaveService.AutoSaveSlot);

        public static void StartNewGame()
        {
            Current = new SaveData { sceneId = FirstScene };
            RestorePositions = false;
            GameServices.Scenes.Load(FirstScene);
        }

        public static SaveLoadStatus Continue()
        {
            var result = GameServices.Saves.Load(SaveService.AutoSaveSlot);
            if (!result.Success) return result.Status;
            Current = result.Data;
            RestorePositions = true;
            var scene = string.IsNullOrEmpty(Current.sceneId) ? FirstScene : Current.sceneId;
            GameServices.Scenes.Load(scene);
            return result.Status;
        }

        /// <summary>Checkpoint / pause-menu save into the autosave slot.</summary>
        public static void SaveNow(System.Action<SaveData> fill)
        {
            Current ??= new SaveData();
            Current.sceneId = GameServices.Scenes.CurrentScene;
            Current.playTimeSeconds += Time.realtimeSinceStartup - _lastSaveRealtime;
            _lastSaveRealtime = Time.realtimeSinceStartup;
            fill?.Invoke(Current);
            GameServices.Saves.Save(SaveService.AutoSaveSlot, Current);
            GameServices.Events.Publish(new Sinjar.Core.Events.GameSavedEvent(SaveService.AutoSaveSlot));
        }

        private static float _lastSaveRealtime;

        [RuntimeInitializeOnLoadMethod(RuntimeInitializeLoadType.SubsystemRegistration)]
        private static void ResetStatics()
        {
            Current = null;
            RestorePositions = false;
            _lastSaveRealtime = 0f;
        }
    }
}
