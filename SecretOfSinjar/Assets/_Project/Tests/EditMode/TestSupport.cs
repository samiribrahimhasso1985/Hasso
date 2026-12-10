using System;
using System.IO;
using Sinjar.Core.Save;

namespace Sinjar.Tests
{
    /// <summary>
    /// Same JSON behaviour in both test hosts: Unity's JsonUtility inside the editor,
    /// System.Text.Json (fields included) under `dotnet test`.
    /// </summary>
    public sealed class TestJsonSerializer : ISaveSerializer
    {
#if UNITY_5_3_OR_NEWER
        public string Serialize<T>(T value) => UnityEngine.JsonUtility.ToJson(value);
        public T Deserialize<T>(string json) => UnityEngine.JsonUtility.FromJson<T>(json);
#else
        private static readonly System.Text.Json.JsonSerializerOptions Options =
            new System.Text.Json.JsonSerializerOptions { IncludeFields = true };
        public string Serialize<T>(T value) => System.Text.Json.JsonSerializer.Serialize(value, Options);
        public T Deserialize<T>(string json) => System.Text.Json.JsonSerializer.Deserialize<T>(json, Options);
#endif
    }

    public static class ProjectPaths
    {
        /// <summary>Finds a path relative to the Unity project root by walking up from the working directory.</summary>
        public static string Find(string relative)
        {
            var dir = new DirectoryInfo(Directory.GetCurrentDirectory());
            while (dir != null)
            {
                var candidate = Path.Combine(dir.FullName, relative);
                if (Directory.Exists(candidate) || File.Exists(candidate)) return candidate;
                dir = dir.Parent;
            }
            throw new DirectoryNotFoundException("Could not locate " + relative + " from " + Directory.GetCurrentDirectory());
        }
    }
}
