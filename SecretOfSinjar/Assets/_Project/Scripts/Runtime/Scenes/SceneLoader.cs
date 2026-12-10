using System;
using System.Collections;
using Sinjar.Core.Events;
using Sinjar.Runtime.Bootstrap;
using UnityEngine;
using UnityEngine.SceneManagement;

namespace Sinjar.Runtime.Scenes
{
    /// <summary>
    /// Asynchronous scene switching with progress reporting. One load at a time.
    /// Later chapters stream sub-areas additively (LoadAdditive / Unload).
    /// </summary>
    public sealed class SceneLoader : MonoBehaviour
    {
        public bool IsLoading { get; private set; }
        public float Progress { get; private set; }
        public string CurrentScene => SceneManager.GetActiveScene().name;

        public event Action<float> ProgressChanged;

        public bool Load(string sceneId, Action onComplete = null)
        {
            if (IsLoading)
            {
                Debug.LogWarning($"[SceneLoader] Ignored load of '{sceneId}': another load is running.");
                return false;
            }
            if (!Application.CanStreamedLevelBeLoaded(sceneId))
            {
                Debug.LogError($"[SceneLoader] Scene '{sceneId}' is not in Build Settings. Run Sinjar > Setup.");
                return false;
            }
            StartCoroutine(LoadRoutine(sceneId, LoadSceneMode.Single, onComplete));
            return true;
        }

        public bool LoadAdditive(string sceneId, Action onComplete = null)
        {
            if (IsLoading || !Application.CanStreamedLevelBeLoaded(sceneId)) return false;
            StartCoroutine(LoadRoutine(sceneId, LoadSceneMode.Additive, onComplete));
            return true;
        }

        public void Unload(string sceneId)
        {
            var scene = SceneManager.GetSceneByName(sceneId);
            if (scene.isLoaded) SceneManager.UnloadSceneAsync(scene);
        }

        private IEnumerator LoadRoutine(string sceneId, LoadSceneMode mode, Action onComplete)
        {
            IsLoading = true;
            SetProgress(0f);
            GameServices.Events?.Publish(new SceneLoadStartedEvent(sceneId));

            var op = SceneManager.LoadSceneAsync(sceneId, mode);
            while (!op.isDone)
            {
                // Unity reports 0..0.9 while loading, then jumps to done.
                SetProgress(Mathf.Clamp01(op.progress / 0.9f));
                yield return null;
            }

            if (mode == LoadSceneMode.Single)
            {
                // Free memory from the previous area — important on low-RAM Android devices.
                yield return Resources.UnloadUnusedAssets();
                GC.Collect();
            }

            SetProgress(1f);
            IsLoading = false;
            GameServices.Events?.Publish(new SceneLoadCompletedEvent(sceneId));
            onComplete?.Invoke();
        }

        private void SetProgress(float value)
        {
            Progress = value;
            ProgressChanged?.Invoke(value);
        }
    }
}
