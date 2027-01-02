using System;
using System.Collections.Generic;
using System.Linq;
using System.Text;
using UnityEngine;

/// <summary>
/// Representação virtual 3D sincronizada exclusivamente com estados observados confirmados dos dispositivos físicos (T104):
/// - Estação do gémeo digital na secretária da entrada (Twin_DeskAnchor): monitor 3D, candeeiro virtual (luz + emissão),
///   ventoinha virtual (rotor animado com inércia), sensor de temperatura 3D (barra térmica + leitura real) e botões 3D.
/// - Vinculação automática a quaisquer objetos da cena importados do Blender com BlenderProps.deviceId (Twin_Light, Twin_Fan, Twin_Sensor).
/// - Modulação subtil das luzes de quadros (FrameLight/FrameLight2) quando o estado da luz física está confirmado.
/// Comandos em curso, falhados ou expirados nunca alteram falsamente a luz, a ventoinha nem inventam temperatura.
/// </summary>
public class TwinDeviceVisuals : MonoBehaviour
{
    public const float FrameLightBaselineIntensity = 0.45f;
    public const float FrameLightConfirmedOnIntensity = 0.78f;
    public const float FrameLightConfirmedOffIntensity = 0.30f;
    public const float FanTargetDegreesPerSecond = 540f;
    public const float TempMinC = 15f;
    const float LampIntensity = 2.6f;
    static readonly Color DefaultLampColor = new(1f, 0.90f, 0.70f);
    public const float TempMaxC = 30f;

    public enum IndicatorMode { Offline, ConfirmedOff, ConfirmedOn, Pending, Error, Unknown }

    /// <summary>Projeção determinística do estado confirmado dos dispositivos para o mundo 3D (testável sem cena).</summary>
    public class Snapshot
    {
        public string lightDeviceId;
        public bool lightKnown;
        public bool lightOnline;
        public bool lightConfirmedOn;
        public IndicatorMode lightIndicator;
        public string lightStatusText;
        public LightLook lightLook;

        public string fanDeviceId;
        public bool fanKnown;
        public bool fanOnline;
        public bool fanConfirmedOn;
        public IndicatorMode fanIndicator;
        public string fanStatusText;

        public string sensorDeviceId;
        public bool sensorKnown;
        public bool sensorOnline;
        public bool hasTemperature;
        public float temperatureC;
        public float temperatureNormalized;
        public string temperatureDisplay;
        public string temperatureTimestamp;
        public bool hasReadingInterval;
        public int readingIntervalSeconds;
        public IndicatorMode sensorIndicator;

        public float frameLightIntensity;
        public string monitorSummary;
    }

    public Snapshot Current { get; private set; } = new Snapshot
    {
        lightIndicator = IndicatorMode.Unknown,
        fanIndicator = IndicatorMode.Unknown,
        sensorIndicator = IndicatorMode.Unknown,
        temperatureDisplay = "-- °C",
        temperatureTimestamp = "sem registo",
        frameLightIntensity = FrameLightBaselineIntensity,
        monitorSummary = "ZONA FÍSICA · CONTROLO IoT\nA ligar ao servidor…",
    };

    // Estação na secretária (Twin_DeskAnchor)
    GameObject stationRoot;
    TextMesh monitorText;
    GameObject lightPicks;
    Light virtualLampLight;
    Material virtualLampBulbMat;
    Material lampLedMat;
    Transform virtualFanBlades;
    Material fanLedMat;
    Material sensorLedMat;
    Transform sensorBarFill;
    Material sensorBarMat;
    TextMesh sensorValueText;
    readonly List<DeviceControlTarget> stationButtons = new();

    // Objetos do Blender com BlenderProps.deviceId (caso existam na cena atual ou futura)
    readonly List<SceneDeviceBinding> sceneBindings = new();
    readonly HashSet<string> confirmedOnFanIds = new();

    // Luzes em tempo real dos quadros criadas pelo MuseumSetup.SetupLighting()
    readonly List<Light> frameLights = new();

    float currentFanSpeed;

    class SceneDeviceBinding
    {
        public string deviceId;
        public Transform root;
        public Light[] lights;
        public Renderer[] bulbRenderers;
        public Transform[] rotors;
    }

    /// <summary>Calcula o estado visual a partir apenas dos dados confirmados vindos da API.</summary>
    public static Snapshot ComputeSnapshot(
        IReadOnlyList<DeviceApi.DeviceState> devices,
        IReadOnlyDictionary<string, DeviceApi.ReadingState> readings,
        IReadOnlyDictionary<string, DeviceApi.CommandFeedback> feedbacks,
        string connectionError,
        bool loading)
    {
        var list = devices ?? Array.Empty<DeviceApi.DeviceState>();
        var light = list.FirstOrDefault(d => d.kind == "light");
        var fan = list.FirstOrDefault(d => d.kind == "fan");
        var sensor = list.FirstOrDefault(d => d.kind == "sensor");

        var lightFb = LookupFeedback(light, feedbacks);
        var fanFb = LookupFeedback(fan, feedbacks);

        DeviceApi.ReadingState sensorReading = null;
        if (sensor != null && readings != null)
            readings.TryGetValue(sensor.id, out sensorReading);

        bool lightConfirmedOn = light != null && light.IsConfirmedOn;
        bool fanConfirmedOn = fan != null && fan.IsConfirmedOn;

        float frameIntensity = FrameLightBaselineIntensity;
        if (light != null && light.hasObservedOn)
            frameIntensity = light.observedOn ? FrameLightConfirmedOnIntensity : FrameLightConfirmedOffIntensity;

        bool hasTemp = sensorReading != null;
        float tempNorm = hasTemp
            ? Mathf.Clamp01((sensorReading.value - TempMinC) / (TempMaxC - TempMinC))
            : 0f;

        var snap = new Snapshot
        {
            lightDeviceId = light?.id,
            lightKnown = light != null && light.hasObservedOn,
            lightOnline = light != null && light.online,
            lightConfirmedOn = lightConfirmedOn,
            lightIndicator = ResolveActuatorIndicator(light, lightFb),
            lightStatusText = FormatActuatorStatus(light, lightFb),
            lightLook = light?.look,

            fanDeviceId = fan?.id,
            fanKnown = fan != null && fan.hasObservedOn,
            fanOnline = fan != null && fan.online,
            fanConfirmedOn = fanConfirmedOn,
            fanIndicator = ResolveActuatorIndicator(fan, fanFb),
            fanStatusText = FormatActuatorStatus(fan, fanFb),

            sensorDeviceId = sensor?.id,
            sensorKnown = sensor != null,
            sensorOnline = sensor != null && sensor.online,
            hasTemperature = hasTemp,
            temperatureC = hasTemp ? sensorReading.value : 0f,
            temperatureNormalized = tempNorm,
            temperatureDisplay = hasTemp ? DeviceApi.FormatTemperature(sensorReading) : "-- °C",
            temperatureTimestamp = hasTemp
                ? DeviceApi.FormatTimestampShort(sensorReading.measuredAt)
                : (sensor != null ? DeviceApi.FormatTimestampShort(sensor.lastSeen) : "sem registo"),
            hasReadingInterval = sensor != null && sensor.hasReadingInterval,
            readingIntervalSeconds = sensor != null && sensor.hasReadingInterval ? sensor.readingIntervalSeconds : 0,
            sensorIndicator = ResolveSensorIndicator(sensor, hasTemp),

            frameLightIntensity = frameIntensity,
        };

        snap.monitorSummary = BuildMonitorSummary(snap, list.Count, connectionError, loading);
        return snap;
    }

    public void InitializeScene()
    {
        DiscoverFrameLights();
        DiscoverSceneBindings();
        TryBuildDeskStation();
        ApplyToScene(Current, null, null);
    }

    public void ApplyState(
        IReadOnlyList<DeviceApi.DeviceState> devices,
        IReadOnlyDictionary<string, DeviceApi.ReadingState> readings,
        IReadOnlyDictionary<string, DeviceApi.CommandFeedback> feedbacks,
        string connectionError,
        bool loading)
    {
        if (stationRoot == null) TryBuildDeskStation();
        Current = ComputeSnapshot(devices, readings, feedbacks, connectionError, loading);
        ApplyToScene(Current, devices, feedbacks);
    }

    void Update()
    {
        // Rotação suave com inércia: acelera apenas quando o estado confirmado da ventoinha é ON.
        float targetSpeed = Current != null && Current.fanConfirmedOn ? FanTargetDegreesPerSecond : 0f;
        currentFanSpeed = Mathf.MoveTowards(currentFanSpeed, targetSpeed, 720f * Time.deltaTime);
        if (currentFanSpeed <= 0.01f) return;

        float step = -currentFanSpeed * Time.deltaTime;
        if (virtualFanBlades != null)
            virtualFanBlades.Rotate(0f, 0f, step, Space.Self);

        foreach (var b in sceneBindings)
        {
            if (confirmedOnFanIds.Contains(b.deviceId) && b.rotors != null)
            {
                foreach (var rotor in b.rotors)
                    if (rotor != null) rotor.Rotate(0f, 0f, step, Space.Self);
            }
        }
    }

    void ApplyToScene(
        Snapshot snap,
        IReadOnlyList<DeviceApi.DeviceState> devices,
        IReadOnlyDictionary<string, DeviceApi.CommandFeedback> feedbacks)
    {
        if (snap == null) return;

        // 1. Candeeiro virtual da secretária
        if (virtualLampLight != null)
        {
            virtualLampLight.enabled = snap.lightConfirmedOn;
            virtualLampLight.color = snap.lightLook?.ToColor() ?? DefaultLampColor;
            virtualLampLight.intensity = LampIntensity * (snap.lightLook != null ? Mathf.Lerp(0.15f, 1f, snap.lightLook.brightness / 100f) : 1f);
        }
        ApplyBulbMaterial(virtualLampBulbMat, snap.lightConfirmedOn, snap.lightLook);
        if (lightPicks != null) lightPicks.SetActive(snap.lightLook != null);
        ApplyIndicatorColor(lampLedMat, snap.lightIndicator);

        // 2. Ventoinha virtual (LED + target de rotação no Update)
        ApplyIndicatorColor(fanLedMat, snap.fanIndicator);

        // 3. Sensor de temperatura 3D (barra térmica + leitura sem inventar valores + LED)
        ApplyIndicatorColor(sensorLedMat, snap.sensorIndicator);
        if (sensorValueText != null)
            sensorValueText.text = snap.hasTemperature
                ? $"{snap.temperatureDisplay}\n{(snap.sensorOnline ? snap.temperatureTimestamp : "Offline")}"
                : (snap.sensorKnown && !snap.sensorOnline ? "-- °C\nOffline" : "-- °C\nSem leitura");

        if (sensorBarFill != null && sensorBarMat != null)
        {
            if (snap.hasTemperature)
            {
                float h = Mathf.Lerp(0.025f, 0.14f, snap.temperatureNormalized);
                sensorBarFill.gameObject.SetActive(true);
                sensorBarFill.localScale = new Vector3(0.024f, h, 0.012f);
                sensorBarFill.localPosition = new Vector3(0f, 0.03f + h * 0.5f, -0.024f);
                Color thermal = TemperatureColor(snap.temperatureNormalized);
                sensorBarMat.color = thermal;
                sensorBarMat.EnableKeyword("_EMISSION");
                sensorBarMat.SetColor("_EmissionColor", thermal * 0.9f);
            }
            else
            {
                sensorBarFill.gameObject.SetActive(false);
            }
        }

        // 4. Monitor 3D
        if (monitorText != null)
            monitorText.text = snap.monitorSummary;

        // 5. Luzes em tempo real dos quadros (FrameLight / FrameLight2)
        foreach (var l in frameLights)
            if (l != null) l.intensity = snap.frameLightIntensity;

        // 6. Objetos importados do Blender com BlenderProps.deviceId
        confirmedOnFanIds.Clear();
        if (devices != null)
        {
            var byId = new Dictionary<string, DeviceApi.DeviceState>(StringComparer.Ordinal);
            foreach (var d in devices)
            {
                if (string.IsNullOrEmpty(d.id)) continue;
                byId[d.id] = d;
                if (d.kind == "fan" && d.IsConfirmedOn) confirmedOnFanIds.Add(d.id);
            }
            foreach (var b in sceneBindings)
            {
                if (!byId.TryGetValue(b.deviceId, out var dev)) continue;
                if (dev.kind == "light")
                {
                    bool on = dev.IsConfirmedOn;
                    if (b.lights != null)
                        foreach (var l in b.lights)
                        {
                            if (l == null) continue;
                            l.enabled = on;
                            if (dev.look != null) l.color = dev.look.ToColor();
                        }
                    if (b.bulbRenderers != null)
                        foreach (var r in b.bulbRenderers)
                            if (r != null && r.material != null) ApplyBulbMaterial(r.material, on, dev.look);
                }
            }
        }

        // 7. Cores dos botões 3D conforme estado confirmado, pendente ou offline
        UpdateStationButtons(devices, feedbacks);
    }

    void UpdateStationButtons(
        IReadOnlyList<DeviceApi.DeviceState> devices,
        IReadOnlyDictionary<string, DeviceApi.CommandFeedback> feedbacks)
    {
        foreach (var btn in stationButtons)
        {
            if (btn == null || btn.pick != LightPalette.Pick.None || btn.indicatorRenderer == null || btn.indicatorRenderer.sharedMaterial == null) continue;
            var mat = btn.indicatorRenderer.sharedMaterial;
            if (btn.isRefresh)
            {
                mat.color = new Color(0.18f, 0.32f, 0.50f);
                continue;
            }
            var dev = FindDevice(devices, btn.deviceId, btn.deviceKind);
            var fb = LookupFeedback(dev, feedbacks);
            if (dev == null || !dev.online)
                mat.color = new Color(0.24f, 0.24f, 0.26f);
            else if (fb != null && fb.inFlight && fb.desiredOn == btn.desiredOn)
                mat.color = new Color(0.75f, 0.55f, 0.12f);
            else if (dev.hasObservedOn && dev.observedOn == btn.desiredOn)
                mat.color = btn.desiredOn ? new Color(0.16f, 0.58f, 0.28f) : new Color(0.45f, 0.20f, 0.20f);
            else
                mat.color = new Color(0.18f, 0.22f, 0.28f);
        }
    }

    // ---------- Descoberta na cena e construção da estação 3D ----------

    void DiscoverFrameLights()
    {
        frameLights.Clear();
        foreach (var l in FindObjectsByType<Light>(FindObjectsSortMode.None))
            if (l.name == "FrameLight" || l.name == "FrameLight2") frameLights.Add(l);
    }

    void DiscoverSceneBindings()
    {
        sceneBindings.Clear();
        foreach (var bp in FindObjectsByType<BlenderProps>(FindObjectsSortMode.None))
        {
            if (string.IsNullOrWhiteSpace(bp.deviceId)) continue;
            var lights = bp.GetComponentsInChildren<Light>(true);
            var bulbs = bp.GetComponentsInChildren<Renderer>(true)
                .Where(r => r.name.IndexOf("Bulb", StringComparison.OrdinalIgnoreCase) >= 0)
                .ToArray();
            var rotors = bp.GetComponentsInChildren<Transform>(true)
                .Where(t => t != bp.transform && t.name.IndexOf("Rotor", StringComparison.OrdinalIgnoreCase) >= 0)
                .ToArray();
            sceneBindings.Add(new SceneDeviceBinding
            {
                deviceId = bp.deviceId.Trim(),
                root = bp.transform,
                lights = lights,
                bulbRenderers = bulbs,
                rotors = rotors,
            });
        }
    }

    void TryBuildDeskStation()
    {
        if (stationRoot != null) return;
        var anchor = FindTransformByName("Twin_DeskAnchor");
        if (anchor == null) return;

        var spawn = FindTransformByName("Lobby_Spawn");
        Vector3 toVisitor = spawn != null
            ? Vector3.ProjectOnPlane(spawn.position - anchor.position, Vector3.up).normalized
            : Vector3.forward;
        if (toVisitor.sqrMagnitude < 1e-4f) toVisitor = Vector3.forward;

        // +Z aponta para o interior da secretária (direção do olhar do visitante); -Z fica virado para o visitante.
        stationRoot = new GameObject("TwinControlStation");
        stationRoot.transform.SetPositionAndRotation(anchor.position, Quaternion.LookRotation(-toVisitor, Vector3.up));

        var font = Resources.GetBuiltinResource<Font>("LegacyRuntime.ttf");

        // 1. Monitor 3D central
        var monitor = new GameObject("TwinMonitor");
        monitor.transform.SetParent(stationRoot.transform, false);
        monitor.transform.localPosition = new Vector3(0f, 0.25f, 0.08f);
        monitor.transform.localRotation = Quaternion.Euler(16f, 0f, 0f);

        Primitive(PrimitiveType.Cube, "Stand", monitor.transform, new Vector3(0f, -0.20f, 0.03f), new Vector3(0.14f, 0.16f, 0.05f), ColorMat(new Color(0.12f, 0.12f, 0.14f)), false);
        Primitive(PrimitiveType.Cube, "Bezel", monitor.transform, new Vector3(0f, 0f, 0.015f), new Vector3(0.76f, 0.44f, 0.02f), ColorMat(new Color(0.07f, 0.08f, 0.10f)), false);
        Primitive(PrimitiveType.Quad, "Screen", monitor.transform, new Vector3(0f, 0f, 0.004f), new Vector3(0.72f, 0.40f, 1f), UnlitMat(new Color(0.05f, 0.07f, 0.10f)), false);

        var textGo = new GameObject("StatusText");
        textGo.transform.SetParent(monitor.transform, false);
        textGo.transform.localPosition = new Vector3(-0.33f, 0.17f, 0f);
        monitorText = textGo.AddComponent<TextMesh>();
        monitorText.font = font;
        textGo.GetComponent<MeshRenderer>().sharedMaterial = font.material;
        monitorText.fontSize = 48;
        monitorText.characterSize = 0.0042f;
        monitorText.anchor = TextAnchor.UpperLeft;
        monitorText.color = new Color(0.92f, 0.96f, 1f);

        // Faixas de cor, branco e brilho na metade de baixo do ecrã: aponta-se para o valor pretendido.
        lightPicks = new GameObject("LightPicks");
        lightPicks.transform.SetParent(monitor.transform, false);
        CreatePick("Cor", LightPalette.Pick.Color, new Vector3(-0.13f, -0.115f, 0f), new Vector2(0.42f, 0.13f), font);
        CreatePick("Branco", LightPalette.Pick.White, new Vector3(0.22f, -0.077f, 0f), new Vector2(0.24f, 0.045f), font);
        CreatePick("Brilho", LightPalette.Pick.Brightness, new Vector3(0.22f, -0.157f, 0f), new Vector2(0.24f, 0.045f), font);
        lightPicks.SetActive(false);

        // 2. Candeeiro virtual (esquerda) + LED de estado + PointLight de área
        var lamp = new GameObject("VirtualLamp");
        lamp.transform.SetParent(stationRoot.transform, false);
        lamp.transform.localPosition = new Vector3(-0.56f, 0f, 0.06f);
        Primitive(PrimitiveType.Cylinder, "Base", lamp.transform, new Vector3(0f, 0.015f, 0f), new Vector3(0.14f, 0.015f, 0.14f), ColorMat(new Color(0.18f, 0.18f, 0.2f)), false);
        Primitive(PrimitiveType.Cylinder, "Stem", lamp.transform, new Vector3(0f, 0.16f, 0f), new Vector3(0.02f, 0.15f, 0.02f), ColorMat(new Color(0.35f, 0.35f, 0.38f)), false);
        virtualLampBulbMat = ColorMat(new Color(0.32f, 0.34f, 0.38f));
        Primitive(PrimitiveType.Sphere, "Bulb", lamp.transform, new Vector3(0f, 0.33f, 0f), new Vector3(0.11f, 0.11f, 0.11f), virtualLampBulbMat, false);
        lampLedMat = ColorMat(Color.gray);
        Primitive(PrimitiveType.Sphere, "StatusLed", lamp.transform, new Vector3(0f, 0.032f, -0.055f), new Vector3(0.022f, 0.022f, 0.022f), lampLedMat, false);

        var lightGo = new GameObject("LampLight");
        lightGo.transform.SetParent(lamp.transform, false);
        lightGo.transform.localPosition = new Vector3(0f, 0.36f, 0f);
        virtualLampLight = lightGo.AddComponent<Light>();
        virtualLampLight.type = LightType.Point;
        virtualLampLight.range = 8f;
        virtualLampLight.intensity = LampIntensity;
        virtualLampLight.color = DefaultLampColor;
        virtualLampLight.shadows = LightShadows.None;
        virtualLampLight.enabled = false;

        // 3. Ventoinha virtual (direita) + LED de estado + rotor animado
        var fan = new GameObject("VirtualFan");
        fan.transform.SetParent(stationRoot.transform, false);
        fan.transform.localPosition = new Vector3(0.56f, 0f, 0.06f);
        Primitive(PrimitiveType.Cylinder, "Base", fan.transform, new Vector3(0f, 0.015f, 0f), new Vector3(0.14f, 0.015f, 0.14f), ColorMat(new Color(0.18f, 0.18f, 0.2f)), false);
        Primitive(PrimitiveType.Cylinder, "Post", fan.transform, new Vector3(0f, 0.15f, 0f), new Vector3(0.025f, 0.14f, 0.025f), ColorMat(new Color(0.3f, 0.3f, 0.34f)), false);
        Primitive(PrimitiveType.Sphere, "Motor", fan.transform, new Vector3(0f, 0.30f, 0.01f), new Vector3(0.07f, 0.07f, 0.08f), ColorMat(new Color(0.22f, 0.22f, 0.26f)), false);
        fanLedMat = ColorMat(Color.gray);
        Primitive(PrimitiveType.Sphere, "StatusLed", fan.transform, new Vector3(0f, 0.032f, -0.055f), new Vector3(0.022f, 0.022f, 0.022f), fanLedMat, false);

        var blades = new GameObject("Blades");
        blades.transform.SetParent(fan.transform, false);
        blades.transform.localPosition = new Vector3(0f, 0.30f, -0.04f);
        var bladeMat = ColorMat(new Color(0.72f, 0.78f, 0.85f));
        for (int i = 0; i < 3; i++)
        {
            var arm = new GameObject($"Blade_{i}");
            arm.transform.SetParent(blades.transform, false);
            arm.transform.localRotation = Quaternion.Euler(0f, 0f, i * 120f);
            Primitive(PrimitiveType.Cube, "Fin", arm.transform, new Vector3(0f, 0.065f, 0f), new Vector3(0.032f, 0.11f, 0.008f), bladeMat, false);
        }
        virtualFanBlades = blades.transform;

        // 4. Sensor de temperatura 3D (entre o candeeiro e o monitor, com barra térmica + leitura + LED)
        var sensor = new GameObject("VirtualSensor");
        sensor.transform.SetParent(stationRoot.transform, false);
        sensor.transform.localPosition = new Vector3(-0.44f, 0f, -0.06f);
        Primitive(PrimitiveType.Cube, "Housing", sensor.transform, new Vector3(0f, 0.11f, 0f), new Vector3(0.11f, 0.22f, 0.042f), ColorMat(new Color(0.12f, 0.14f, 0.18f)), false);
        Primitive(PrimitiveType.Cube, "BarTrack", sensor.transform, new Vector3(0f, 0.10f, -0.022f), new Vector3(0.030f, 0.145f, 0.006f), ColorMat(new Color(0.05f, 0.06f, 0.08f)), false);
        sensorBarMat = ColorMat(new Color(0.25f, 0.75f, 0.45f));
        var barGo = Primitive(PrimitiveType.Cube, "BarFill", sensor.transform, new Vector3(0f, 0.06f, -0.024f), new Vector3(0.024f, 0.06f, 0.012f), sensorBarMat, false);
        sensorBarFill = barGo.transform;
        sensorBarFill.gameObject.SetActive(false);

        sensorLedMat = ColorMat(Color.gray);
        Primitive(PrimitiveType.Sphere, "StatusLed", sensor.transform, new Vector3(0.034f, 0.195f, -0.022f), new Vector3(0.018f, 0.018f, 0.018f), sensorLedMat, false);

        var svGo = new GameObject("SensorReadout");
        svGo.transform.SetParent(sensor.transform, false);
        svGo.transform.localPosition = new Vector3(0f, 0.255f, -0.02f);
        sensorValueText = svGo.AddComponent<TextMesh>();
        sensorValueText.font = font;
        svGo.GetComponent<MeshRenderer>().sharedMaterial = font.material;
        sensorValueText.fontSize = 36;
        sensorValueText.characterSize = 0.0038f;
        sensorValueText.anchor = TextAnchor.LowerCenter;
        sensorValueText.alignment = TextAlignment.Center;
        sensorValueText.color = new Color(0.92f, 0.96f, 1f);
        sensorValueText.text = "-- °C";

        // 5. Botões 3D explícitos na borda frontal da secretária
        CreateDeskButton("Luz ON", "light", true, false, new Vector3(-0.50f, 0.04f, -0.22f), font);
        CreateDeskButton("Luz OFF", "light", false, false, new Vector3(-0.25f, 0.04f, -0.22f), font);
        CreateDeskButton("Vent. ON", "fan", true, false, new Vector3(0.00f, 0.04f, -0.22f), font);
        CreateDeskButton("Vent. OFF", "fan", false, false, new Vector3(0.25f, 0.04f, -0.22f), font);
        CreateDeskButton("Atualizar", null, false, true, new Vector3(0.50f, 0.04f, -0.22f), font);
    }

    void CreatePick(string label, LightPalette.Pick pick, Vector3 center, Vector2 size, Font font)
    {
        var mat = new Material(Shader.Find("Unlit/Texture")) { mainTexture = LightPalette.Texture(pick) };
        var quad = Primitive(PrimitiveType.Quad, $"Pick_{label}", lightPicks.transform, center, new Vector3(size.x, size.y, 1f), mat, false);
        quad.AddComponent<BoxCollider>().size = new Vector3(1f, 1f, 0.01f);
        var target = quad.AddComponent<DeviceControlTarget>();
        target.deviceKind = "light";
        target.pick = pick;
        target.label = label;

        var tGo = new GameObject($"Label_{label}");
        tGo.transform.SetParent(lightPicks.transform, false);
        tGo.transform.localPosition = center + new Vector3(-size.x / 2f, size.y / 2f + 0.002f, 0f);
        var tm = tGo.AddComponent<TextMesh>();
        tm.font = font;
        tGo.GetComponent<MeshRenderer>().sharedMaterial = font.material;
        tm.fontSize = 48;
        tm.characterSize = 0.0036f;
        tm.anchor = TextAnchor.LowerLeft;
        tm.color = new Color(0.92f, 0.96f, 1f);
        tm.text = label;
    }

    void CreateDeskButton(string label, string kind, bool desiredOn, bool isRefresh, Vector3 localPos, Font font)
    {
        var go = new GameObject($"Btn_{label}");
        go.transform.SetParent(stationRoot.transform, false);
        go.transform.localPosition = localPos;
        go.transform.localRotation = Quaternion.Euler(35f, 0f, 0f);

        var mat = ColorMat(new Color(0.18f, 0.22f, 0.28f));
        var pad = Primitive(PrimitiveType.Cube, "Cap", go.transform, Vector3.zero, new Vector3(0.21f, 0.085f, 0.025f), mat, true);
        var target = pad.AddComponent<DeviceControlTarget>();
        target.deviceKind = kind;
        target.desiredOn = desiredOn;
        target.isRefresh = isRefresh;
        target.label = label;
        target.indicatorRenderer = pad.GetComponent<Renderer>();
        stationButtons.Add(target);

        var tGo = new GameObject("Label");
        tGo.transform.SetParent(go.transform, false);
        tGo.transform.localPosition = new Vector3(0f, 0f, -0.015f);
        var tm = tGo.AddComponent<TextMesh>();
        tm.font = font;
        tGo.GetComponent<MeshRenderer>().sharedMaterial = font.material;
        tm.fontSize = 42;
        tm.characterSize = 0.0042f;
        tm.anchor = TextAnchor.MiddleCenter;
        tm.alignment = TextAlignment.Center;
        tm.color = Color.white;
        tm.text = label;
    }

    // ---------- Helpers puros de projeção e aparência ----------

    static DeviceApi.CommandFeedback LookupFeedback(
        DeviceApi.DeviceState dev,
        IReadOnlyDictionary<string, DeviceApi.CommandFeedback> feedbacks)
    {
        if (dev == null || feedbacks == null) return null;
        if (!string.IsNullOrEmpty(dev.id) && feedbacks.TryGetValue(dev.id, out var byId)) return byId;
        if (!string.IsNullOrEmpty(dev.kind) && feedbacks.TryGetValue(dev.kind, out var byKind)) return byKind;
        return null;
    }

    static DeviceApi.DeviceState FindDevice(IReadOnlyList<DeviceApi.DeviceState> devices, string deviceId, string kind)
    {
        if (devices == null) return null;
        if (!string.IsNullOrEmpty(deviceId))
            return devices.FirstOrDefault(d => d.id == deviceId);
        if (!string.IsNullOrEmpty(kind))
            return devices.FirstOrDefault(d => d.kind == kind);
        return null;
    }

    static IndicatorMode ResolveActuatorIndicator(DeviceApi.DeviceState dev, DeviceApi.CommandFeedback fb)
    {
        if (dev == null) return IndicatorMode.Unknown;
        if (!dev.online) return IndicatorMode.Offline;
        if (fb != null && fb.inFlight) return IndicatorMode.Pending;
        if (fb != null && (fb.status == "failed" || fb.status == "timeout")) return IndicatorMode.Error;
        if (!dev.hasObservedOn) return IndicatorMode.Unknown;
        return dev.observedOn ? IndicatorMode.ConfirmedOn : IndicatorMode.ConfirmedOff;
    }

    static IndicatorMode ResolveSensorIndicator(DeviceApi.DeviceState sensor, bool hasTemp)
    {
        if (sensor == null) return IndicatorMode.Unknown;
        if (!sensor.online) return IndicatorMode.Offline;
        return hasTemp ? IndicatorMode.ConfirmedOn : IndicatorMode.Unknown;
    }

    static string FormatActuatorStatus(DeviceApi.DeviceState dev, DeviceApi.CommandFeedback fb)
    {
        if (dev == null) return "Indisponível";
        string obs = !dev.online ? "Offline"
            : !dev.hasObservedOn ? "Sem estado"
            : (dev.observedOn ? "LIGADA" : "DESLIGADA");
        string cmd = fb != null && !string.IsNullOrEmpty(fb.message) ? $" [{fb.message}]" : "";
        return $"{obs}{cmd}";
    }

    static string BuildMonitorSummary(Snapshot snap, int totalDevices, string connectionError, bool loading)
    {
        var sb = new StringBuilder();
        sb.AppendLine("ZONA FÍSICA · GÉMEO DIGITAL");
        if (!string.IsNullOrEmpty(connectionError))
        {
            sb.AppendLine("Servidor: sem ligação");
            sb.AppendLine(Truncate(connectionError, 34));
            return sb.ToString().TrimEnd();
        }
        if (totalDevices == 0)
        {
            sb.AppendLine(loading ? "A ligar ao servidor…" : "Sem dispositivos registados.");
            return sb.ToString().TrimEnd();
        }
        if (snap.sensorKnown)
        {
            sb.AppendLine($"Temp: {snap.temperatureDisplay} ({(snap.sensorOnline ? "Online" : "Offline")})");
            string intPart = snap.hasReadingInterval ? $" · Int.: {snap.readingIntervalSeconds} s" : "";
            sb.AppendLine($"Leitura: {snap.temperatureTimestamp}{intPart}");
        }
        if (snap.lightDeviceId != null) sb.AppendLine($"Luz: {snap.lightStatusText}");
        if (snap.lightLook != null) sb.AppendLine($"Cor e brilho: {snap.lightLook.Describe()}");
        if (snap.fanDeviceId != null) sb.AppendLine($"Vent.: {snap.fanStatusText}");
        sb.AppendLine(snap.lightLook != null ? "Toca numa cor ou num botão." : "Olha/toca num botão abaixo.");
        return sb.ToString().TrimEnd();
    }

    static void ApplyBulbMaterial(Material mat, bool on, LightLook look = null)
    {
        if (mat == null) return;
        if (on)
        {
            mat.color = look?.ToColor() ?? new Color(1f, 0.94f, 0.72f);
            mat.EnableKeyword("_EMISSION");
            mat.SetColor("_EmissionColor", (look?.ToColor() ?? new Color(1f, 0.88f, 0.55f)) * 2.2f);
        }
        else
        {
            mat.color = new Color(0.32f, 0.34f, 0.38f);
            mat.DisableKeyword("_EMISSION");
            mat.SetColor("_EmissionColor", Color.black);
        }
    }

    static void ApplyIndicatorColor(Material mat, IndicatorMode mode)
    {
        if (mat == null) return;
        Color c;
        bool emit = true;
        switch (mode)
        {
            case IndicatorMode.ConfirmedOn: c = new Color(0.20f, 0.92f, 0.42f); break;
            case IndicatorMode.ConfirmedOff: c = new Color(0.28f, 0.36f, 0.44f); emit = false; break;
            case IndicatorMode.Pending: c = new Color(0.95f, 0.72f, 0.16f); break;
            case IndicatorMode.Error:
            case IndicatorMode.Offline: c = new Color(0.92f, 0.24f, 0.22f); break;
            default: c = new Color(0.35f, 0.35f, 0.38f); emit = false; break;
        }
        mat.color = c;
        if (emit)
        {
            mat.EnableKeyword("_EMISSION");
            mat.SetColor("_EmissionColor", c * 1.4f);
        }
        else
        {
            mat.DisableKeyword("_EMISSION");
            mat.SetColor("_EmissionColor", Color.black);
        }
    }

    static Color TemperatureColor(float normalized) =>
        normalized < 0.5f
            ? Color.Lerp(new Color(0.22f, 0.62f, 0.95f), new Color(0.26f, 0.84f, 0.48f), normalized * 2f)
            : Color.Lerp(new Color(0.26f, 0.84f, 0.48f), new Color(0.95f, 0.38f, 0.22f), (normalized - 0.5f) * 2f);

    static Transform FindTransformByName(string exactName)
    {
        foreach (var t in FindObjectsByType<Transform>(FindObjectsSortMode.None))
            if (t.name == exactName) return t;
        return null;
    }

    static GameObject Primitive(PrimitiveType type, string name, Transform parent, Vector3 localPos, Vector3 localScale, Material mat, bool keepCollider)
    {
        var go = GameObject.CreatePrimitive(type);
        go.name = name;
        go.transform.SetParent(parent, false);
        go.transform.localPosition = localPos;
        go.transform.localScale = localScale;
        if (!keepCollider)
        {
            var col = go.GetComponent<Collider>();
            if (col != null) Destroy(col);
        }
        go.GetComponent<Renderer>().sharedMaterial = mat;
        return go;
    }

    static Material ColorMat(Color color)
    {
        var shader = Shader.Find("Standard") ?? Shader.Find("Unlit/Color");
        return new Material(shader) { color = color };
    }

    static Material UnlitMat(Color color)
    {
        var shader = Shader.Find("Unlit/Color") ?? Shader.Find("Standard");
        return new Material(shader) { color = color };
    }

    static string Truncate(string s, int max) =>
        string.IsNullOrEmpty(s) || s.Length <= max ? s : s.Substring(0, max - 1) + "…";
}
