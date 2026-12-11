using UnityEngine;

/// <summary>
/// Modo RV para óculos tipo Cardboard (T122/T123): ecrã dividido em dois olhos e cabeça seguida pelo giroscópio.
/// Liga-se ao abrir pela app com o extra "vr" = true, pelo botão "Modo RV" ou pelo botão Menu do comando.
/// shortcut: sem correção da distorção das lentes nem perfil do visor (QR do Cardboard); passar ao Cardboard XR
/// Plugin da Google se as linhas direitas parecerem curvas nos óculos usados.
/// </summary>
public class VrMode : MonoBehaviour
{
    public Camera mono, left, right;
    public Transform head;

    public static bool Active { get; private set; }
    public static VrMode Instance { get; private set; }

    Quaternion offset = Quaternion.identity;
    float recenterAt = -1f, labelUntil = -1f;

    /// <summary>Distância entre os centros das duas imagens, em mm (0 = cada olho ocupa metade do ecrã, como antes).
    /// Deve coincidir com a distância entre as lentes do visor; se se vê a dobrar, experimentar outro modo.</summary>
    static readonly int[] LensMm = { 0, 56, 60, 63, 66, 70 };
    const string PrefKey = "vr_lens_mode";
    public static int Mode { get; private set; }
    public static string ModeLabel => LensMm[Mode] == 0 ? "Ajuste RV: metade" : $"Ajuste RV: {LensMm[Mode]} mm";

    void Awake()
    {
        Instance = this;
        Mode = Mathf.Clamp(PlayerPrefs.GetInt(PrefKey, 3), 0, LensMm.Length - 1);
        Set(LaunchedInVr());
    }

    public void Set(bool on)
    {
        Active = on;
        mono.enabled = !on;
        left.enabled = right.enabled = on;
        Input.gyro.enabled = on;
        Screen.sleepTimeout = on ? SleepTimeout.NeverSleep : SleepTimeout.SystemSetting;
        head.localRotation = Quaternion.identity;
        recenterAt = on ? Time.unscaledTime + 0.3f : -1f;  // o giroscópio só tem leitura válida passado um instante
        ApplyLens();
    }

    /// <summary>Passa ao modo seguinte de distância entre lentes e guarda-o.</summary>
    public void NextMode()
    {
        Mode = (Mode + 1) % LensMm.Length;
        PlayerPrefs.SetInt(PrefKey, Mode);
        ApplyLens();
        labelUntil = Time.unscaledTime + 2.5f;
    }

    /// <summary>Centra a imagem de cada olho por baixo da sua lente (o que causa a visão dupla é estarem afastadas demais).</summary>
    void ApplyLens()
    {
        // shortcut: Screen.dpi pode vir errado nalguns telemóveis; nesse caso usa-se 150 mm e afina-se pelos modos.
        float widthMm = Screen.dpi > 0 ? Screen.width / Screen.dpi * 25.4f : 150f;
        float sep = LensMm[Mode] == 0 ? 0.5f : Mathf.Clamp(LensMm[Mode] / widthMm, 0.2f, 0.5f);
        float cx = 0.5f - sep / 2f;               // centro do olho esquerdo, em fração da largura
        float hw = Mathf.Min(cx, 0.5f - cx);      // meia-largura máxima sem passar para o outro olho
        left.rect = new Rect(cx - hw, 0, 2 * hw, 1);
        right.rect = new Rect(1f - cx - hw, 0, 2 * hw, 1);
    }

    void OnGUI()
    {
        if (!Active || Time.unscaledTime > labelUntil) return;
        var style = new GUIStyle(GUI.skin.label) { fontSize = Screen.height / 18, alignment = TextAnchor.MiddleCenter };
        foreach (var eye in new[] { left, right })  // o mesmo texto no centro de cada olho, para se ler nos óculos
        {
            var r = eye.pixelRect;
            GUI.Label(new Rect(r.x, Screen.height * 0.6f, r.width, Screen.height * 0.15f), ModeLabel, style);
        }
    }

    /// <summary>A direção para onde a pessoa olha passa a ser a frente do corpo.</summary>
    public void Recenter() => offset = Quaternion.Euler(0f, -Gyro().eulerAngles.y, 0f);

    void LateUpdate()
    {
        if (!Active || !SystemInfo.supportsGyroscope) return;
        if (recenterAt > 0 && Time.unscaledTime >= recenterAt) { Recenter(); recenterAt = -1f; }
        head.localRotation = offset * Gyro();
    }

    /// <summary>Atitude do telemóvel (paisagem à esquerda, como o Unity está fixo) em coordenadas do Unity.</summary>
    static Quaternion Gyro()
    {
        var q = Input.gyro.attitude;
        return Quaternion.Euler(90f, 0f, 0f) * new Quaternion(q.x, q.y, -q.z, -q.w);
    }

    static bool LaunchedInVr()
    {
#if UNITY_ANDROID && !UNITY_EDITOR
        using var player = new AndroidJavaClass("com.unity3d.player.UnityPlayer");
        using var activity = player.GetStatic<AndroidJavaObject>("currentActivity");
        using var intent = activity.Call<AndroidJavaObject>("getIntent");
        return intent != null && intent.Call<bool>("getBooleanExtra", "vr", false);
#else
        return false;
#endif
    }
}
