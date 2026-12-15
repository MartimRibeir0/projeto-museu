using UnityEngine;
using UnityEngine.InputSystem;

/// <summary>
/// Corpo do visitante na 1.ª pessoa: o modelo Resources/Visitor.fbx (feito no Blender, blender/visitor.blend: manequim
/// com camisola, calças e sapatos, esqueleto de 20 ossos). As pernas andam ao ritmo do movimento; com comando, os
/// braços (IK de dois ossos) seguram-no à frente do peito. Olhando para baixo vê-se o comando Xbox (sticks e botões
/// mexem-se) ou o telemóvel-comando com o ecrã igual ao site (Resources/remote.html): sticks, botões e onde se carrega.
/// O corpo fica na camada das molduras (6): é a única com luz em tempo real (a do museu é cozida).
/// Junta-se sozinho ao Player (FirstPersonTouch) ao carregar a cena: não é preciso refazer a cena no MuseumSetup.
/// </summary>
public class FirstPersonBody : MonoBehaviour
{
    const int LitLayer = 6;                     // = MuseumSetup.FrameLayer
    const float Stride = 1.4f;
    const float LeanBack = 25f;                 // graus                  // m andados por ciclo completo (dois passos)
    static readonly Vector3 BodyOffset = new Vector3(0f, 0f, -0.09f);  // olhos à frente do pescoço, como no corpo real
    static readonly Vector3 Hold = new Vector3(0f, 1.2f, 0.24f);       // centro do comando, relativo ao Player
    const float DeviceScale = 1.6f;  // maior que o real: no ecrã do telemóvel tem de se ler o comando
    static readonly Vector3 Eye = new Vector3(0f, 1.6f, 0f);           // = MuseumSetup.Eye

    Shader unlit;
    Material textMaterial;
    Transform model;
    Transform[] thigh = new Transform[2], shin = new Transform[2], upperArm = new Transform[2], forearm = new Transform[2], hand = new Transform[2];
    Transform hips, spine;
    Transform[] bones;
    Quaternion[] rest;
    Transform device, xbox, phone;
    Vector3 lastPos;
    float phase, amount;

    // Xbox: sticks que inclinam e botões que acendem.
    Transform xStickL, xStickR;
    Renderer xA, xB, xX, xY;
    // Telemóvel: bolinhas dos sticks e botões do site.
    Transform pKnobL, pKnobR;
    Renderer pA, pB, pMenu, pView;
    float flashA, flashB, flashMenu, flashView;
    const float PhoneKnobRange = 0.016f;

    [RuntimeInitializeOnLoadMethod(RuntimeInitializeLoadType.AfterSceneLoad)]
    static void Attach()
    {
        var player = FindFirstObjectByType<FirstPersonTouch>();
        if (player != null && player.GetComponent<FirstPersonBody>() == null) player.gameObject.AddComponent<FirstPersonBody>();
    }

    void Start()
    {
        unlit = Shader.Find("Unlit/Color");  // vai no build: o material da mira (M_Reticle) usa-o
        var font = Resources.GetBuiltinResource<Font>("LegacyRuntime.ttf");
        textMaterial = new Material(font.material);
        var builder = FindFirstObjectByType<MuseumBuilder>();
        if (builder != null && builder.textShader != null) textMaterial.shader = builder.textShader;
        Font.textureRebuilt += f => { if (f == font && textMaterial != null) textMaterial.mainTexture = f.material.mainTexture; };

        var prefab = Resources.Load<GameObject>("Visitor");
        if (prefab == null) { Debug.LogWarning("[FirstPersonBody] falta Resources/Visitor.fbx"); enabled = false; return; }
        model = Instantiate(prefab, transform).transform;
        model.localPosition = BodyOffset;
        model.localRotation = Quaternion.identity;
        foreach (var t in model.GetComponentsInChildren<Transform>(true)) t.gameObject.layer = LitLayer;
        foreach (var r in model.GetComponentsInChildren<SkinnedMeshRenderer>(true))
        {
            r.updateWhenOffscreen = true;  // os limites da malha não acompanham os ossos: sem isto some-se ao olhar para baixo
            r.shadowCastingMode = UnityEngine.Rendering.ShadowCastingMode.Off;
        }
        Transform Bone(string n)
        {
            foreach (var t in model.GetComponentsInChildren<Transform>(true)) if (t.name == n) return t;
            throw new System.Exception($"Visitor.fbx sem o osso {n}");
        }
        Bone("Neck").localScale = Vector3.one * 1e-4f;  // a câmara está dentro do pescoço: fecha-se para não se ver por dentro
        for (int i = 0; i < 2; i++)
        {
            string s = i == 0 ? "L" : "R";  // i = 0: lado esquerdo (x < 0); o export FBX põe o .L do Blender em x < 0
            thigh[i] = Bone($"Thigh.{s}"); shin[i] = Bone($"Shin.{s}");
            upperArm[i] = Bone($"UpperArm.{s}"); forearm[i] = Bone($"Forearm.{s}"); hand[i] = Bone($"Hand.{s}");
        }
        hips = Bone("Hips"); spine = Bone("Spine");
        bones = new[] { hips, spine, thigh[0], thigh[1], shin[0], shin[1], upperArm[0], upperArm[1], forearm[0], forearm[1], hand[0], hand[1] };
        rest = System.Array.ConvertAll(bones, b => b.localRotation);

        device = Pivot(transform, Hold);
        device.localScale = Vector3.one * DeviceScale;
        xbox = BuildXbox(device);
        phone = BuildPhone(device);
        lastPos = transform.position;
    }

    void LateUpdate()
    {
        if (device == null) return;
        // Velocidade real (inclui colisões): para a frente avança o ciclo, para trás recua-o.
        Vector3 delta = transform.position - lastPos;
        lastPos = transform.position;
        delta.y = 0f;
        float dt = Mathf.Max(Time.deltaTime, 1e-4f);
        float speed = delta.magnitude / dt;
        float sign = Vector3.Dot(delta, transform.forward) < -0.001f ? -1f : 1f;
        amount = Mathf.MoveTowards(amount, Mathf.Clamp01(speed / 2.5f), dt * 4f);
        phase += sign * speed * dt * (2f * Mathf.PI / Stride);

        for (int k = 0; k < bones.Length; k++) bones[k].localRotation = rest[k];  // sem Animator: parte-se sempre da pose de repouso
        Vector3 right = transform.right;
        // Tronco inclinado para trás: a olhar para baixo vêem-se as pernas e os pés, e não só a barriga (truque dos jogos na 1.ª pessoa).
        // Inclina-se nas ancas e endireitam-se as coxas, para as pernas continuarem a direito.
        hips.rotation = Quaternion.AngleAxis(-LeanBack, right) * hips.rotation;
        for (int i = 0; i < 2; i++) thigh[i].rotation = Quaternion.AngleAxis(LeanBack, right) * thigh[i].rotation;
        for (int i = 0; i < 2; i++)
        {
            float p = phase + i * Mathf.PI;  // pernas em oposição
            thigh[i].rotation = Quaternion.AngleAxis(-Mathf.Sin(p) * 28f * amount, right) * thigh[i].rotation;
            shin[i].rotation = Quaternion.AngleAxis(Mathf.Max(0f, Mathf.Cos(p)) * 50f * amount, right) * shin[i].rotation;
        }

        var pad = Gamepad.current;
        var remote = RemotePad.Instance;
        bool useXbox = pad != null, usePhone = !useXbox && remote != null && remote.Connected;
        xbox.gameObject.SetActive(useXbox);
        phone.gameObject.SetActive(usePhone);
        if (!useXbox && !usePhone)
        {
            // Braços soltos: balançam ao contrário das pernas.
            for (int i = 0; i < 2; i++)
                upperArm[i].rotation = Quaternion.AngleAxis(Mathf.Sin(phase + i * Mathf.PI) * 16f * amount, right) * upperArm[i].rotation;
            return;
        }

        // Comando à frente do peito, virado para os olhos, a balançar com os passos.
        device.localPosition = Hold + Vector3.up * (Mathf.Sin(2f * phase) * 0.008f * amount);
        device.localRotation = Quaternion.LookRotation(device.localPosition - Eye);

        float halfWidth = useXbox ? 0.07f : 0.075f;  // no espaço do comando (antes da escala)
        for (int i = 0; i < 2; i++)
        {
            float s = i == 0 ? -1f : 1f;
            // Agarra pelos lados e por trás (+Z do comando é o lado de lá do ecrã): as mãos não tapam o que se lê.
            Vector3 grip = device.TransformPoint(new Vector3(s * (halfWidth + 0.004f), -0.005f, 0.02f));
            Vector3 wrist = device.TransformPoint(new Vector3(s * (halfWidth + 0.055f), -0.05f, 0.035f));
            Vector3 pole = transform.TransformDirection(new Vector3(s * 0.8f, -1f, -0.3f));     // cotovelos para baixo e para fora
            TwoBoneIk(upperArm[i], forearm[i], hand[i], wrist, pole);
            hand[i].rotation = Quaternion.FromToRotation(HandAxis(i), grip - hand[i].position) * hand[i].rotation;
        }

        if (useXbox) UpdateXbox(pad); else UpdatePhone(remote);
    }

    /// <summary>Eixo da mão (do pulso para os dedos) no mundo: o osso Hand aponta pelo seu Y, como todos os do Blender.</summary>
    Vector3 HandAxis(int i) => hand[i].up;

    /// <summary>IK analítico: põe o fim de b (início de c) em target, com o cotovelo para o lado de pole.</summary>
    static void TwoBoneIk(Transform a, Transform b, Transform c, Vector3 target, Vector3 pole)
    {
        Vector3 s = a.position;
        float l1 = Vector3.Distance(a.position, b.position), l2 = Vector3.Distance(b.position, c.position);
        Vector3 to = target - s;
        float d = Mathf.Clamp(to.magnitude, 0.01f, l1 + l2 - 1e-3f);
        Vector3 dir = to.normalized;
        float x = (l1 * l1 - l2 * l2 + d * d) / (2f * d), h = Mathf.Sqrt(Mathf.Max(0f, l1 * l1 - x * x));
        Vector3 side = Vector3.ProjectOnPlane(pole, dir).normalized;
        Vector3 elbow = s + dir * x + side * h;
        a.rotation = Quaternion.FromToRotation(b.position - s, elbow - s) * a.rotation;
        b.rotation = Quaternion.FromToRotation(c.position - b.position, s + dir * d - b.position) * b.rotation;
    }

    // ---------- Xbox ----------

    Transform BuildXbox(Transform parent)
    {
        var root = Pivot(parent, Vector3.zero);
        var dark = new Color(0.13f, 0.13f, 0.14f);
        Part(PrimitiveType.Cube, root, new Vector3(0f, 0.008f, 0f), new Vector3(0.13f, 0.06f, 0.035f), dark);
        for (int s = -1; s <= 1; s += 2)
        {
            var grip = Part(PrimitiveType.Capsule, root, new Vector3(s * 0.058f, -0.022f, 0.004f), new Vector3(0.045f, 0.035f, 0.035f), dark);
            grip.localRotation = Quaternion.Euler(0f, 0f, s * 20f);
        }
        Disc(root, new Vector3(0f, 0.022f, -0.018f), 0.016f, new Color(0.85f, 0.85f, 0.85f));  // botão Xbox
        xStickL = Stick(root, new Vector3(-0.04f, 0.016f, -0.018f));
        xStickR = Stick(root, new Vector3(0.022f, -0.012f, -0.018f));
        // D-pad
        Part(PrimitiveType.Cube, root, new Vector3(-0.022f, -0.012f, -0.019f), new Vector3(0.018f, 0.006f, 0.004f), new Color(0.25f, 0.25f, 0.27f));
        Part(PrimitiveType.Cube, root, new Vector3(-0.022f, -0.012f, -0.019f), new Vector3(0.006f, 0.018f, 0.004f), new Color(0.25f, 0.25f, 0.27f));
        // A em baixo, B à direita, X à esquerda, Y em cima (como no comando).
        Vector3 c = new Vector3(0.042f, 0.014f, -0.019f);
        xA = Disc(root, c + new Vector3(0f, -0.011f, 0f), 0.01f, new Color(0.2f, 0.6f, 0.2f)).GetComponent<Renderer>();
        xB = Disc(root, c + new Vector3(0.011f, 0f, 0f), 0.01f, new Color(0.7f, 0.15f, 0.12f)).GetComponent<Renderer>();
        xX = Disc(root, c + new Vector3(-0.011f, 0f, 0f), 0.01f, new Color(0.15f, 0.35f, 0.75f)).GetComponent<Renderer>();
        xY = Disc(root, c + new Vector3(0f, 0.011f, 0f), 0.01f, new Color(0.8f, 0.65f, 0.1f)).GetComponent<Renderer>();
        return root;
    }

    Transform Stick(Transform root, Vector3 pos)
    {
        Disc(root, pos, 0.022f, new Color(0.07f, 0.07f, 0.08f));
        var pivot = Pivot(root, pos);
        var cap = Part(PrimitiveType.Cylinder, pivot, new Vector3(0f, 0f, -0.006f), new Vector3(0.016f, 0.004f, 0.016f), new Color(0.2f, 0.2f, 0.22f));
        cap.localRotation = Quaternion.Euler(90f, 0f, 0f);
        return pivot;
    }

    void UpdateXbox(Gamepad pad)
    {
        Vector2 l = pad.leftStick.ReadValue(), r = pad.rightStick.ReadValue();
        xStickL.localRotation = Quaternion.Euler(l.y * 25f, l.x * 25f, 0f);
        xStickR.localRotation = Quaternion.Euler(r.y * 25f, r.x * 25f, 0f);
        Highlight(xA, pad.buttonSouth.isPressed);
        Highlight(xB, pad.buttonEast.isPressed);
        Highlight(xX, pad.buttonWest.isPressed);
        Highlight(xY, pad.buttonNorth.isPressed);
    }

    // ---------- Telemóvel com o site do comando ----------

    Transform BuildPhone(Transform parent)
    {
        var root = Pivot(parent, Vector3.zero);
        const float W = 0.155f, H = 0.07f, pad = 0.004f, gap = 0.003f, z = -0.0047f;
        Part(PrimitiveType.Cube, root, Vector3.zero, new Vector3(0.165f, 0.078f, 0.009f), new Color(0.05f, 0.05f, 0.06f));
        Quad(root, new Vector3(0f, 0f, z), new Vector2(W, H), Hex(0x111318));

        // Mesma grelha do site: stick | coluna do meio (30%) | stick.
        float mid = W * 0.3f, side = (W - 2 * pad - 2 * gap - mid) / 2f, h = H - 2 * pad;
        float lx = -W / 2 + pad + side / 2, rx = -lx;
        Quad(root, new Vector3(lx, 0f, z - 0.0002f), new Vector2(side, h), Hex(0x1b1e26));
        Quad(root, new Vector3(rx, 0f, z - 0.0002f), new Vector2(side, h), Hex(0x1b1e26));
        Text(root, "Andar", new Vector3(lx, h / 2 - 0.0065f, z - 0.0006f), 0.0062f, Hex(0x5d6373));
        Text(root, "Olhar / virar", new Vector3(rx, h / 2 - 0.0065f, z - 0.0006f), 0.0062f, Hex(0x5d6373));
        Disc(root, new Vector3(lx, -0.003f, z - 0.0003f), 0.038f, Hex(0x3a3f4d));
        Disc(root, new Vector3(rx, -0.003f, z - 0.0003f), 0.038f, Hex(0x3a3f4d));
        pKnobL = Disc(root, new Vector3(lx, -0.003f, z - 0.0005f), 0.017f, Hex(0x4b6bfb));
        pKnobR = Disc(root, new Vector3(rx, -0.003f, z - 0.0005f), 0.017f, Hex(0x4b6bfb));

        float statusH = 0.009f, bh = (h - statusH - 4 * gap) / 4f, y = h / 2 - statusH;
        Text(root, "Ligado ao museu", new Vector3(0f, y + statusH / 2, z - 0.0006f), 0.0048f, Hex(0x7bd88f));
        Renderer Button(string label, int color)
        {
            y -= gap + bh / 2;
            var r = Quad(root, new Vector3(0f, y, z - 0.0002f), new Vector2(mid, bh), Hex(color)).GetComponent<Renderer>();
            Text(root, label, new Vector3(0f, y, z - 0.0006f), 0.0068f, Color.white);
            y -= bh / 2;
            return r;
        }
        pA = Button("A · Abrir", 0x2e7d32);  // texto curto: cabe em letra grande
        pB = Button("B · Voltar", 0xb3261e);
        pMenu = Button("Modo RV", 0x2a2f3a);
        pView = Button("Recentrar", 0x2a2f3a);
        return root;
    }

    void UpdatePhone(RemotePad remote)
    {
        Vector3 Offset(Vector2 v) => new Vector3(v.x, v.y, 0f) * PhoneKnobRange;
        pKnobL.localPosition = new Vector3(BaseX(pKnobL), -0.003f, pKnobL.localPosition.z) + Offset(remote.Move);
        pKnobR.localPosition = new Vector3(BaseX(pKnobR), -0.003f, pKnobR.localPosition.z) + Offset(remote.Look);
        // Os botões do site são toques (contam uma vez): acendem um instante para se ver onde se carregou.
        float now = Time.unscaledTime;
        if (remote.Select) flashA = now + 0.25f;
        if (remote.Back) flashB = now + 0.25f;
        if (remote.ToggleVr) flashMenu = now + 0.25f;
        if (remote.Recenter) flashView = now + 0.25f;
        Highlight(pA, now < flashA);
        Highlight(pB, now < flashB);
        Highlight(pMenu, now < flashMenu);
        Highlight(pView, now < flashView);
    }

    readonly System.Collections.Generic.Dictionary<Transform, float> baseX = new();
    float BaseX(Transform knob)
    {
        if (!baseX.TryGetValue(knob, out float x)) baseX[knob] = x = knob.localPosition.x;
        return x;
    }

    // ---------- Peças ----------

    Transform Pivot(Transform parent, Vector3 pos)
    {
        var t = new GameObject("Pivot").transform;
        t.SetParent(parent, false);
        t.localPosition = pos;
        return t;
    }

    Transform Part(PrimitiveType type, Transform parent, Vector3 pos, Vector3 scale, Color color)
    {
        var go = GameObject.CreatePrimitive(type);
        DestroyImmediate(go.GetComponent<Collider>());  // já, e não no fim do frame: nem tropeçar no próprio corpo nem tapar o toque nos quadros
        go.transform.SetParent(parent, false);
        go.transform.localPosition = pos;
        go.transform.localScale = scale;
        var r = go.GetComponent<Renderer>();
        r.shadowCastingMode = UnityEngine.Rendering.ShadowCastingMode.Off;
        r.receiveShadows = false;
        r.material = new Material(unlit) { color = color };
        return go.transform;
    }

    // O Quad vê-se do lado -Z, que é o virado para os olhos.
    Transform Quad(Transform parent, Vector3 pos, Vector2 size, Color color) =>
        Part(PrimitiveType.Quad, parent, pos, new Vector3(size.x, size.y, 1f), color);

    Transform Disc(Transform parent, Vector3 pos, float diameter, Color color)
    {
        var t = Part(PrimitiveType.Cylinder, parent, pos, new Vector3(diameter, 0.0002f, diameter), color);
        t.localRotation = Quaternion.Euler(90f, 0f, 0f);
        return t;
    }

    TextMesh Text(Transform parent, string text, Vector3 pos, float height, Color color)
    {
        var go = new GameObject("Text");
        go.transform.SetParent(parent, false);
        go.transform.localPosition = pos;
        var t = go.AddComponent<TextMesh>();
        t.font = Resources.GetBuiltinResource<Font>("LegacyRuntime.ttf");
        t.fontSize = 64;
        t.characterSize = height / 6.4f;  // altura da letra ≈ fontSize × characterSize × 0.1
        t.anchor = TextAnchor.MiddleCenter;
        t.alignment = TextAlignment.Center;
        t.color = color;
        t.text = text;
        go.GetComponent<MeshRenderer>().sharedMaterial = textMaterial;
        return t;
    }

    readonly System.Collections.Generic.Dictionary<Renderer, Color> baseColor = new();
    void Highlight(Renderer r, bool on)
    {
        if (!baseColor.TryGetValue(r, out var c)) baseColor[r] = c = r.material.color;
        r.material.color = on ? Color.Lerp(c, Color.white, 0.5f) : c;
    }

    static Color Hex(int rgb) => new Color(((rgb >> 16) & 255) / 255f, ((rgb >> 8) & 255) / 255f, (rgb & 255) / 255f);
}
