using Sinjar.Core.Characters;
using Sinjar.Core.Localization;

namespace Sinjar.Core.Events
{
    // Shared event payloads. Later stages add mission/dialogue/inventory events here.

    public readonly struct LanguageChangedEvent
    {
        public readonly Language Language;
        public LanguageChangedEvent(Language language) { Language = language; }
    }

    public readonly struct ActiveCharacterChangedEvent
    {
        public readonly CharacterId Previous;
        public readonly CharacterId Current;
        public ActiveCharacterChangedEvent(CharacterId previous, CharacterId current)
        {
            Previous = previous;
            Current = current;
        }
    }

    public readonly struct SceneLoadStartedEvent
    {
        public readonly string SceneId;
        public SceneLoadStartedEvent(string sceneId) { SceneId = sceneId; }
    }

    public readonly struct SceneLoadCompletedEvent
    {
        public readonly string SceneId;
        public SceneLoadCompletedEvent(string sceneId) { SceneId = sceneId; }
    }

    public readonly struct GameSavedEvent
    {
        public readonly int Slot;
        public GameSavedEvent(int slot) { Slot = slot; }
    }

    public readonly struct GameLoadedEvent
    {
        public readonly int Slot;
        public GameLoadedEvent(int slot) { Slot = slot; }
    }
}
