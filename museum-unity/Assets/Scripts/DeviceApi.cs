using System;
using System.Collections;
using System.Collections.Generic;
using System.Globalization;
using System.Text;
using UnityEngine;
using UnityEngine.Networking;

/// <summary>
/// Cliente HTTP dos dispositivos IoT (contracts/v1.md §3, T102–T104).
/// O Unity nunca fala MQTT diretamente: lê estado/leituras via API e envia comandos explícitos
/// (desiredState + commandId idempotente), aguardando confirmação física (confirmed/failed/timeout).
/// </summary>
public static class DeviceApi
{
    public const int TimeoutSeconds = 5;
    public const int MinReadingIntervalSeconds = 2;
    public const int MaxReadingIntervalSeconds = 3600;
    public const string DefaultEditorApiBaseUrl = "http://127.0.0.1:8000/api/v1";
    const string PrefApiKey = "museu_api_base_url";

    public class DeviceState
    {
        public string id;
        public string kind;
        public string name;
        public bool online;
        public string lastSeen;
        public bool hasObservedOn;
        public bool observedOn;
        public bool hasReadingInterval;
        public int readingIntervalSeconds;
        public LightLook look;  // null se a luz não tiver brilho/cor

        /// <summary>Estado visual confirmado: apenas true quando há estado observado {"on": true}.</summary>
        public bool IsConfirmedOn => hasObservedOn && observedOn;
    }

    public class ReadingState
    {
        public float value;
        public string unit;
        public string measuredAt;
    }

    public class CommandState
    {
        public string id;
        public string deviceId;
        public string status;
        public bool hasDesiredOn;
        public bool desiredOn;
        public bool hasObservedOn;
        public bool observedOn;
        public bool hasDesiredInterval;
        public int desiredIntervalSeconds;
        public bool hasObservedInterval;
        public int observedIntervalSeconds;
        public LightLook observedLook;
        public string createdAt;
        public string updatedAt;
        public string expiresAt;
    }

    public class CommandFeedback
    {
        public string commandId;
        public bool desiredOn;
        public string actionLabel;
        public string status;
        public string message;
        public bool inFlight;
    }

    /// <summary>
    /// Resolve o apiBaseUrl e sessionToken a partir do Intent da app Android (contracts/v1.md §5)
    /// ou de ambiente/PlayerPrefs no Editor. O sessionToken nunca é escrito em logs.
    /// </summary>
    public static (string apiBaseUrl, string sessionToken) ResolveApiContext()
    {
        string api = null;
        string token = null;

#if UNITY_ANDROID && !UNITY_EDITOR
        try
        {
            using var player = new AndroidJavaClass("com.unity3d.player.UnityPlayer");
            using var activity = player.GetStatic<AndroidJavaObject>("currentActivity");
            using var intent = activity?.Call<AndroidJavaObject>("getIntent");
            if (intent != null)
            {
                api = intent.Call<string>("getStringExtra", "apiBaseUrl");
                token = intent.Call<string>("getStringExtra", "sessionToken");
                string ctxJson = intent.Call<string>("getStringExtra", "museumContext");
                if (!string.IsNullOrWhiteSpace(ctxJson))
                {
                    if (string.IsNullOrWhiteSpace(api)) api = ParseContextField(ctxJson, "apiBaseUrl");
                    if (string.IsNullOrWhiteSpace(token)) token = ParseContextField(ctxJson, "sessionToken");
                }
            }
        }
        catch (Exception e)
        {
            Debug.LogWarning($"[DeviceApi] Não foi possível ler o contexto do Intent: {e.Message}");
        }
#endif

        if (string.IsNullOrWhiteSpace(api))
            api = Environment.GetEnvironmentVariable("MUSEU_API_BASE_URL");
        if (string.IsNullOrWhiteSpace(api))
            api = PlayerPrefs.GetString(PrefApiKey, "");
        if (string.IsNullOrWhiteSpace(api))
            api = DefaultEditorApiBaseUrl;
        if (string.IsNullOrWhiteSpace(token))
            token = Environment.GetEnvironmentVariable("MUSEU_SESSION_TOKEN");  // Editor: token de POST /auth/login

        return (api.Trim().TrimEnd('/'), string.IsNullOrWhiteSpace(token) ? null : token.Trim());
    }

    public static void SaveApiBaseUrl(string url)
    {
        if (string.IsNullOrWhiteSpace(url)) return;
        PlayerPrefs.SetString(PrefApiKey, url.Trim().TrimEnd('/'));
        PlayerPrefs.Save();
    }

    /// <summary>Constrói o corpo JSON de POST /devices/{id}/commands (sem toggle cego, com commandId idempotente).</summary>
    public static string BuildCommandBody(bool desiredOn, string commandId)
    {
        if (string.IsNullOrWhiteSpace(commandId))
            throw new ArgumentException("commandId é obrigatório.", nameof(commandId));
        return $"{{\"desiredState\":{{\"on\":{(desiredOn ? "true" : "false")}}},\"commandId\":\"{EscapeJson(commandId)}\"}}";
    }

    /// <summary>Corpo do comando de cor, branco ou brilho; <paramref name="desiredJson"/> vem de LightPalette.</summary>
    public static string BuildLightCommandBody(string desiredJson, string commandId)
    {
        if (string.IsNullOrWhiteSpace(commandId))
            throw new ArgumentException("commandId é obrigatório.", nameof(commandId));
        return $"{{\"desiredState\":{desiredJson},\"commandId\":\"{EscapeJson(commandId)}\"}}";
    }

    /// <summary>Constrói o corpo JSON de configuração remota de intervalo de leitura do sensor (T112).</summary>
    public static string BuildIntervalCommandBody(int intervalSeconds, string commandId)
    {
        if (string.IsNullOrWhiteSpace(commandId))
            throw new ArgumentException("commandId é obrigatório.", nameof(commandId));
        if (intervalSeconds < MinReadingIntervalSeconds || intervalSeconds > MaxReadingIntervalSeconds)
            throw new ArgumentOutOfRangeException(
                nameof(intervalSeconds),
                $"Intervalo deve estar entre {MinReadingIntervalSeconds} e {MaxReadingIntervalSeconds} s.");
        return $"{{\"desiredState\":{{\"readingIntervalSeconds\":{intervalSeconds.ToString(CultureInfo.InvariantCulture)}}},\"commandId\":\"{EscapeJson(commandId)}\"}}";
    }

    public static bool IsTerminalStatus(string status) =>
        status == "confirmed" || status == "failed" || status == "timeout";

    public static string StatusLabelPt(string status)
    {
        switch (status)
        {
            case "sending": return "A enviar…";
            case "requested": return "A enviar (broker indisponível)…";
            case "sent": return "Enviado · a aguardar confirmação…";
            case "confirmed": return "Confirmado";
            case "failed": return "Falhou";
            case "timeout": return "Expirou (sem confirmação)";
            case "offline": return "Offline";
            default: return string.IsNullOrEmpty(status) ? "" : status;
        }
    }

    public static string KindLabelPt(string kind)
    {
        switch (kind)
        {
            case "sensor": return "Sensor";
            case "light": return "Luz";
            case "fan": return "Ventoinha";
            default: return kind ?? "Dispositivo";
        }
    }

    public static string FormatTemperature(ReadingState reading)
    {
        if (reading == null) return "-- °C (sem leitura)";
        string unit = string.IsNullOrWhiteSpace(reading.unit) ? "°C"
            : (reading.unit == "C" || reading.unit == "c" ? "°C" : reading.unit);
        return $"{reading.value.ToString("0.0", CultureInfo.InvariantCulture)} {unit}";
    }

    public static string FormatTimestampShort(string isoUtc)
    {
        if (string.IsNullOrWhiteSpace(isoUtc)) return "sem registo";
        if (DateTimeOffset.TryParse(isoUtc, CultureInfo.InvariantCulture,
            DateTimeStyles.AssumeUniversal | DateTimeStyles.AdjustToUniversal, out var dto))
            return dto.ToLocalTime().ToString("HH:mm:ss", CultureInfo.InvariantCulture);
        return isoUtc;
    }

    /// <summary>
    /// Regra T104: só atualiza o estado observado do dispositivo quando o comando está "confirmed"
    /// e traz observedState válido. Em sent/requested/failed/timeout o estado virtual não muda.
    /// </summary>
    public static bool ApplyCommandResult(DeviceState device, CommandState cmd)
    {
        if (device == null || cmd == null || cmd.status != "confirmed") return false;
        bool applied = false;
        if (cmd.hasObservedOn)
        {
            device.hasObservedOn = true;
            device.observedOn = cmd.observedOn;
            applied = true;
        }
        if (cmd.observedLook != null) device.look = cmd.observedLook;
        if (cmd.hasObservedInterval)
        {
            device.hasReadingInterval = true;
            device.readingIntervalSeconds = cmd.observedIntervalSeconds;
            applied = true;
        }
        return applied;
    }

    // ---------- Corrotinas HTTP (UnityWebRequest) ----------

    public static IEnumerator GetDevices(string apiBaseUrl, string sessionToken, Action<List<DeviceState>> onSuccess, Action<string> onError)
    {
        string url = $"{apiBaseUrl.TrimEnd('/')}/devices";
        using var req = UnityWebRequest.Get(url);
        ConfigureRequest(req, sessionToken);
        yield return req.SendWebRequest();
        if (req.result != UnityWebRequest.Result.Success)
        {
            onError?.Invoke(FormatHttpError(req));
            yield break;
        }
        try
        {
            onSuccess?.Invoke(ParseDevices(req.downloadHandler.text));
        }
        catch (Exception e)
        {
            onError?.Invoke($"Resposta inválida de /devices ({e.Message})");
        }
    }

    public static IEnumerator GetLatestReading(string apiBaseUrl, string sessionToken, string deviceId,
        Action<ReadingState> onSuccess, Action onNotFound, Action<string> onError)
    {
        string url = $"{apiBaseUrl.TrimEnd('/')}/devices/{Uri.EscapeDataString(deviceId)}/readings/latest";
        using var req = UnityWebRequest.Get(url);
        ConfigureRequest(req, sessionToken);
        yield return req.SendWebRequest();
        if (req.responseCode == 404)
        {
            onNotFound?.Invoke();
            yield break;
        }
        if (req.result != UnityWebRequest.Result.Success)
        {
            onError?.Invoke(FormatHttpError(req));
            yield break;
        }
        try
        {
            onSuccess?.Invoke(ParseReading(req.downloadHandler.text));
        }
        catch (Exception e)
        {
            onError?.Invoke($"Leitura inválida ({e.Message})");
        }
    }

    public static IEnumerator PostCommand(string apiBaseUrl, string sessionToken, string deviceId,
        bool desiredOn, string commandId, Action<CommandState> onSuccess, Action<string> onError) =>
        PostRawCommand(apiBaseUrl, sessionToken, deviceId, BuildCommandBody(desiredOn, commandId), onSuccess, onError);

    public static IEnumerator PostIntervalCommand(string apiBaseUrl, string sessionToken, string deviceId,
        int intervalSeconds, string commandId, Action<CommandState> onSuccess, Action<string> onError) =>
        PostRawCommand(apiBaseUrl, sessionToken, deviceId, BuildIntervalCommandBody(intervalSeconds, commandId), onSuccess, onError);

    public static IEnumerator PostLightCommand(string apiBaseUrl, string sessionToken, string deviceId,
        string desiredJson, string commandId, Action<CommandState> onSuccess, Action<string> onError) =>
        PostRawCommand(apiBaseUrl, sessionToken, deviceId, BuildLightCommandBody(desiredJson, commandId), onSuccess, onError);

    static IEnumerator PostRawCommand(string apiBaseUrl, string sessionToken, string deviceId,
        string jsonBody, Action<CommandState> onSuccess, Action<string> onError)
    {
        string url = $"{apiBaseUrl.TrimEnd('/')}/devices/{Uri.EscapeDataString(deviceId)}/commands";
        byte[] body = Encoding.UTF8.GetBytes(jsonBody);
        using var req = new UnityWebRequest(url, UnityWebRequest.kHttpVerbPOST);
        req.uploadHandler = new UploadHandlerRaw(body);
        req.downloadHandler = new DownloadHandlerBuffer();
        req.SetRequestHeader("Content-Type", "application/json");
        ConfigureRequest(req, sessionToken);
        yield return req.SendWebRequest();
        if (req.result != UnityWebRequest.Result.Success)
        {
            onError?.Invoke(FormatHttpError(req));
            yield break;
        }
        try
        {
            onSuccess?.Invoke(ParseCommand(req.downloadHandler.text));
        }
        catch (Exception e)
        {
            onError?.Invoke($"Resposta de comando inválida ({e.Message})");
        }
    }

    public static IEnumerator GetCommand(string apiBaseUrl, string sessionToken, string commandId,
        Action<CommandState> onSuccess, Action<string> onError)
    {
        string url = $"{apiBaseUrl.TrimEnd('/')}/commands/{Uri.EscapeDataString(commandId)}";
        using var req = UnityWebRequest.Get(url);
        ConfigureRequest(req, sessionToken);
        yield return req.SendWebRequest();
        if (req.result != UnityWebRequest.Result.Success)
        {
            onError?.Invoke(FormatHttpError(req));
            yield break;
        }
        try
        {
            onSuccess?.Invoke(ParseCommand(req.downloadHandler.text));
        }
        catch (Exception e)
        {
            onError?.Invoke($"Estado de comando inválido ({e.Message})");
        }
    }

    static void ConfigureRequest(UnityWebRequest req, string sessionToken)
    {
        req.timeout = TimeoutSeconds;
        req.SetRequestHeader("Accept", "application/json");
        if (!string.IsNullOrWhiteSpace(sessionToken))
            req.SetRequestHeader("Authorization", $"Bearer {sessionToken}");
    }

    static string FormatHttpError(UnityWebRequest req)
    {
        if (req.responseCode > 0)
        {
            string detail = null;
            try
            {
                if (JsonReader.Parse(req.downloadHandler?.text) is Dictionary<string, object> obj)
                    detail = GetString(obj, "detail");
            }
            catch { }
            return !string.IsNullOrWhiteSpace(detail)
                ? $"HTTP {req.responseCode}: {detail}"
                : $"HTTP {req.responseCode}: {req.error}";
        }
        return string.IsNullOrWhiteSpace(req.error) ? "Sem ligação ao servidor" : req.error;
    }

    // ---------- Parsing JSON (suporta null em observedState e floats em InvariantCulture) ----------

    public static string ParseContextField(string json, string key)
    {
        if (string.IsNullOrWhiteSpace(json)) return null;
        if (JsonReader.Parse(json) is Dictionary<string, object> obj)
            return GetString(obj, key);
        return null;
    }

    public static List<DeviceState> ParseDevices(string json)
    {
        var list = new List<DeviceState>();
        if (JsonReader.Parse(json) is not List<object> arr) return list;
        foreach (var item in arr)
        {
            if (item is not Dictionary<string, object> obj) continue;
            var d = new DeviceState
            {
                id = GetString(obj, "id"),
                kind = GetString(obj, "kind"),
                name = GetString(obj, "name"),
                online = GetBool(obj, "online", false),
                lastSeen = GetString(obj, "lastSeen"),
            };
            if (TryGetNestedBool(obj, "observedState", "on", out bool on))
            {
                d.hasObservedOn = true;
                d.observedOn = on;
            }
            if (TryGetNestedInt(obj, "observedState", "readingIntervalSeconds", out int interval))
            {
                d.hasReadingInterval = true;
                d.readingIntervalSeconds = interval;
            }
            d.look = ParseLook(obj);
            if (!string.IsNullOrEmpty(d.id)) list.Add(d);
        }
        return list;
    }

    public static ReadingState ParseReading(string json)
    {
        if (JsonReader.Parse(json) is not Dictionary<string, object> obj) return null;
        if (!TryGetFloat(obj, "value", out float val)) return null;
        return new ReadingState
        {
            value = val,
            unit = GetString(obj, "unit") ?? "C",
            measuredAt = GetString(obj, "measuredAt"),
        };
    }

    public static CommandState ParseCommand(string json)
    {
        if (JsonReader.Parse(json) is not Dictionary<string, object> obj) return null;
        var cmd = new CommandState
        {
            id = GetString(obj, "id"),
            deviceId = GetString(obj, "deviceId"),
            status = GetString(obj, "status"),
            createdAt = GetString(obj, "createdAt"),
            updatedAt = GetString(obj, "updatedAt"),
            expiresAt = GetString(obj, "expiresAt"),
        };
        if (TryGetNestedBool(obj, "desiredState", "on", out bool desired))
        {
            cmd.hasDesiredOn = true;
            cmd.desiredOn = desired;
        }
        if (TryGetNestedBool(obj, "observedState", "on", out bool observed))
        {
            cmd.hasObservedOn = true;
            cmd.observedOn = observed;
        }
        if (TryGetNestedInt(obj, "desiredState", "readingIntervalSeconds", out int desiredInt))
        {
            cmd.hasDesiredInterval = true;
            cmd.desiredIntervalSeconds = desiredInt;
        }
        if (TryGetNestedInt(obj, "observedState", "readingIntervalSeconds", out int observedInt))
        {
            cmd.hasObservedInterval = true;
            cmd.observedIntervalSeconds = observedInt;
        }
        cmd.observedLook = ParseLook(obj);
        return cmd;
    }

    static LightLook ParseLook(Dictionary<string, object> obj)
    {
        if (!TryGetNestedInt(obj, "observedState", "brightness", out int brightness)) return null;
        TryGetNestedInt(obj, "observedState", "colorTemperature", out int kelvin);
        return new LightLook
        {
            brightness = brightness,
            color = GetString((Dictionary<string, object>)obj["observedState"], "color"),
            colorTemperature = kelvin,
        };
    }

    static string GetString(Dictionary<string, object> obj, string key) =>
        obj.TryGetValue(key, out var v) && v is string s ? s : null;

    static bool GetBool(Dictionary<string, object> obj, string key, bool fallback) =>
        obj.TryGetValue(key, out var v) && v is bool b ? b : fallback;

    static bool TryGetFloat(Dictionary<string, object> obj, string key, out float value)
    {
        value = 0f;
        if (!obj.TryGetValue(key, out var v) || v == null) return false;
        if (v is double d) { value = (float)d; return true; }
        if (v is long l) { value = l; return true; }
        return false;
    }

    static bool TryGetNestedBool(Dictionary<string, object> obj, string parentKey, string childKey, out bool value)
    {
        value = false;
        if (!obj.TryGetValue(parentKey, out var parent) || parent is not Dictionary<string, object> nested)
            return false;
        if (nested.TryGetValue(childKey, out var v) && v is bool b)
        {
            value = b;
            return true;
        }
        return false;
    }

    static bool TryGetNestedInt(Dictionary<string, object> obj, string parentKey, string childKey, out int value)
    {
        value = 0;
        if (!obj.TryGetValue(parentKey, out var parent) || parent is not Dictionary<string, object> nested)
            return false;
        if (nested.TryGetValue(childKey, out var v) && v is long l && l >= int.MinValue && l <= int.MaxValue)
        {
            value = (int)l;
            return true;
        }
        return false;
    }

    static string EscapeJson(string s) =>
        s.Replace("\\", "\\\\").Replace("\"", "\\\"");

    /// <summary>Leitor JSON mínimo, sem dependências externas, seguro com null e InvariantCulture.</summary>
    sealed class JsonReader
    {
        readonly string src;
        int pos;

        JsonReader(string s) { src = s ?? ""; }

        public static object Parse(string json)
        {
            if (string.IsNullOrWhiteSpace(json)) return null;
            var r = new JsonReader(json);
            return r.ReadValue();
        }

        void SkipWs()
        {
            while (pos < src.Length && char.IsWhiteSpace(src[pos])) pos++;
        }

        object ReadValue()
        {
            SkipWs();
            if (pos >= src.Length) return null;
            char c = src[pos];
            if (c == '{') return ReadObject();
            if (c == '[') return ReadArray();
            if (c == '"') return ReadString();
            if (c == 't' && Match("true")) return true;
            if (c == 'f' && Match("false")) return false;
            if (c == 'n' && Match("null")) return null;
            return ReadNumber();
        }

        Dictionary<string, object> ReadObject()
        {
            var dict = new Dictionary<string, object>(StringComparer.Ordinal);
            pos++; // '{'
            SkipWs();
            if (pos < src.Length && src[pos] == '}') { pos++; return dict; }
            while (pos < src.Length)
            {
                SkipWs();
                string key = ReadString();
                SkipWs();
                if (pos >= src.Length || src[pos] != ':') throw new FormatException("Esperado ':'");
                pos++;
                dict[key] = ReadValue();
                SkipWs();
                if (pos < src.Length && src[pos] == ',') { pos++; continue; }
                if (pos < src.Length && src[pos] == '}') { pos++; return dict; }
                throw new FormatException("Objeto JSON mal formado");
            }
            throw new FormatException("Objeto JSON incompleto");
        }

        List<object> ReadArray()
        {
            var list = new List<object>();
            pos++; // '['
            SkipWs();
            if (pos < src.Length && src[pos] == ']') { pos++; return list; }
            while (pos < src.Length)
            {
                list.Add(ReadValue());
                SkipWs();
                if (pos < src.Length && src[pos] == ',') { pos++; continue; }
                if (pos < src.Length && src[pos] == ']') { pos++; return list; }
                throw new FormatException("Lista JSON mal formada");
            }
            throw new FormatException("Lista JSON incompleta");
        }

        string ReadString()
        {
            if (pos >= src.Length || src[pos] != '"') throw new FormatException("Esperado '\"'");
            pos++;
            var sb = new StringBuilder();
            while (pos < src.Length)
            {
                char c = src[pos++];
                if (c == '"') return sb.ToString();
                if (c != '\\') { sb.Append(c); continue; }
                if (pos >= src.Length) throw new FormatException("Escape incompleto");
                char e = src[pos++];
                switch (e)
                {
                    case '"': sb.Append('"'); break;
                    case '\\': sb.Append('\\'); break;
                    case '/': sb.Append('/'); break;
                    case 'b': sb.Append('\b'); break;
                    case 'f': sb.Append('\f'); break;
                    case 'n': sb.Append('\n'); break;
                    case 'r': sb.Append('\r'); break;
                    case 't': sb.Append('\t'); break;
                    case 'u':
                        if (pos + 4 > src.Length) throw new FormatException("Escape \\u incompleto");
                        sb.Append((char)Convert.ToInt32(src.Substring(pos, 4), 16));
                        pos += 4;
                        break;
                    default: sb.Append(e); break;
                }
            }
            throw new FormatException("String JSON não terminada");
        }

        object ReadNumber()
        {
            int start = pos;
            bool isFloat = false;
            if (pos < src.Length && src[pos] == '-') pos++;
            while (pos < src.Length)
            {
                char c = src[pos];
                if (c >= '0' && c <= '9') { pos++; continue; }
                if (c == '.' || c == 'e' || c == 'E' || c == '+' || c == '-')
                {
                    isFloat = true;
                    pos++;
                    continue;
                }
                break;
            }
            string num = src.Substring(start, pos - start);
            if (isFloat) return double.Parse(num, CultureInfo.InvariantCulture);
            return long.Parse(num, CultureInfo.InvariantCulture);
        }

        bool Match(string literal)
        {
            if (pos + literal.Length > src.Length) return false;
            for (int i = 0; i < literal.Length; i++)
                if (src[pos + i] != literal[i]) return false;
            pos += literal.Length;
            return true;
        }
    }
}
