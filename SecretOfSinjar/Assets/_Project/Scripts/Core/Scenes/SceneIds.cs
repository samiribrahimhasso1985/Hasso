namespace Sinjar.Core.Scenes
{
    /// <summary>
    /// Scene names used by the scene loader. Must match the scene files in
    /// Assets/_Project/Scenes and the build settings (created by the setup wizard).
    /// </summary>
    public static class SceneIds
    {
        public const string Boot = "Boot";
        public const string MainMenu = "MainMenu";
        public const string Sandbox = "Sandbox";

        // Planned (later stages): chapter scenes, e.g. "Ch01_Village", "Ch05_Mountain".

        public static readonly string[] BuildOrder = { Boot, MainMenu, Sandbox };
    }
}
