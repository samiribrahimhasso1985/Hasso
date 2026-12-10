using UnityEngine;

namespace Sinjar.Runtime.Bootstrap
{
    /// <summary>
    /// Runs automatically before the first scene, whichever scene you press Play in.
    /// Creates the persistent "[Game]" object that hosts all services.
    /// </summary>
    public static class GameBootstrap
    {
        public const string HostName = "[Game]";

        [RuntimeInitializeOnLoadMethod(RuntimeInitializeLoadType.BeforeSceneLoad)]
        private static void Boot()
        {
            if (GameServices.IsReady) return;
            var host = new GameObject(HostName);
            Object.DontDestroyOnLoad(host);
            host.AddComponent<ApplicationLifecycle>();
            GameServices.Initialize(host);
        }
    }

    /// <summary>Saves settings when Android sends the app to the background or closes it.</summary>
    internal sealed class ApplicationLifecycle : MonoBehaviour
    {
        private void OnApplicationPause(bool paused)
        {
            if (paused) GameServices.SaveSettings();
        }

        private void OnApplicationQuit() => GameServices.SaveSettings();
    }
}
