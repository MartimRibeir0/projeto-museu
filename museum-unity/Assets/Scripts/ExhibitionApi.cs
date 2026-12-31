using System;
using System.Collections;
using System.Collections.Generic;
using System.Linq;
using UnityEngine;
using UnityEngine.Networking;

/// <summary>
/// Exposições vindas do backend (T059/T060, contrato v1 §5): a app passa só os ids e o apiBaseUrl
/// (extras "exhibitionIds" e "apiBaseUrl"); o resto pede-se aqui. Cada exposição vira uma coleção do museu,
/// com as fotografias pela ordem de "position" e o URL de cada original (descarregado sala a sala pelo MuseumBuilder).
/// </summary>
public static class ExhibitionApi
{
    const int TimeoutSeconds = 4;  // servidor inacessível não pode deixar o museu vazio muito tempo: só se monta depois

    [Serializable] class ExhibitionPhoto { public string photoId; public int position; }
    [Serializable] class Exhibition { public string id, name, description; public ExhibitionPhoto[] photos; }
    [Serializable] class LabelOut { public string name; public bool confirmed; }
    [Serializable] class PhotoOut { public string id, title, description, memory; public LabelOut[] labels; }
    [Serializable] class PhotoList { public PhotoOut[] items; }

    /// <summary>Ids e endereço passados pela app; vazio no Editor ou se a app abriu só coleções do APK.</summary>
    public static (string api, string[] ids) FromIntent()
    {
#if UNITY_ANDROID && !UNITY_EDITOR
        using var player = new AndroidJavaClass("com.unity3d.player.UnityPlayer");
        using var activity = player.GetStatic<AndroidJavaObject>("currentActivity");
        using var intent = activity.Call<AndroidJavaObject>("getIntent");
        if (intent == null) return (null, new string[0]);
        string api = intent.Call<string>("getStringExtra", "apiBaseUrl");
        // "exhibitionIds" é o nome do contrato v1 (MuseumLaunchContext da app); "exhibitions" fica pelas versões antigas.
        string key = intent.Call<bool>("hasExtra", "exhibitionIds") ? "exhibitionIds" : "exhibitions";
        string[] ids = intent.Call<bool>("hasExtra", key) ? intent.Call<string[]>("getStringArrayExtra", key) : null;
        // A app também lá põe os ids das coleções do APK (ex.: "fotos_atoa"); essas não existem no servidor.
        return (api, (ids ?? new string[0]).Where(id => Guid.TryParse(id, out _)).ToArray());
#else
        return (null, new string[0]);
#endif
    }

    /// <summary>Junta a <paramref name="into"/> uma coleção por exposição (as que falham ou estão vazias ficam de fora).</summary>
    public static IEnumerator Load(string api, IEnumerable<string> ids, List<MuseumBuilder.Coll> into)
    {
        api = api.TrimEnd('/');
        foreach (var id in ids)
        {
            string exJson = null, photosJson = null;
            yield return Get($"{api}/exhibitions/{Uri.EscapeDataString(id)}", t => exJson = t);
            yield return Get($"{api}/photos?exhibitionId={Uri.EscapeDataString(id)}", t => photosJson = t);
            var c = ToColl(api, exJson, photosJson);
            if (c != null) into.Add(c);
        }
    }

    /// <summary>Exposição + fotografias (JSON da API) para uma coleção; null se faltar algo ou não tiver fotografias.</summary>
    public static MuseumBuilder.Coll ToColl(string api, string exJson, string photosJson)
    {
        if (exJson == null || photosJson == null) return null;
        api = api.TrimEnd('/');
        var ex = JsonUtility.FromJson<Exhibition>(exJson);
        var byId = (JsonUtility.FromJson<PhotoList>($"{{\"items\":{photosJson}}}").items ?? new PhotoOut[0]).ToDictionary(p => p.id);
        var photos = (ex.photos ?? new ExhibitionPhoto[0]).OrderBy(p => p.position)
            .Where(p => byId.ContainsKey(p.photoId)).Select(p => byId[p.photoId]).ToArray();
        if (photos.Length == 0) return null;
        return new MuseumBuilder.Coll
        {
            id = ex.id,
            title = ex.name,
            files = photos.Select(p => p.id).ToArray(),
            urls = photos.Select(p => $"{api}/photos/{p.id}/file").ToArray(),
            titles = photos.Select(p => string.IsNullOrWhiteSpace(p.title) ? null : p.title).ToArray(),
            texts = photos.Select(Text).ToArray(),
        };
    }

    static string Text(PhotoOut p)
    {
        var parts = new List<string>();
        if (!string.IsNullOrWhiteSpace(p.description)) parts.Add(p.description.Trim());
        if (!string.IsNullOrWhiteSpace(p.memory)) parts.Add($"“{p.memory.Trim()}”");
        var labels = (p.labels ?? new LabelOut[0]).Where(l => l.confirmed).Select(l => l.name).ToArray();
        if (labels.Length > 0) parts.Add(string.Join(" · ", labels));
        return parts.Count > 0 ? string.Join("\n\n", parts) : null;
    }

    /// <summary>Junta a sessão da app (contrato v1 §5): sem ela a API responde 401 às fichas e às imagens.</summary>
    public static void Authorize(UnityWebRequest req)
    {
        string token = DeviceApi.ResolveApiContext().sessionToken;
        if (token != null) req.SetRequestHeader("Authorization", $"Bearer {token}");
    }

    static IEnumerator Get(string url, Action<string> done)
    {
        using var req = UnityWebRequest.Get(url);
        req.timeout = TimeoutSeconds;
        Authorize(req);
        yield return req.SendWebRequest();
        if (req.result == UnityWebRequest.Result.Success) done(req.downloadHandler.text);
        else Debug.LogWarning($"[ExhibitionApi] {url}: {req.error}");
    }
}
