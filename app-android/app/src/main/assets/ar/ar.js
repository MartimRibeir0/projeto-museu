// RA dos quadros (T119–T121), em WebXR no Chrome, como o exemplo (exemplo/app.js): mira azul do hit-test do
// ARCore, toque para colocar, âncora para o quadro ficar no sítio. Servido pela app em http://localhost
// (ArWeb.kt), que também dá as fotografias escolhidas (photos.json, p/<coleção>/<foto>).
import * as THREE from 'three';

const $ = id => document.getElementById(id);
const status = text => { if ($('status').textContent !== text) $('status').textContent = text; };

const LONG_SIDE = 0.5, BORDER = 0.03, DEPTH = 0.02;  // metros
let cols = [], col = 0, photo = 0;
const frames = [];  // { root, inner, border, anchor, local, standing, h, scale, roll, dx, dy }
let selected = null, moving = false;
let hitSource = null, wantPlace = false, wantAuto = false, aimOk = false;
let notice = '', noticeUntil = 0;
const AUTO_MAX = 24, AUTO_W = 3, AUTO_H = 1.5;  // modo automático: até 24 fotografias, grelha até 3 × 1,5 m
const NUDGE = 0.05, TURN = 15;  // botões: 5 cm, 15°
const camPos = new THREE.Vector3();

// ---------- cena ----------
const scene = new THREE.Scene();
const camera = new THREE.PerspectiveCamera(70, innerWidth / innerHeight, 0.01, 50);
const renderer = new THREE.WebGLRenderer({ antialias: true, alpha: true });
renderer.setPixelRatio(devicePixelRatio);
renderer.setSize(innerWidth, innerHeight);
renderer.xr.enabled = true;
renderer.xr.setReferenceSpaceType('local');
document.body.appendChild(renderer.domElement);
scene.add(new THREE.HemisphereLight(0xffffff, 0x555555, 2.5));

const wood = new THREE.MeshStandardMaterial({ color: 0x4a2f1b, roughness: 0.8 });
const woodSelected = new THREE.MeshStandardMaterial({ color: 0x2299ff, roughness: 0.6 });

// Mira do exemplo: anel e cruz azuis deitados na superfície (o +Y da pose do hit é a normal).
const reticle = new THREE.Group();
reticle.matrixAutoUpdate = false;
reticle.visible = false;
const reticleMat = new THREE.MeshBasicMaterial({ color: 0x2299ff, side: THREE.DoubleSide });
reticle.add(new THREE.Mesh(new THREE.RingGeometry(0.07, 0.08, 40).rotateX(-Math.PI / 2), reticleMat));
for (const r of [0, Math.PI / 2]) {
  const line = new THREE.Mesh(new THREE.BoxGeometry(0.11, 0.002, 0.004), reticleMat);
  line.rotation.y = r;
  reticle.add(line);
}
scene.add(reticle);

// Erros no ecrã: no telemóvel não há consola.
addEventListener('error', e => status(`Erro: ${e.message}`));
addEventListener('unhandledrejection', e => status(`Erro: ${e.reason?.message ?? e.reason}`));

// ---------- fotografias ----------
// Descarregadas todas logo ao abrir: com o Chrome à frente, o Android (Samsung "Freecess") congela a app ao fim de
// pouco tempo e o servidor dela deixa de responder; depois disso só se usa o que já está no Chrome.
const loader = new THREE.TextureLoader();
const local = new Map();  // url do servidor -> blob: (cópia no Chrome)
const textures = new Map();
function texture(url) {
  if (!textures.has(url)) {
    textures.set(url, loader.loadAsync(local.get(url) ?? url).then(t => { t.colorSpace = THREE.SRGBColorSpace; return t; }));
  }
  return textures.get(url);
}

try {
  cols = await (await fetch('photos.json')).json();
  const all = cols.flatMap(c => c.photos);
  let done = 0;
  status(`A carregar as fotografias… 0/${all.length}`);
  await Promise.all(all.map(async url => {
    try {
      const r = await fetch(url);
      if (r.ok) local.set(url, URL.createObjectURL(await r.blob()));
    } finally {
      status(`A carregar as fotografias… ${++done}/${all.length}`);
    }
  }));
  // Só as que chegaram (uma fotografia da API em falta não aparece).
  cols = cols.map(c => ({ ...c, photos: c.photos.filter(u => local.has(u)) })).filter(c => c.photos.length);
} catch (e) {
  console.error(e);
  cols = [];
}
if (!cols.length) status('Sem fotografias: escolhe exposições ou coleções com fotografias na app (e volta a tocar no botão RA).');
showCollection();

function showCollection() {
  if (!cols.length) return;
  $('col').hidden = cols.length < 2;
  $('coltitle').textContent = cols[col].title;
  const strip = $('thumbs');
  strip.replaceChildren(...cols[col].photos.map((url, i) => {
    const img = document.createElement('img');
    img.src = local.get(url) ?? url;
    img.className = i === photo ? 'on' : '';
    img.onclick = () => pickPhoto(i);
    return img;
  }));
}
$('prev').onclick = () => { col = (col - 1 + cols.length) % cols.length; photo = 0; showCollection(); refresh(); };
$('next').onclick = () => { col = (col + 1) % cols.length; photo = 0; showCollection(); refresh(); };

async function pickPhoto(i) {
  photo = i;
  showCollection();
  if (selected && !moving) dress(selected, await texture(cols[col].photos[i]));  // troca a fotografia do quadro
}

// ---------- quadros ----------
/** Moldura e fotografia: frente para +Z, parte de trás em z = 0 (encostada à parede). */
function dress(f, tex) {
  f.inner.clear();
  const a = tex.image.width / tex.image.height;
  const w = a >= 1 ? LONG_SIDE : LONG_SIDE * a, h = a >= 1 ? LONG_SIDE / a : LONG_SIDE;
  f.border = new THREE.Mesh(new THREE.BoxGeometry(w + 2 * BORDER, h + 2 * BORDER, DEPTH), f === selected ? woodSelected : wood);
  f.border.position.z = DEPTH / 2;
  const pic = new THREE.Mesh(new THREE.PlaneGeometry(w, h), new THREE.MeshBasicMaterial({ map: tex }));
  pic.position.z = DEPTH + 0.001;
  f.inner.add(f.border, pic);
  f.h = h + 2 * BORDER;
  apply(f);
}

/** Tamanho, rotação na parede e ajuste fino (dx, dy em metros, no plano do quadro). */
function apply(f) {
  f.inner.scale.setScalar(f.scale);
  f.inner.rotation.z = THREE.MathUtils.degToRad(f.roll);
  const base = f.standing ? f.h / 2 * f.scale : 0;  // pousado numa mesa/chão: a base na superfície
  f.inner.position.set(f.dx, f.dy + base, 0);
}

function select(f) {
  if (selected?.border) selected.border.material = wood;
  selected = f;
  moving = false;
  if (f?.border) f.border.material = woodSelected;
  refresh();
}

/**
 * Pose do quadro a partir da mira: na parede fica encostado, direito e virado para a sala; numa mesa/chão fica de pé,
 * virado para ti. O quadro segue a âncora do hit (como no exemplo) com esta pose relativa a ela.
 */
async function placeAt(f, hit, hitMatrix) {
  const p = new THREE.Vector3().setFromMatrixPosition(hitMatrix);
  const n = new THREE.Vector3(0, 1, 0).applyMatrix4(new THREE.Matrix4().extractRotation(hitMatrix)).normalize();
  f.standing = Math.abs(n.y) > 0.7;
  const toCam = camPos.clone().sub(p);
  const z = f.standing ? toCam : (n.dot(toCam) < 0 ? n.negate() : n);
  z.y = 0;
  if (z.lengthSq() < 1e-6) z.set(0, 0, 1);
  const desired = new THREE.Matrix4().lookAt(z.normalize(), new THREE.Vector3(), new THREE.Vector3(0, 1, 0)).setPosition(p);
  f.root.matrix.copy(desired);
  f.anchor?.delete();
  f.anchor = null;
  f.local = null;
  apply(f);
  try {
    // Chamado dentro do fotograma da RA (ver setAnimationLoop): fora dele o Chrome recusa a âncora e o quadro
    // ficava solto, a fugir quando se andava. Presa ao plano da parede, acompanha as correções do ARCore.
    if (hit.createAnchor) {
      const anchor = await hit.createAnchor();
      f.anchor = anchor;
      f.local = hitMatrix.clone().invert().multiply(desired);  // a âncora nasce na pose do hit
    }
  } catch (e) {
    console.info('Âncora indisponível', e);
  }
}

function newFrame() {
  const root = new THREE.Group();
  root.matrixAutoUpdate = false;
  const inner = new THREE.Group();
  root.add(inner);
  scene.add(root);
  const f = { root, inner, border: null, anchor: null, local: null, standing: false, h: 0, scale: 1, roll: 0, dx: 0, dy: 0 };
  frames.push(f);
  return f;
}

function say(text) {
  notice = text;
  noticeUntil = performance.now() + 3000;
}

/**
 * Modo automático: as fotografias da coleção atual numa grelha na parede da mira, centrada nela (a última linha
 * também ao centro). Cada quadro tem a sua âncora no mesmo ponto e fica deslocado no plano da parede (dx, dy).
 */
function autoHang(hit, m) {
  const n0 = new THREE.Vector3(0, 1, 0).applyMatrix4(new THREE.Matrix4().extractRotation(m));
  if (Math.abs(n0.y) > 0.7) { say('O modo automático é para paredes: aponta a mira a uma parede.'); return; }
  const photos = cols[col].photos.slice(0, AUTO_MAX);
  const n = photos.length;
  const c = Math.ceil(Math.sqrt(n * 2)), r = Math.ceil(n / c);  // mais larga do que alta
  const cell = Math.min(AUTO_W / c, AUTO_H / r);
  select(null);
  photos.forEach((url, i) => {
    const row = Math.floor(i / c), inRow = row === r - 1 ? n - c * (r - 1) : c;
    const f = newFrame();
    f.scale = cell * 0.8 / LONG_SIDE;
    f.dx = (i % c - (inRow - 1) / 2) * cell;
    f.dy = ((r - 1) / 2 - row) * cell;
    placeAt(f, hit, m);  // âncora pedida já, dentro do fotograma
    texture(url).then(t => dress(f, t));
  });
  if (cols[col].photos.length > AUTO_MAX) say(`Penduradas as primeiras ${AUTO_MAX} fotografias.`);
  refresh();  // aparece "Tirar todos"
}

async function hangHere(hit, m) {
  if (photo < 0 || !cols.length) return;
  if (moving && selected) {
    moving = false;
    await placeAt(selected, hit, m);
    refresh();
    return;
  }
  const f = newFrame();
  const tex = texture(cols[col].photos[photo]);
  placeAt(f, hit, m);  // a âncora chega depois; o quadro aparece já na pose da mira
  select(f);
  dress(f, await tex);
}

function remove(f) {
  f.anchor?.delete();
  scene.remove(f.root);
  frames.splice(frames.indexOf(f), 1);
  select(null);
}

// ---------- botões ----------
function button(text, onclick, main = false) {
  const b = document.createElement('button');
  b.textContent = text;
  b.onclick = onclick;
  if (main) b.className = 'main';
  return b;
}

function refresh() {
  const row = $('actions');
  const fine = $('fine');
  const f = selected;
  const change = fn => () => { fn(f); apply(f); };
  if (f && !moving) {
    row.replaceChildren(
      button('Mover', () => { moving = true; refresh(); }, true),
      button('−', change(f => { f.scale = Math.max(0.3, f.scale / 1.15); })),
      button('+', change(f => { f.scale = Math.min(4, f.scale * 1.15); })),
      button('Remover', () => remove(f)),
    );
    fine.replaceChildren(
      button('←', change(f => { f.dx -= NUDGE; })),
      button('↑', change(f => { f.dy += NUDGE; })),
      button('↓', change(f => { f.dy -= NUDGE; })),
      button('→', change(f => { f.dx += NUDGE; })),
      button('⟲', change(f => { f.roll += TURN; })),
      button('⟳', change(f => { f.roll -= TURN; })),
      button('Direito', change(f => { f.roll = 0; })),
    );
  } else if (moving) {
    row.replaceChildren(button('Cancelar', () => { moving = false; refresh(); }));
    fine.replaceChildren();
  } else {
    const auto = button(`Automático (${Math.min(cols[col]?.photos.length ?? 0, AUTO_MAX)})`, () => { wantAuto = true; }, true);
    auto.id = 'auto';
    auto.disabled = !aimOk;
    row.replaceChildren(auto, ...(frames.length ? [button('Tirar todos', () => { for (const f of [...frames]) remove(f); })] : []));
    fine.replaceChildren();
  }
}

// ---------- sessão ----------
const raycaster = new THREE.Raycaster();

async function enter() {
  let session;
  try {
    session = await navigator.xr.requestSession('immersive-ar', {
      requiredFeatures: ['hit-test'],
      optionalFeatures: ['anchors', 'dom-overlay'],
      domOverlay: { root: $('overlay') },
    });
  } catch (e) {
    status('Não foi possível abrir a câmara em RA neste telemóvel/navegador.');
    console.error(e);
    return;
  }
  await renderer.xr.setSession(session);
  document.body.classList.add('in-ar');
  const viewer = await session.requestReferenceSpace('viewer');
  hitSource = await session.requestHitTestSource({ space: viewer });

  session.addEventListener('select', e => {
    // Toque num quadro: seleciona-o. Fora: larga a seleção ou pendura na mira.
    const ref = renderer.xr.getReferenceSpace();
    const pose = e.frame.getPose(e.inputSource.targetRaySpace, ref);
    if (pose) {
      const m = new THREE.Matrix4().fromArray(pose.transform.matrix);
      const origin = new THREE.Vector3().setFromMatrixPosition(m);
      const dir = new THREE.Vector3(0, 0, -1).applyMatrix4(new THREE.Matrix4().extractRotation(m));
      raycaster.set(origin, dir);
      const hit = raycaster.intersectObjects(frames.map(f => f.root), true)[0];
      const f = hit && frames.find(fr => fr.root === hit.object.parent?.parent);
      if (f) { select(f); return; }
    }
    if (selected && !moving) { select(null); return; }
    wantPlace = true;  // pendura no próximo fotograma, com o hit desse fotograma (a âncora só se cria aí)
  });
  session.addEventListener('end', () => {
    hitSource = null;
    wantPlace = false;
    for (const f of [...frames]) remove(f);
    document.body.classList.remove('in-ar');
    status('Sessão terminada. Toca em Entrar em RA para voltar, ou no botão "voltar" do telemóvel para regressar à app.');
  });
  refresh();
}

// Os toques nos botões e nas miniaturas não contam como toque no mundo.
$('overlay').addEventListener('beforexrselect', e => {
  if (e.target.closest('button, img, #panel, #status')) e.preventDefault();
});
$('enter').onclick = enter;
$('exit').onclick = () => renderer.xr.getSession()?.end();

if (!navigator.xr) {
  status('Este navegador não tem WebXR. Abre no Chrome.');
} else {
  navigator.xr.isSessionSupported('immersive-ar').then(ok => {
    $('enter').disabled = !ok || !cols.length;
    if (cols.length) status(ok ? 'Toca em Entrar em RA.' : 'Este telemóvel não suporta RA no Chrome (falta o ARCore?).');
  });
}

renderer.setAnimationLoop((time, xrFrame) => {
  if (xrFrame) {
    const ref = renderer.xr.getReferenceSpace();
    renderer.xr.getCamera().getWorldPosition(camPos);
    const aiming = !selected || moving;
    reticle.visible = false;
    if (hitSource && aiming) {
      const hits = xrFrame.getHitTestResults(hitSource);
      const pose = hits.length && hits[0].getPose(ref);
      if (pose) {
        reticle.matrix.fromArray(pose.transform.matrix);
        reticle.visible = true;
        if (wantPlace) hangHere(hits[0], reticle.matrix.clone());
        if (wantAuto) autoHang(hits[0], reticle.matrix.clone());
      }
    }
    wantPlace = wantAuto = false;  // toque sem mira: ignorado
    if (aimOk !== reticle.visible) {
      aimOk = reticle.visible;
      const auto = $('auto');
      if (auto) auto.disabled = !aimOk;
    }
    for (const f of frames) {
      if (!f.anchor || !f.local) continue;
      const pose = xrFrame.getPose(f.anchor.anchorSpace, ref);
      if (pose) f.root.matrix.fromArray(pose.transform.matrix).multiply(f.local);  // sem pose: fica onde estava
    }
    status(
      performance.now() < noticeUntil ? notice
      : selected && !moving ? 'Quadro selecionado (azul): ajusta com os botões. Toca fora dele para pendurar outro.'
      : !reticle.visible ? 'Aponta para a parede e mexe o telemóvel devagar até aparecer a mira azul.'
      : moving ? 'Toca no ecrã para mudar o quadro para a mira.'
      : 'Toca no ecrã para pendurar a fotografia na mira, ou em Automático para encher a parede.'
    );
  }
  renderer.render(scene, camera);
});
