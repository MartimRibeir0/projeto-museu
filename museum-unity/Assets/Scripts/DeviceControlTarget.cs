using UnityEngine;

/// <summary>
/// Alvo interativo 3D no museu (ex.: botões do terminal do gémeo digital na secretária da entrada).
/// Detetado por MuseumInteraction via Raycast, tanto em modo normal (toque/clique) como em RV (retícula + gatilho/A).
/// </summary>
public class DeviceControlTarget : MonoBehaviour
{
    [Tooltip("Tipo de dispositivo alvo (\"light\" ou \"fan\"), usado se deviceId estiver vazio.")]
    public string deviceKind;

    [Tooltip("ID explícito do dispositivo (opcional; se vazio, resolve pelo deviceKind).")]
    public string deviceId;

    [Tooltip("Estado pretendido explícito (sem toggle cego): true = ligar, false = desligar.")]
    public bool desiredOn;

    [Tooltip("Se true, força atualização imediata dos estados e leituras em vez de enviar comando.")]
    public bool isRefresh;

    [Tooltip("Etiqueta legível para feedback visual.")]
    public string label;

    public Renderer indicatorRenderer;

    [Tooltip("Faixa de cor/branco/brilho: o valor pedido depende do ponto apontado.")]
    public LightPalette.Pick pick;

    /// <summary>Último ponto apontado na faixa (0-1, origem em baixo à esquerda).</summary>
    public Vector2 PickedUv { get; private set; }

    public void Activate(Vector3 worldPoint)
    {
        var local = transform.InverseTransformPoint(worldPoint);
        PickedUv = new Vector2(Mathf.Clamp01(local.x + 0.5f), Mathf.Clamp01(local.y + 0.5f));
        MuseumDeviceController.Instance?.TriggerTarget(this);
    }
}
