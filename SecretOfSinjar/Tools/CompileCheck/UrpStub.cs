// Minimal stand-in for URP 17 types used by Sinjar.Editor; members verified against
// Graphics 6000.0/staging UniversalRenderPipelineAsset.cs (Create(ScriptableRendererData rendererData = null)).
namespace UnityEngine.Rendering.Universal
{
    public abstract class ScriptableRendererData : ScriptableObject { }
    public class UniversalRendererData : ScriptableRendererData { }
    public class UniversalRenderPipelineAsset : UnityEngine.Rendering.RenderPipelineAsset
    {
        public static UniversalRenderPipelineAsset Create(ScriptableRendererData rendererData = null) => null;
        public override UnityEngine.Rendering.RenderPipeline CreatePipeline() => null;
    }
}
