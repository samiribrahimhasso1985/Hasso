using System.IO;
using Sinjar.Core.Save;
using UnityEngine;

namespace Sinjar.Runtime.Save
{
    /// <summary>JsonUtility-backed serializer (no reflection-heavy libraries, IL2CPP safe).</summary>
    public sealed class UnityJsonSerializer : ISaveSerializer
    {
        public string Serialize<T>(T value) => JsonUtility.ToJson(value);
        public T Deserialize<T>(string json) => JsonUtility.FromJson<T>(json);
    }

    /// <summary>
    /// Files under Application.persistentDataPath/saves. Writes go to a temp file first and are
    /// then swapped in, so a crash or battery death during saving cannot destroy the old save.
    /// </summary>
    public sealed class FileSaveStorage : ISaveStorage
    {
        private readonly string _root;

        public FileSaveStorage(string root = null)
        {
            _root = root ?? Path.Combine(Application.persistentDataPath, "saves");
            Directory.CreateDirectory(_root);
        }

        public string RootPath => _root;

        private string PathOf(string name) => Path.Combine(_root, name);

        public bool Exists(string name) => File.Exists(PathOf(name));

        public string Read(string name) => File.Exists(PathOf(name)) ? File.ReadAllText(PathOf(name)) : null;

        public void Write(string name, string contents)
        {
            var target = PathOf(name);
            var temp = target + ".tmp";
            File.WriteAllText(temp, contents);
            if (File.Exists(target))
            {
                File.Replace(temp, target, null);
            }
            else
            {
                File.Move(temp, target);
            }
        }

        public void Delete(string name)
        {
            var path = PathOf(name);
            if (File.Exists(path)) File.Delete(path);
        }
    }
}
