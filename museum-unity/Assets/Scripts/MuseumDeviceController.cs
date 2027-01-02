using System;
using System.Collections;
using System.Collections.Generic;
using System.Linq;
using UnityEngine;

/// <summary>
/// Controlo e estado dos dispositivos IoT dentro do museu virtual (T102, T103, T104):
/// - Lê estado e leituras de temperatura via API REST (nunca fala MQTT diretamente).
/// - Envia comandos explícitos (Ligar / Desligar com commandId UUID v4) e aguarda confirmação física (ack).
/// - Delega a representação virtual 3D a TwinDeviceVisuals, atualizando-a apenas com estados observados confirmados.
/// - Fora do RV, disponibiliza painel 2D de controlo acessível de qualquer sala (botão "Dispositivos").
/// </summary>
public class MuseumDeviceController : MonoBehaviour
{
    public const float PollIntervalSeconds = 3f;
    public const float CommandPollIntervalSeconds = 0.5f;
    public const float CommandPollMaxSeconds = 35f;

    public static MuseumDeviceController Instance { get; private set; }

    public bool PanelOpen { get; set; }
    public string ApiBaseUrl { get; private set; }
    public string ConnectionError { get; private set; }
    public bool Loading { get; private set; }

    string sessionToken;
    readonly List<DeviceApi.DeviceState> devices = new();
    readonly Dictionary<string, DeviceApi.ReadingState> readings = new();
    readonly Dictionary<string, DeviceApi.CommandFeedback> feedbacks = new();

    TwinDeviceVisuals visuals;
    bool fetchInFlight;
    int stateGeneration;

    Vector2 scrollPos;
    bool editingApiUrl;
    string apiUrlDraft;
    readonly Dictionary<string, string> intervalDrafts = new();

    [RuntimeInitializeOnLoadMethod(RuntimeInitializeLoadType.AfterSceneLoad)]
    static void Create()
    {
        if (Instance != null) return;
        var go = new GameObject(nameof(MuseumDeviceController));
        DontDestroyOnLoad(go);
        go.AddComponent<MuseumDeviceController>();
    }

    void Awake()
    {
        if (Instance != null && Instance != this) { Destroy(gameObject); return; }
        Instance = this;
        visuals = gameObject.AddComponent<TwinDeviceVisuals>();
        var (api, token) = DeviceApi.ResolveApiContext();
        ApiBaseUrl = api;
        sessionToken = token;
        apiUrlDraft = api;
    }

    void Start()
    {
        visuals.InitializeScene();
        SyncVisuals();
        StartCoroutine(PollDevicesLoop());
    }

    public int OnlineCount => devices.Count(d => d.online);
    public int TotalCount => devices.Count;

    public void RefreshNow()
    {
        if (!fetchInFlight) StartCoroutine(FetchAll());
    }

    public void TriggerTarget(DeviceControlTarget target)
    {
        if (target == null) return;
        if (target.isRefresh)
        {
            RefreshNow();
            return;
        }
        var dev = FindDevice(target.deviceId, target.deviceKind);
        if (dev == null)
        {
            SetFeedback(target.deviceKind ?? "device", new DeviceApi.CommandFeedback
            {
                status = "offline",
                message = string.IsNullOrEmpty(ConnectionError) ? "Dispositivo não encontrado" : "Sem ligação à API",
                inFlight = false,
            });
            SyncVisuals();
            return;
        }
        if (target.pick != LightPalette.Pick.None) SendLightPick(dev.id, target.pick, target.PickedUv);
        else SendDeviceCommand(dev.id, target.desiredOn);
    }

    /// <summary>Pede a cor, o branco ou o brilho do ponto apontado na faixa (e liga a luz).</summary>
    public void SendLightPick(string deviceId, LightPalette.Pick pick, Vector2 uv) =>
        SendDeviceCommand(deviceId, true, LightPalette.DesiredJson(pick, uv), LightPalette.Label(pick, uv));

    /// <summary>Envia comando explícito (set ON ou set OFF) com commandId idempotente e aguarda confirmação.</summary>
    public void SendDeviceCommand(string deviceId, bool desiredOn, string lightJson = null, string label = null)
    {
        var dev = devices.FirstOrDefault(d => d.id == deviceId);
        if (dev == null || dev.kind == "sensor") return;

        if (!dev.online)
        {
            SetFeedback(dev.id, new DeviceApi.CommandFeedback
            {
                desiredOn = desiredOn,
                actionLabel = label ?? (desiredOn ? "Ligar" : "Desligar"),
                status = "offline",
                message = "Dispositivo offline",
                inFlight = false,
            });
            SyncVisuals();
            return;
        }

        if (feedbacks.TryGetValue(dev.id, out var current) && current.inFlight) return;
        StartCoroutine(ExecuteCommandCoroutine(dev.id, desiredOn, null, lightJson, label));
    }

    /// <summary>Envia configuração remota de intervalo de leitura para o sensor (T112, 2–3600 s).</summary>
    public void SendSensorIntervalCommand(string deviceId, int intervalSeconds)
    {
        var dev = devices.FirstOrDefault(d => d.id == deviceId);
        if (dev == null || dev.kind != "sensor") return;

        string action = $"Intervalo: {intervalSeconds} s";
        if (intervalSeconds < DeviceApi.MinReadingIntervalSeconds || intervalSeconds > DeviceApi.MaxReadingIntervalSeconds)
        {
            SetFeedback(dev.id, new DeviceApi.CommandFeedback
            {
                actionLabel = action,
                status = "failed",
                message = $"Fora dos limites ({DeviceApi.MinReadingIntervalSeconds}–{DeviceApi.MaxReadingIntervalSeconds} s)",
                inFlight = false,
            });
            SyncVisuals();
            return;
        }
        if (!dev.online)
        {
            SetFeedback(dev.id, new DeviceApi.CommandFeedback
            {
                actionLabel = action,
                status = "offline",
                message = "Dispositivo offline",
                inFlight = false,
            });
            SyncVisuals();
            return;
        }
        if (feedbacks.TryGetValue(dev.id, out var current) && current.inFlight) return;
        StartCoroutine(ExecuteCommandCoroutine(dev.id, false, intervalSeconds));
    }

    IEnumerator PollDevicesLoop()
    {
        while (true)
        {
            yield return FetchAll();
            yield return new WaitForSecondsRealtime(PollIntervalSeconds);
        }
    }

    IEnumerator FetchAll()
    {
        if (fetchInFlight || string.IsNullOrWhiteSpace(ApiBaseUrl)) yield break;
        fetchInFlight = true;
        Loading = true;
        int startGen = stateGeneration;

        List<DeviceApi.DeviceState> fetched = null;
        string error = null;

        yield return DeviceApi.GetDevices(ApiBaseUrl, sessionToken, list => fetched = list, err => error = err);

        if (error != null)
        {
            ConnectionError = error;
            Loading = false;
            fetchInFlight = false;
            SyncVisuals();
            yield break;
        }

        // Se um comando foi confirmado durante este pedido HTTP, descartar esta resposta antiga para não reverter o estado.
        if (startGen != stateGeneration)
        {
            Loading = false;
            fetchInFlight = false;
            yield break;
        }

        ConnectionError = null;
        devices.Clear();
        if (fetched != null) devices.AddRange(fetched);

        foreach (var sensor in devices.Where(d => d.kind == "sensor").ToList())
        {
            DeviceApi.ReadingState reading = null;
            bool notFound = false;
            yield return DeviceApi.GetLatestReading(ApiBaseUrl, sessionToken, sensor.id,
                r => reading = r,
                () => notFound = true,
                _ => { });
            if (reading != null) readings[sensor.id] = reading;
            else if (notFound) readings.Remove(sensor.id);
        }

        Loading = false;
        fetchInFlight = false;
        SyncVisuals();
    }

    IEnumerator ExecuteCommandCoroutine(string deviceId, bool desiredOn, int? intervalSeconds, string lightJson = null, string label = null)
    {
        string commandId = Guid.NewGuid().ToString("D");
        var fb = new DeviceApi.CommandFeedback
        {
            commandId = commandId,
            desiredOn = desiredOn,
            actionLabel = label ?? (intervalSeconds.HasValue ? $"Intervalo: {intervalSeconds.Value} s" : desiredOn ? "Ligar" : "Desligar"),
            status = "sending",
            message = DeviceApi.StatusLabelPt("sending"),
            inFlight = true,
        };
        SetFeedback(deviceId, fb);
        SyncVisuals();

        DeviceApi.CommandState cmd = null;
        string error = null;
        if (intervalSeconds.HasValue)
            yield return DeviceApi.PostIntervalCommand(ApiBaseUrl, sessionToken, deviceId, intervalSeconds.Value, commandId,
                c => cmd = c,
                e => error = e);
        else if (lightJson != null)
            yield return DeviceApi.PostLightCommand(ApiBaseUrl, sessionToken, deviceId, lightJson, commandId,
                c => cmd = c,
                e => error = e);
        else
            yield return DeviceApi.PostCommand(ApiBaseUrl, sessionToken, deviceId, desiredOn, commandId,
                c => cmd = c,
                e => error = e);

        if (error != null || cmd == null)
        {
            fb.status = "failed";
            fb.message = error != null ? $"Falhou ({error})" : "Falhou ao enviar";
            fb.inFlight = false;
            SyncVisuals();
            yield break;
        }

        fb.status = cmd.status;
        fb.message = DeviceApi.StatusLabelPt(cmd.status);
        SyncVisuals();

        float elapsed = 0f;
        while (!DeviceApi.IsTerminalStatus(cmd.status) && elapsed < CommandPollMaxSeconds)
        {
            yield return new WaitForSecondsRealtime(CommandPollIntervalSeconds);
            elapsed += CommandPollIntervalSeconds;

            DeviceApi.CommandState polled = null;
            string pollErr = null;
            yield return DeviceApi.GetCommand(ApiBaseUrl, sessionToken, commandId,
                c => polled = c,
                e => pollErr = e);

            if (polled != null)
            {
                cmd = polled;
                fb.status = cmd.status;
                fb.message = DeviceApi.StatusLabelPt(cmd.status);
                SyncVisuals();
            }
            else if (pollErr != null)
            {
                fb.message = $"A aguardar confirmação ({pollErr})";
                SyncVisuals();
            }
        }

        if (!DeviceApi.IsTerminalStatus(cmd.status))
        {
            fb.status = "timeout";
            fb.message = DeviceApi.StatusLabelPt("timeout");
        }
        else
        {
            fb.status = cmd.status;
            fb.message = DeviceApi.StatusLabelPt(cmd.status);
            var targetDev = devices.FirstOrDefault(d => d.id == deviceId);
            // T104: só atualiza o estado virtual se confirmado com observedState.
            if (DeviceApi.ApplyCommandResult(targetDev, cmd))
                stateGeneration++;
        }

        fb.inFlight = false;
        SyncVisuals();
        if (!fetchInFlight) yield return FetchAll();
    }

    void SyncVisuals()
    {
        visuals?.ApplyState(devices, readings, feedbacks, ConnectionError, Loading);
    }

    DeviceApi.DeviceState FindDevice(string deviceId, string kind)
    {
        if (!string.IsNullOrEmpty(deviceId))
            return devices.FirstOrDefault(d => d.id == deviceId);
        if (!string.IsNullOrEmpty(kind))
            return devices.FirstOrDefault(d => d.kind == kind);
        return null;
    }

    void SetFeedback(string key, DeviceApi.CommandFeedback fb)
    {
        feedbacks[key] = fb;
    }

    DeviceApi.CommandFeedback GetFeedback(DeviceApi.DeviceState dev)
    {
        if (dev != null && feedbacks.TryGetValue(dev.id, out var fb)) return fb;
        if (dev != null && feedbacks.TryGetValue(dev.kind, out var kindFb)) return kindFb;
        return null;
    }

    // ---------- Painel 2D (fora do RV, acessível de qualquer sala) ----------

    static float Dp => Screen.dpi > 0 ? Screen.dpi / 160f : 1f;

    public Rect PanelRect
    {
        get
        {
            float w = Mathf.Min(Screen.width - 32 * Dp, 660 * Dp);
            float h = Mathf.Min(Screen.height - 32 * Dp, 480 * Dp);
            return new Rect((Screen.width - w) / 2f, (Screen.height - h) / 2f, w, h);
        }
    }

    void OnGUI()
    {
        if (!PanelOpen || VrMode.Active) return;

        var label = new GUIStyle(GUI.skin.label) { fontSize = Mathf.RoundToInt(14 * Dp), wordWrap = true };
        var title = new GUIStyle(label) { fontSize = Mathf.RoundToInt(18 * Dp), fontStyle = FontStyle.Bold };
        var sub = new GUIStyle(label) { fontSize = Mathf.RoundToInt(13 * Dp) };
        sub.normal.textColor = new Color(0.8f, 0.85f, 0.9f);
        var button = new GUIStyle(GUI.skin.button) { fontSize = Mathf.RoundToInt(14 * Dp) };
        var textField = new GUIStyle(GUI.skin.textField) { fontSize = Mathf.RoundToInt(14 * Dp) };
        float bh = 40 * Dp;

        var r = PanelRect;
        GUI.Box(r, GUIContent.none);
        GUI.Box(r, GUIContent.none);
        GUILayout.BeginArea(new Rect(r.x + 16 * Dp, r.y + 12 * Dp, r.width - 32 * Dp, r.height - 24 * Dp));

        GUILayout.BeginHorizontal();
        GUILayout.Label("Controlo de dispositivos (IoT)", title);
        GUILayout.FlexibleSpace();
        if (GUILayout.Button(editingApiUrl ? "Ocultar URL" : "Servidor", button, GUILayout.Height(34 * Dp)))
        {
            editingApiUrl = !editingApiUrl;
            apiUrlDraft = ApiBaseUrl ?? "";
        }
        GUILayout.EndHorizontal();

        if (editingApiUrl)
        {
            GUILayout.BeginHorizontal();
            apiUrlDraft = GUILayout.TextField(apiUrlDraft ?? "", textField, GUILayout.Height(34 * Dp));
            if (GUILayout.Button("Guardar", button, GUILayout.Width(96 * Dp), GUILayout.Height(34 * Dp)))
            {
                ApiBaseUrl = (apiUrlDraft ?? "").Trim().TrimEnd('/');
                DeviceApi.SaveApiBaseUrl(ApiBaseUrl);
                editingApiUrl = false;
                RefreshNow();
            }
            GUILayout.EndHorizontal();
        }

        if (!string.IsNullOrEmpty(ConnectionError))
        {
            var errStyle = new GUIStyle(label) { fontStyle = FontStyle.Bold };
            errStyle.normal.textColor = new Color(1f, 0.55f, 0.45f);
            GUILayout.Label($"Sem ligação ao servidor ({ApiBaseUrl}): {ConnectionError}", errStyle);
        }
        else
        {
            GUILayout.Label($"API: {ApiBaseUrl} · {OnlineCount}/{TotalCount} online (estados confirmados)", sub);
        }

        GUILayout.Space(6 * Dp);
        scrollPos = GUILayout.BeginScrollView(scrollPos);

        if (devices.Count == 0)
        {
            GUILayout.Label(Loading
                ? "A carregar dispositivos…"
                : "Sem dispositivos configurados. Verifica se o backend e o simulador MQTT/ESP32 estão ativos.", label);
        }
        else
        {
            foreach (var dev in devices)
            {
                DrawDeviceCard(dev, label, sub, button, bh);
                GUILayout.Space(8 * Dp);
            }
        }

        GUILayout.EndScrollView();
        GUILayout.Space(8 * Dp);

        GUILayout.BeginHorizontal();
        if (GUILayout.Button(Loading ? "A atualizar…" : "Atualizar", button, GUILayout.Height(bh))) RefreshNow();
        if (GUILayout.Button("Fechar", button, GUILayout.Height(bh))) PanelOpen = false;
        GUILayout.EndHorizontal();

        GUILayout.EndArea();
    }

    void DrawPick(DeviceApi.DeviceState dev, string title, LightPalette.Pick pick, float height, bool canAct, GUIStyle style)
    {
        GUILayout.Label(title, style);
        var rect = GUILayoutUtility.GetRect(10f, height, GUILayout.ExpandWidth(true));
        GUI.enabled = canAct;
        GUI.DrawTexture(rect, LightPalette.Texture(pick), ScaleMode.StretchToFill);
        GUI.enabled = true;
        var e = Event.current;
        if (!canAct || e.type != EventType.MouseDown || !rect.Contains(e.mousePosition)) return;
        // No OnGUI o Y cresce para baixo; nas faixas, para cima.
        SendLightPick(dev.id, pick, new Vector2((e.mousePosition.x - rect.x) / rect.width, 1f - (e.mousePosition.y - rect.y) / rect.height));
        e.Use();
    }

    void DrawDeviceCard(DeviceApi.DeviceState dev, GUIStyle label, GUIStyle sub, GUIStyle button, float bh)
    {
        GUILayout.BeginVertical(GUI.skin.box);

        GUILayout.BeginHorizontal();
        var nameStyle = new GUIStyle(label) { fontStyle = FontStyle.Bold };
        GUILayout.Label($"{dev.name} ({DeviceApi.KindLabelPt(dev.kind)})", nameStyle);
        GUILayout.FlexibleSpace();
        var badge = new GUIStyle(label) { fontStyle = FontStyle.Bold };
        badge.normal.textColor = dev.online ? new Color(0.45f, 0.95f, 0.55f) : new Color(1f, 0.45f, 0.45f);
        GUILayout.Label(dev.online ? "Online" : "Offline", badge);
        GUILayout.EndHorizontal();

        if (dev.kind == "sensor")
        {
            readings.TryGetValue(dev.id, out var reading);
            string temp = DeviceApi.FormatTemperature(reading);
            string ts = reading != null ? DeviceApi.FormatTimestampShort(reading.measuredAt) : DeviceApi.FormatTimestampShort(dev.lastSeen);
            string intervalTxt = dev.hasReadingInterval ? $"{dev.readingIntervalSeconds} s" : "Desconhecido";
            GUILayout.Label($"Temperatura medida: {temp}  ·  Última leitura: {ts}", label);
            GUILayout.Label($"Intervalo de leitura confirmado: {intervalTxt} (limites: {DeviceApi.MinReadingIntervalSeconds}–{DeviceApi.MaxReadingIntervalSeconds} s)", sub);

            var fb = GetFeedback(dev);
            if (fb != null && !string.IsNullOrEmpty(fb.message))
            {
                var fbStyle = new GUIStyle(sub) { fontStyle = FontStyle.Bold };
                fbStyle.normal.textColor = fb.status == "confirmed" ? new Color(0.45f, 0.95f, 0.55f)
                    : (fb.status == "failed" || fb.status == "timeout" || fb.status == "offline") ? new Color(1f, 0.55f, 0.45f)
                    : new Color(1f, 0.85f, 0.4f);
                GUILayout.Label($"Configuração ({fb.actionLabel ?? "Intervalo"}): {fb.message}", fbStyle);
            }

            if (!intervalDrafts.TryGetValue(dev.id, out var draft))
                draft = dev.hasReadingInterval ? dev.readingIntervalSeconds.ToString() : "5";

            bool canAct = dev.online && (fb == null || !fb.inFlight);
            GUILayout.BeginHorizontal();
            GUI.enabled = canAct;
            foreach (int preset in new[] { 2, 5, 15, 60 })
            {
                if (GUILayout.Button($"{preset} s", button, GUILayout.Height(bh)))
                {
                    intervalDrafts[dev.id] = preset.ToString();
                    SendSensorIntervalCommand(dev.id, preset);
                }
            }
            var fieldStyle = new GUIStyle(GUI.skin.textField) { fontSize = Mathf.RoundToInt(14 * Dp) };
            draft = GUILayout.TextField(draft, 4, fieldStyle, GUILayout.Width(64 * Dp), GUILayout.Height(bh));
            intervalDrafts[dev.id] = draft;
            if (GUILayout.Button("Aplicar", button, GUILayout.Width(90 * Dp), GUILayout.Height(bh)))
            {
                if (int.TryParse(draft.Trim(), out int parsed))
                    SendSensorIntervalCommand(dev.id, parsed);
                else
                {
                    SetFeedback(dev.id, new DeviceApi.CommandFeedback
                    {
                        actionLabel = "Intervalo",
                        status = "failed",
                        message = $"Valor inválido ({DeviceApi.MinReadingIntervalSeconds}–{DeviceApi.MaxReadingIntervalSeconds} s)",
                        inFlight = false,
                    });
                    SyncVisuals();
                }
            }
            GUI.enabled = true;
            GUILayout.EndHorizontal();
        }
        else
        {
            string obs = !dev.hasObservedOn ? "Desconhecido (sem confirmação)"
                : (dev.observedOn ? "Ligado (confirmado)" : "Desligado (confirmado)");
            GUILayout.Label($"Estado observado: {obs}  ·  Visto: {DeviceApi.FormatTimestampShort(dev.lastSeen)}", sub);

            var fb = GetFeedback(dev);
            if (fb != null && !string.IsNullOrEmpty(fb.message))
            {
                var fbStyle = new GUIStyle(sub) { fontStyle = FontStyle.Bold };
                fbStyle.normal.textColor = fb.status == "confirmed" ? new Color(0.45f, 0.95f, 0.55f)
                    : (fb.status == "failed" || fb.status == "timeout" || fb.status == "offline") ? new Color(1f, 0.55f, 0.45f)
                    : new Color(1f, 0.85f, 0.4f);
                GUILayout.Label($"Comando ({fb.actionLabel ?? (fb.desiredOn ? "Ligar" : "Desligar")}): {fb.message}", fbStyle);
            }

            bool canAct = dev.online && (fb == null || !fb.inFlight);
            GUILayout.BeginHorizontal();
            GUI.enabled = canAct;
            if (GUILayout.Button("Ligar", button, GUILayout.Height(bh)))
                SendDeviceCommand(dev.id, true);
            if (GUILayout.Button("Desligar", button, GUILayout.Height(bh)))
                SendDeviceCommand(dev.id, false);
            GUI.enabled = true;
            GUILayout.EndHorizontal();

            if (dev.look != null)
            {
                GUILayout.Label($"Cor e brilho observados: {dev.look.Describe()}", sub);
                DrawPick(dev, "Cor", LightPalette.Pick.Color, 96 * Dp, canAct, sub);
                DrawPick(dev, "Branco (quente a frio)", LightPalette.Pick.White, bh, canAct, sub);
                DrawPick(dev, "Brilho", LightPalette.Pick.Brightness, bh, canAct, sub);
            }
        }

        GUILayout.EndVertical();
    }
}
