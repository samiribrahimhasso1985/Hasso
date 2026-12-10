using System.Collections.Generic;

namespace Sinjar.Core.Save
{
    /// <summary>Raw text storage (files on device, memory in tests).</summary>
    public interface ISaveStorage
    {
        bool Exists(string name);
        string Read(string name);
        /// <summary>Must be atomic: a crash mid-write must never leave a half file.</summary>
        void Write(string name, string contents);
        void Delete(string name);
    }

    /// <summary>Object &lt;-&gt; JSON. Unity uses JsonUtility; tests use System.Text.Json.</summary>
    public interface ISaveSerializer
    {
        string Serialize<T>(T value);
        T Deserialize<T>(string json);
    }

    /// <summary>Upgrades save data from <see cref="FromVersion"/> to FromVersion + 1.</summary>
    public interface ISaveMigration
    {
        int FromVersion { get; }
        void Apply(SaveData data);
    }

    public sealed class MemorySaveStorage : ISaveStorage
    {
        public readonly Dictionary<string, string> Files = new Dictionary<string, string>();
        public bool Exists(string name) => Files.ContainsKey(name);
        public string Read(string name) => Files.TryGetValue(name, out var s) ? s : null;
        public void Write(string name, string contents) => Files[name] = contents;
        public void Delete(string name) => Files.Remove(name);
    }
}
