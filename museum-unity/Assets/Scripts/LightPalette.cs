using System.Collections.Generic;
using System.Globalization;
using UnityEngine;

/// <summary>Brilho e cor observados da luz; `color` (#RRGGBB) é null quando está em branco (`colorTemperature`, em K).</summary>
public class LightLook
{
    public int brightness;
    public string color;
    public int colorTemperature;

    public Color ToColor()
    {
        if (color != null && ColorUtility.TryParseHtmlString(color, out var c)) return c;
        return Mathf.CorrelatedColorTemperatureToRGB(colorTemperature).gamma;
    }

    public string Describe() => $"{(color ?? $"{colorTemperature} K")} · {brightness} %";
}

/// <summary>
/// Faixas onde se escolhe a cor, o branco ou o brilho apontando para um ponto. As mesmas texturas servem o computador
/// da secretária (3D, também em RV) e o painel 2D.
/// </summary>
public static class LightPalette
{
    public enum Pick { None, Color, White, Brightness }

    public const int MinKelvin = 1700, MaxKelvin = 6500;
    static readonly Dictionary<Pick, Texture2D> textures = new();

    static Color ColorAt(Vector2 uv) => Color.HSVToRGB(Mathf.Clamp01(uv.x), Mathf.Clamp01(1f - uv.y), 1f);
    static int KelvinAt(float u) => Mathf.RoundToInt(Mathf.Lerp(MinKelvin, MaxKelvin, u));
    static int BrightnessAt(float u) => Mathf.RoundToInt(Mathf.Lerp(1f, 100f, u));

    /// <summary>desiredState para o ponto (0-1, origem em baixo à esquerda). Leva sempre on: a lâmpada desligada ignora a cor.</summary>
    public static string DesiredJson(Pick pick, Vector2 uv)
    {
        string value = pick switch
        {
            Pick.Color => $"\"color\":\"#{ColorUtility.ToHtmlStringRGB(ColorAt(uv))}\"",
            Pick.White => $"\"colorTemperature\":{KelvinAt(uv.x).ToString(CultureInfo.InvariantCulture)}",
            _ => $"\"brightness\":{BrightnessAt(uv.x).ToString(CultureInfo.InvariantCulture)}",
        };
        return $"{{\"on\":true,{value}}}";
    }

    public static string Label(Pick pick, Vector2 uv) => pick switch
    {
        Pick.Color => $"Cor #{ColorUtility.ToHtmlStringRGB(ColorAt(uv))}",
        Pick.White => $"Branco {KelvinAt(uv.x)} K",
        _ => $"Brilho {BrightnessAt(uv.x)} %",
    };

    public static Texture2D Texture(Pick pick)
    {
        if (textures.TryGetValue(pick, out var tex) && tex != null) return tex;
        int w = 128, h = pick == Pick.Color ? 48 : 1;
        tex = new Texture2D(w, h, TextureFormat.RGB24, false) { wrapMode = TextureWrapMode.Clamp };
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++)
            {
                var uv = new Vector2(x / (w - 1f), h > 1 ? y / (h - 1f) : 0f);
                tex.SetPixel(x, y, pick == Pick.Color ? ColorAt(uv)
                    : pick == Pick.White ? Mathf.CorrelatedColorTemperatureToRGB(KelvinAt(uv.x)).gamma
                    : Color.Lerp(new Color(0.08f, 0.08f, 0.08f), Color.white, uv.x));
            }
        tex.Apply();
        return textures[pick] = tex;
    }
}
