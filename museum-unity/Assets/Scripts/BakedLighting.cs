using System.Linq;
using UnityEngine;

/// <summary>
/// Luz cozida de um módulo (sala inicial, variante de corredor ou de sala), gravada no prefab pelo MuseumSetup.Bake.
/// Os módulos são instanciados em runtime, por isso o Unity não lhes liga os lightmaps sozinho: Apply() põe os mapas
/// (iguais em todos os módulos: foram cozidos juntos) e o índice/escala de cada renderer.
/// </summary>
public class BakedLighting : MonoBehaviour
{
    public Texture2D[] lightmaps;
    public Renderer[] renderers;
    public int[] indices;
    public Vector4[] scaleOffsets;

    void Awake() => Apply();

    public void Apply()
    {
        if (lightmaps == null || lightmaps.Length == 0) return;
        var current = LightmapSettings.lightmaps;
        if (current.Length != lightmaps.Length || current.Where((d, i) => d.lightmapColor != lightmaps[i]).Any())
        {
            LightmapSettings.lightmapsMode = LightmapsMode.NonDirectional;
            LightmapSettings.lightmaps = lightmaps.Select(t => new LightmapData { lightmapColor = t }).ToArray();
        }
        for (int i = 0; i < renderers.Length; i++)
        {
            if (renderers[i] == null) continue;
            renderers[i].lightmapIndex = indices[i];
            renderers[i].lightmapScaleOffset = scaleOffsets[i];
        }
    }
}
