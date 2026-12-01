using System;
using System.Collections.Generic;
using UnityEditor;
using UnityEditor.AssetImporters;
using UnityEngine;

/// <summary>
/// Definições de import dos FBX do Blender (Assets/Models/Museum), cópia das propriedades personalizadas e aspeto
/// final dos materiais (Standard: cor, textura, normal map, brilho, metal, emissão), escolhido pelo nome do material
/// do Blender. O Blender só leva cor e textura base; o resto do aspeto define-se aqui, num sítio só.
/// </summary>
class MuseumModelPostprocessor : AssetPostprocessor
{
    const string Folder = "Assets/Models/Museum/";
    const string Tex = Folder + "textures/";

    // nome do material -> (cor, textura, normal map, smoothness, metallic, emissão)
    static readonly Dictionary<string, (Color color, string tex, string normal, float gloss, float metal, Color emit)> Looks = new()
    {
        ["Wall"] = (new Color(1f, 0.98f, 0.94f), "T_Wall", "T_Wall_N", 0.15f, 0f, Color.black),
        ["GalleryWall"] = (new Color(0.16f, 0.27f, 0.29f), "T_Wall", "T_Wall_N", 0.12f, 0f, Color.black),  // o MuseumBuilder tinge por coleção
        ["Wainscot"] = (new Color(0.19f, 0.24f, 0.23f), null, null, 0.55f, 0f, Color.black),
        ["Moulding"] = (new Color(0.94f, 0.93f, 0.9f), null, null, 0.35f, 0f, Color.black),
        ["Trim"] = (new Color(0.2f, 0.12f, 0.07f), null, null, 0.6f, 0f, Color.black),
        ["Parquet"] = (Color.white, "T_Parquet", "T_Parquet_N", 0.6f, 0f, Color.black),
        ["Marble"] = (Color.white, "T_Marble", "T_Marble_N", 0.85f, 0f, Color.black),
        ["Stone"] = (Color.white, "T_Stone", null, 0.6f, 0f, Color.black),
        ["Ceiling"] = (new Color(0.95f, 0.95f, 0.95f), null, null, 0.05f, 0f, Color.black),
        ["FrameWood"] = (new Color(0.07f, 0.05f, 0.04f), null, null, 0.7f, 0f, Color.black),
        ["Gold"] = (new Color(1f, 0.77f, 0.36f), null, null, 0.75f, 1f, Color.black),
        ["Passepartout"] = (new Color(0.96f, 0.95f, 0.92f), null, null, 0.05f, 0f, Color.black),
        ["PhotoPlaceholder"] = (new Color(0.55f, 0.6f, 0.65f), null, null, 0.2f, 0f, Color.black),
        ["Runner"] = (new Color(0.36f, 0.05f, 0.07f), null, null, 0.1f, 0f, Color.black),
        ["RunnerBorder"] = (new Color(0.78f, 0.6f, 0.3f), null, null, 0.4f, 0.3f, Color.black),
        ["LampEmit"] = (new Color(1f, 0.95f, 0.82f), null, null, 0.3f, 0f, new Color(1f, 0.95f, 0.82f) * 1.6f),
        ["Laylight"] = (new Color(1f, 0.97f, 0.9f), null, null, 0.2f, 0f, new Color(1f, 0.97f, 0.9f) * 0.7f),
        ["TrackMetal"] = (new Color(0.04f, 0.04f, 0.045f), null, null, 0.65f, 0.8f, Color.black),
        ["Steel"] = (new Color(0.75f, 0.75f, 0.77f), null, null, 0.7f, 1f, Color.black),
        ["Leather"] = (new Color(0.32f, 0.13f, 0.08f), null, null, 0.45f, 0f, Color.black),
        ["Bronze"] = (new Color(0.55f, 0.36f, 0.2f), null, null, 0.65f, 0.85f, Color.black),
        ["Plaque"] = (new Color(0.93f, 0.91f, 0.86f), null, null, 0.3f, 0f, Color.black),
        ["Pot"] = (new Color(0.06f, 0.06f, 0.07f), null, null, 0.8f, 0f, Color.black),
        ["Plant"] = (new Color(0.12f, 0.3f, 0.12f), null, null, 0.2f, 0f, Color.black),
    };

    public override int GetPostprocessOrder() => 100;  // depois do import de materiais do próprio Unity

    void OnPreprocessModel()
    {
        if (!assetPath.StartsWith(Folder)) return;
        var mi = (ModelImporter)assetImporter;
        mi.bakeAxisConversion = true;   // o Blender exporta sem bake_space_transform (estragava objetos aninhados)
        mi.preserveHierarchy = true;    // raiz = ficheiro, mesmo com um só objeto: estrutura previsível para o setup
        mi.generateSecondaryUV = true;  // UV2 para os lightmaps (MuseumSetup.Bake)
        mi.secondaryUVHardAngle = 80f;
        mi.secondaryUVPackMargin = 8f;
        mi.importCameras = false;
        mi.importLights = false;
        mi.importAnimation = false;
        mi.animationType = ModelImporterAnimationType.None;
        mi.materialImportMode = ModelImporterMaterialImportMode.ImportViaMaterialDescription;
        // A moldura-molde é esticada em tempo real (MuseumBuilder.Resize lê os vértices): no telemóvel isso exige
        // Read/Write; no Editor funciona sempre, por isso sem isto só falhava no Android.
        mi.isReadable = assetPath.EndsWith("frame_landscape.fbx");
    }

    void OnPreprocessTexture()
    {
        if (!assetPath.StartsWith(Tex)) return;
        var ti = (TextureImporter)assetImporter;
        if (assetPath.EndsWith("_N.png")) ti.textureType = TextureImporterType.NormalMap;
        ti.maxTextureSize = 512;
        ti.anisoLevel = 4;  // chão visto de raspão
        ti.mipmapEnabled = true;
    }

    void OnPreprocessMaterialDescription(MaterialDescription description, Material material, AnimationClip[] clips)
    {
        if (!assetPath.StartsWith(Folder)) return;
        string name = System.Text.RegularExpressions.Regex.Replace(material.name, @"\.\d{3}$", "");
        if (!Looks.TryGetValue(name, out var look)) return;
        material.shader = Shader.Find("Standard");
        material.color = look.color;
        material.mainTexture = Load(look.tex);
        var normal = Load(look.normal);
        material.SetTexture("_BumpMap", normal);
        if (normal != null) material.EnableKeyword("_NORMALMAP");
        material.SetFloat("_Glossiness", look.gloss);
        material.SetFloat("_Metallic", look.metal);
        if (look.emit.maxColorComponent > 0)
        {
            material.EnableKeyword("_EMISSION");
            material.SetColor("_EmissionColor", look.emit);
            material.globalIlluminationFlags = MaterialGlobalIlluminationFlags.None;  // a luz vem das luzes de área
        }
    }

    Texture2D Load(string tex)
    {
        if (tex == null) return null;
        string path = $"{Tex}{tex}.png";
        context.DependsOnSourceAsset(path);
        return AssetDatabase.LoadAssetAtPath<Texture2D>(path);
    }

    void OnPostprocessGameObjectWithUserProperties(GameObject go, string[] names, object[] values)
    {
        if (!assetPath.StartsWith(Folder)) return;
        BlenderProps props = null;
        for (int i = 0; i < names.Length; i++)
        {
            if (names[i] != "device_id" && names[i] != "aspect" && names[i] != "slot" && names[i] != "light") continue;
            props ??= go.AddComponent<BlenderProps>();
            switch (names[i])
            {
                case "device_id": props.deviceId = values[i].ToString(); break;
                case "aspect": props.aspect = Convert.ToSingle(values[i]); break;
                case "slot": props.slot = values[i].ToString(); break;
                case "light": props.lamp = values[i].ToString(); break;
            }
        }
    }
}
