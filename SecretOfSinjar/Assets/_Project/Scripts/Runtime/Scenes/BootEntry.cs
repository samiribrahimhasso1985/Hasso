using Sinjar.Core.Scenes;
using Sinjar.Runtime.Bootstrap;
using UnityEngine;

namespace Sinjar.Runtime.Scenes
{
    /// <summary>Lives in the Boot scene (build index 0): services are already up, go to the main menu.</summary>
    public sealed class BootEntry : MonoBehaviour
    {
        [SerializeField] private string firstScene = SceneIds.MainMenu;

        private void Start()
        {
            if (!GameServices.IsReady)
            {
                Debug.LogError("[Boot] Services not initialised.");
                return;
            }
            GameServices.Scenes.Load(firstScene);
        }
    }
}
