using System;
using System.Collections.Generic;

namespace Sinjar.Core.Characters
{
    public enum CharacterId
    {
        Saeed = 0,
        Matou = 1
    }

    /// <summary>
    /// Fixed facts about each hero, taken from the official model sheets
    /// (Docs/References/Characters). Visual production must match these.
    /// </summary>
    public sealed class CharacterDefinition
    {
        public CharacterId Id { get; }
        public string NameKey { get; }
        public int Age { get; }
        public int HeightCm { get; }

        public CharacterDefinition(CharacterId id, string nameKey, int age, int heightCm)
        {
            Id = id;
            NameKey = nameKey;
            Age = age;
            HeightCm = heightCm;
        }

        /// <summary>Height in Unity units (1 unit = 1 metre).</summary>
        public float HeightMeters => HeightCm / 100f;
    }

    public static class CharacterDefinitions
    {
        public static readonly CharacterDefinition Saeed =
            new CharacterDefinition(CharacterId.Saeed, "character.saeed.name", age: 13, heightCm: 142);

        public static readonly CharacterDefinition Matou =
            new CharacterDefinition(CharacterId.Matou, "character.matou.name", age: 15, heightCm: 156);

        public static IReadOnlyList<CharacterDefinition> All { get; } = new[] { Saeed, Matou };

        public static CharacterDefinition Get(CharacterId id)
        {
            switch (id)
            {
                case CharacterId.Saeed: return Saeed;
                case CharacterId.Matou: return Matou;
                default: throw new ArgumentOutOfRangeException(nameof(id), id, null);
            }
        }

        public static CharacterId Other(CharacterId id) =>
            id == CharacterId.Saeed ? CharacterId.Matou : CharacterId.Saeed;
    }
}
