/* OpenSlash — 3D ring scenes (bundled with esbuild into js/ring.bundle.js) */
import * as THREE from 'three';
import { OBJLoader } from 'three/addons/loaders/OBJLoader.js';
import { mergeVertices } from 'three/addons/utils/BufferGeometryUtils.js';

const MODEL_URL = 'assets/ring/ring.obj';
const ALBEDO_URLS = {
  silver: 'assets/ring/ring_albedo_white.png',
  black: 'assets/ring/ring_albedo_black.png',
};
const reduceMotion = window.matchMedia('(prefers-reduced-motion: reduce)').matches;

/* Ring finishes — full PBR materials driven by the 2048px albedo maps */
const FINISH = {
  silver: {
    map: 'silver',
    color: 0xcfd3db,
    colorCore: 0xafb4c0,
    metalness: 0.9,
    roughness: 0.24,
    clearcoat: 0.15,
    clearcoatRoughness: 0.2,
    envMapIntensity: 1.2,
    anisotropy: 0,
  },
  black: {
    map: 'black',
    color: 0x6f727c,
    colorCore: 0x9aa0ac,
    metalness: 0.9,
    roughness: 0.24,
    clearcoat: 0.9,
    clearcoatRoughness: 0.1,
    envMapIntensity: 1.7,
    anisotropy: 0,
  },
};

/* ------------------------------------------------------------------ */
/* Studio environment maps                                             */
/* ------------------------------------------------------------------ */
function makeEnvTexture(renderer, variant) {
  const pmrem = new THREE.PMREMGenerator(renderer);
  const scene = new THREE.Scene();
  const dark = variant === 'dark';

  const room = new THREE.Mesh(
    new THREE.BoxGeometry(40, 40, 40),
    new THREE.MeshBasicMaterial({ color: dark ? 0x0a0a0f : 0x606674, side: THREE.BackSide })
  );
  scene.add(room);

  const panel = (w, h, pos, rot, hex, power) => {
    const mat = new THREE.MeshBasicMaterial({
      color: new THREE.Color(hex).multiplyScalar(power),
      side: THREE.DoubleSide,
    });
    const m = new THREE.Mesh(new THREE.PlaneGeometry(w, h), mat);
    m.position.set(...pos);
    m.rotation.set(...rot);
    scene.add(m);
  };

  if (dark) {
    // dramatic dark studio: large soft-box above, cool strips, lavender kicker
    panel(16, 9, [0, 14, 1], [Math.PI / 2, 0, 0], 0xffffff, 5.2);
    panel(2.2, 16, [-13, 2, 3], [0, Math.PI / 2, 0], 0xdfe6ff, 7.5);
    panel(1.4, 14, [13, 1, 2], [0, -Math.PI / 2, 0], 0xa493ff, 6.0);
    panel(10, 3, [0, -9, 6], [-0.9, 0, 0], 0x5b5e6b, 1.4);
    panel(8, 8, [0, 3, 14], [0, 0, 0], 0xcfd4e6, 1.6);
    panel(12, 5, [-4, 8, -12], [Math.PI, 0, 0], 0x8f84ff, 4.0);
    panel(11, 2.6, [0, 6.5, 9], [-0.6, 0, 0], 0xffffff, 5.6);
    panel(4.5, 1.4, [-6, -1, 9], [0.1, 0.5, 0], 0xcdd6ff, 3.2);
  } else {
    // bright cool studio: big soft-box, wide ceiling bounce, subtle lavender edge
    panel(18, 11, [0, 15, 2], [Math.PI / 2, 0, 0], 0xffffff, 2.9);
    panel(2.6, 18, [-13, 2, 4], [0, Math.PI / 2, 0], 0xffffff, 5.0);
    panel(2.0, 16, [13, 2, 2], [0, -Math.PI / 2, 0], 0xb3a6ff, 3.6);
    panel(12, 4, [0, -10, 7], [-0.8, 0, 0], 0x5d6270, 1.2);
    panel(10, 9, [1, 2, 14], [0, 0, 0], 0xd9dce6, 0.9);
    panel(14, 6, [-5, 9, -12], [Math.PI, 0, 0], 0xc9c2ff, 2.0);
  }

  const tex = pmrem.fromScene(scene, 0.02).texture;
  pmrem.dispose();
  scene.traverse((o) => {
    if (o.isMesh) {
      o.geometry.dispose();
      o.material.dispose();
    }
  });
  return tex;
}

/* ------------------------------------------------------------------ */
/* Shared soft-glow sprite texture                                     */
/* ------------------------------------------------------------------ */
function glowTexture() {
  const size = 256;
  const c = document.createElement('canvas');
  c.width = c.height = size;
  const g = c.getContext('2d');
  const grad = g.createRadialGradient(size / 2, size / 2, 0, size / 2, size / 2, size / 2);
  grad.addColorStop(0, 'rgba(255,255,255,1)');
  grad.addColorStop(0.22, 'rgba(205,196,255,0.95)');
  grad.addColorStop(0.55, 'rgba(140,124,255,0.32)');
  grad.addColorStop(1, 'rgba(140,124,255,0)');
  g.fillStyle = grad;
  g.fillRect(0, 0, size, size);
  const tex = new THREE.CanvasTexture(c);
  tex.colorSpace = THREE.SRGBColorSpace;
  return tex;
}

/* ------------------------------------------------------------------ */
/* Signal particle stream (ring -> cloud)                              */
/* ------------------------------------------------------------------ */
function createSignals() {
  const COUNT = 34;
  const geo = new THREE.BufferGeometry();
  const pos = new Float32Array(COUNT * 3);
  const start = new Float32Array(COUNT * 3);
  const ctrl = new Float32Array(COUNT * 3);
  const end = new Float32Array(COUNT * 3);
  const phase = new Float32Array(COUNT);
  const speed = new Float32Array(COUNT);
  const size = new Float32Array(COUNT);

  const cloud = new THREE.Vector3(1.02, 0.86, -0.15);
  for (let i = 0; i < COUNT; i++) {
    // emit from the upper-right rim of the ring
    const a = Math.PI * (0.18 + Math.random() * 0.42);
    const r = 0.83 + (Math.random() - 0.5) * 0.03;
    const sx = Math.cos(a) * r;
    const sy = Math.sin(a) * r * 0.95 + 0.02;
    start.set([sx, sy, 0.12 + Math.random() * 0.12], i * 3);
    const ex = cloud.x + (Math.random() - 0.5) * 0.1;
    const ey = cloud.y + (Math.random() - 0.5) * 0.1;
    const ez = cloud.z + (Math.random() - 0.5) * 0.1;
    end.set([ex, ey, ez], i * 3);
    ctrl.set([(sx + ex) / 2 - 0.12, Math.max(sy, ey) + 0.3 + Math.random() * 0.16, 0.34], i * 3);
    phase[i] = Math.random();
    speed[i] = 0.16 + Math.random() * 0.12;
    size[i] = 7 + Math.random() * 12;
  }
  geo.setAttribute('position', new THREE.BufferAttribute(pos, 3));
  geo.setAttribute('aStart', new THREE.BufferAttribute(start, 3));
  geo.setAttribute('aCtrl', new THREE.BufferAttribute(ctrl, 3));
  geo.setAttribute('aEnd', new THREE.BufferAttribute(end, 3));
  geo.setAttribute('aPhase', new THREE.BufferAttribute(phase, 1));
  geo.setAttribute('aSpeed', new THREE.BufferAttribute(speed, 1));
  geo.setAttribute('aSize', new THREE.BufferAttribute(size, 1));

  const mat = new THREE.ShaderMaterial({
    transparent: true,
    depthWrite: false,
    uniforms: {
      uTime: { value: 0 },
      uPixelRatio: { value: Math.min(window.devicePixelRatio || 1, 2) },
      uColor: { value: new THREE.Color('#a99cff') },
    },
    vertexShader: /* glsl */ `
      attribute vec3 aStart;
      attribute vec3 aCtrl;
      attribute vec3 aEnd;
      attribute float aPhase;
      attribute float aSpeed;
      attribute float aSize;
      uniform float uTime;
      uniform float uPixelRatio;
      varying float vAlpha;
      void main() {
        float t = fract(uTime * aSpeed + aPhase);
        float u = 1.0 - t;
        vec3 p = u * u * aStart + 2.0 * u * t * aCtrl + t * t * aEnd;
        vAlpha = smoothstep(0.0, 0.12, t) * (1.0 - smoothstep(0.72, 1.0, t));
        vec4 mv = modelViewMatrix * vec4(p, 1.0);
        gl_Position = projectionMatrix * mv;
        gl_PointSize = aSize * uPixelRatio * (0.35 + 0.65 * sin(t * 3.14159)) * (2.6 / -mv.z);
      }
    `,
    fragmentShader: /* glsl */ `
      uniform vec3 uColor;
      varying float vAlpha;
      void main() {
        float d = length(gl_PointCoord - 0.5);
        float a = smoothstep(0.5, 0.08, d) * vAlpha;
        if (a < 0.01) discard;
        gl_FragColor = vec4(uColor, a * 0.85);
      }
    `,
  });

  const points = new THREE.Points(geo, mat);
  points.frustumCulled = false;
  return { points, mat };
}

/* ------------------------------------------------------------------ */
/* Geometry helpers                                                    */
/* ------------------------------------------------------------------ */
/* ------------------------------------------------------------------ */
/* Scene factory                                                       */
/* ------------------------------------------------------------------ */
const SCENES = [];

function createScene(canvas) {
  const variant = canvas.dataset.ringScene || 'hero';
  const isExploded = variant === 'exploded';

  const renderer = new THREE.WebGLRenderer({
    canvas,
    antialias: true,
    alpha: true,
    powerPreference: 'high-performance',
    // keep the single static frame for reduced-motion users (no continuous loop)
    preserveDrawingBuffer: reduceMotion,
  });
  renderer.setClearColor(0x000000, 0);
  renderer.toneMapping = THREE.ACESFilmicToneMapping;
  renderer.toneMappingExposure = 1.12;
  renderer.outputColorSpace = THREE.SRGBColorSpace;

  const scene = new THREE.Scene();
  // both hero and ring scenes use the dramatic dark studio for crisp metallic contrast
  scene.environment = makeEnvTexture(renderer, 'dark');

  const camera = new THREE.PerspectiveCamera(isExploded ? 26 : 27, 1, 0.1, 60);
  const camZ = isExploded ? 7.4 : 5.55;
  camera.position.set(0, 0, camZ);

  const turntable = new THREE.Group(); // spins around Y
  const tilt = new THREE.Group(); // fixed product pose
  scene.add(turntable);
  turntable.add(tilt);

  if (isExploded) tilt.rotation.set(1.02, 0, 0.1);
  else tilt.rotation.set(1.08, 0, 0.2);

  // --- lights (env map does most of the work, these add edge accents)
  const key = new THREE.DirectionalLight(0xffffff, 2.4);
  key.position.set(-3, 4, 5);
  scene.add(key);
  const rim = new THREE.DirectionalLight(0x9a8bff, 3.2);
  rim.position.set(4, 1, -3);
  scene.add(rim);
  if (!isExploded) {
    const front = new THREE.DirectionalLight(0xdfe4ff, 0.9);
    front.position.set(1.5, -2, 5);
    scene.add(front);
  }

  // --- hero signals
  let signals = null;
  let cloud = null;
  if (!isExploded && variant === 'hero') {
    signals = createSignals();
    scene.add(signals.points);

    const glowMat = new THREE.SpriteMaterial({
      map: glowTexture(),
      transparent: true,
      opacity: 0.85,
      depthWrite: false,
      blending: THREE.NormalBlending,
    });
    cloud = new THREE.Sprite(glowMat);
    cloud.position.set(1.02, 0.86, -0.15);
    cloud.scale.setScalar(0.52);
    scene.add(cloud);

    // two thin halo rings around the cloud
    const haloMat = new THREE.MeshBasicMaterial({
      color: 0x8d7ff5,
      transparent: true,
      opacity: 0.28,
      side: THREE.DoubleSide,
      depthWrite: false,
    });
    const halo1 = new THREE.Mesh(new THREE.RingGeometry(0.31, 0.315, 64), haloMat);
    halo1.position.copy(cloud.position);
    const halo2 = new THREE.Mesh(
      new THREE.RingGeometry(0.42, 0.424, 64),
      new THREE.MeshBasicMaterial({ color: 0x8d7ff5, transparent: true, opacity: 0.14, side: THREE.DoubleSide, depthWrite: false })
    );
    halo2.position.copy(cloud.position);
    scene.add(halo1, halo2);
    scene.userData.halos = [halo1, halo2];
  }

  // --- state
  const state = {
    canvas,
    camZ,
    camZTarget: camZ,
    renderer,
    scene,
    camera,
    turntable,
    tilt,
    variant,
    isExploded,
    loaded: false,
    visible: true,
    dirty: true,
    lowQuality: new URLSearchParams(location.search).has('lq'),
    finish: isExploded ? 'black' : 'silver',
    textures: null,
    shellParts: [],
    perfTime: 0,
    perfFrames: 0,
    explode: 0,
    explodeTarget: 0,
    spin: isExploded ? 0.42 : 0.55,
    baseY: isExploded ? -0.55 : -0.35,
    yaw: 0,
    yawTarget: 0,
    dragging: false,
    lastX: 0,
    lastY: 0,
    pitch: 0,
    pitchTarget: 0,
    parts: [],
    signals,
    cloud,
    time: 0,
    hover: 0,
  };
  SCENES.push(state);

  function resize() {
    const rect = canvas.getBoundingClientRect();
    const w = Math.max(1, Math.round(rect.width));
    const h = Math.max(1, Math.round(rect.height));
    const dpr = state.lowQuality ? 1 : Math.min(window.devicePixelRatio || 1, isExploded ? 1.6 : 1.75);
    renderer.setPixelRatio(dpr);
    renderer.setSize(w, h, false);
    camera.aspect = w / h;
    // keep the ring comfortably framed on narrow portrait canvases
    const base = isExploded ? 26 : 27;
    camera.fov = w / h < 0.85 ? base * 1.28 : base;
    camera.position.z = state.camZ * (w / h < 0.85 ? 1.12 : 1);
    camera.updateProjectionMatrix();
    if (signals) signals.mat.uniforms.uPixelRatio.value = dpr;
    state.dirty = true;
  }
  state.perfTime = 0;
  state.perfFrames = 0;

  const ro = new ResizeObserver(resize);
  ro.observe(canvas);
  resize();
  state.resize = resize;

  // --- pointer drag (subtle orbit)
  canvas.addEventListener('pointerdown', (e) => {
    if (reduceMotion) return;
    state.dragging = true;
    state.lastX = e.clientX;
    state.lastY = e.clientY;
    canvas.setPointerCapture?.(e.pointerId);
    canvas.classList.add('is-dragging');
  });
  canvas.addEventListener('pointermove', (e) => {
    if (!state.dragging) return;
    const dx = e.clientX - state.lastX;
    const dy = e.clientY - state.lastY;
    state.lastX = e.clientX;
    state.lastY = e.clientY;
    state.yawTarget += dx * 0.007;
    state.pitchTarget = Math.max(-0.55, Math.min(0.55, state.pitchTarget + dy * 0.004));
  });
  const endDrag = () => {
    state.dragging = false;
    canvas.classList.remove('is-dragging');
  };
  canvas.addEventListener('pointerup', endDrag);
  canvas.addEventListener('pointercancel', endDrag);

  // --- visibility
  const io = new IntersectionObserver(
    (entries) => {
      entries.forEach((entry) => {
        state.visible = entry.isIntersecting;
        state.dirty = true;
      });
    },
    { rootMargin: '120px' }
  );
  io.observe(canvas);

  // --- load model + full-resolution albedo maps (from the original ring folder)
  let geometry = null;
  let maps = null;
  let built = false;

  // Full PBR surface: 2048px albedo shading from the source textures
  const ringMaterial = (color, opts = {}) =>
    new THREE.MeshPhysicalMaterial({
      map: maps ? maps.silver : null,
      color,
      metalness: 0.84,
      roughness: 0.27,
      envMapIntensity: 1.3,
      clearcoat: 0.22,
      clearcoatRoughness: 0.2,
      anisotropy: 0,
      ...opts,
    });

  function buildModel() {
    if (built || !geometry || !maps) return;
    built = true;

    if (!isExploded) {
      const mesh = new THREE.Mesh(geometry, ringMaterial(0xcfd3db));
      mesh.scale.setScalar(0.86);
      tilt.add(mesh);
      state.mesh = mesh;
    } else {
      // assembled state: one continuous, full-detail ring
      const full = new THREE.Mesh(geometry, ringMaterial(0xcfd3db));
      full.scale.setScalar(0.9);
      tilt.add(full);
      state.mesh = full;

      // exploded state: five concentric functional layers, each a complete ring
      const scales = [0.9, 0.81, 0.72, 0.63, 0.54];
      const mats = [
        ringMaterial(0xf3f5f9),                                               // 01 shell (finish-driven)
        ringMaterial(0x3b3e4a, { roughness: 0.24, envMapIntensity: 1.2 }),   // 02 touch + sensor layer
        ringMaterial(0x8c80f4, { roughness: 0.3 }),                          // 03 connectivity hardware
        ringMaterial(0x6d7484, { roughness: 0.36, envMapIntensity: 1.1 }),   // 04 battery cell
        ringMaterial(0xc6cad3, { roughness: 0.22 }),                         // 05 haptic core (finish-driven)
      ];
      for (let i = 0; i < 5; i++) {
        const mesh = new THREE.Mesh(geometry, mats[i]);
        mesh.scale.setScalar(scales[i]);
        mesh.userData.index = i;
        mesh.visible = false;
        tilt.add(mesh);
        state.parts.push(mesh);
        if (i === 0 || i === 4) state.shellParts.push(mesh);
      }
      state.showParts = false;
    }

    state.loaded = true;
    state.dirty = true;
    applyFinish(state, state.finish);
    canvas.classList.add('is-ready');
    const stage = canvas.closest('[data-ring-stage]');
    stage?.classList.add('is-loaded');
    stage?.parentElement?.classList.add('is-loaded');
    canvas.dispatchEvent(new CustomEvent('ring:ready', { bubbles: true }));
  }

  // 1 · geometry — McLear.Obj from the ring source folder (9,600 verts / 9,344 faces)
  new OBJLoader().load(
    MODEL_URL,
    (obj) => {
      let geom = null;
      obj.traverse((c) => {
        if (c.isMesh) geom = c.geometry;
      });
      if (!geom) return;
      geom = mergeVertices(geom, 1e-4);
      geom.computeBoundingBox();
      const center = new THREE.Vector3();
      geom.boundingBox.getCenter(center);
      geom.translate(-center.x, -center.y, -center.z);
      // normalise so the outer radius is 1
      const pos = geom.attributes.position;
      let maxR = 0;
      for (let i = 0; i < pos.count; i++) maxR = Math.max(maxR, Math.hypot(pos.getX(i), pos.getY(i)));
      const sc = 1 / maxR;
      geom.scale(sc, sc, sc);
      geom.computeBoundingBox();
      geom.computeBoundingSphere();
      geom.userData.scale = sc;
      geometry = geom;
      buildModel();
    },
    undefined,
    () => canvas.dispatchEvent(new CustomEvent('ring:error', { bubbles: true }))
  );

  // 2 · full-resolution albedo maps: brushed titanium (silver) and graphite black (2048 × 2048)
  const texLoader = new THREE.TextureLoader();
  const loadMap = (url) =>
    texLoader.loadAsync(url).then((tex) => {
      tex.colorSpace = THREE.SRGBColorSpace;
      tex.anisotropy = Math.min(8, renderer.capabilities.getMaxAnisotropy());
      tex.wrapS = THREE.RepeatWrapping;
      tex.wrapT = THREE.ClampToEdgeWrapping;
      tex.needsUpdate = true;
      return tex;
    });
  Promise.all([loadMap(ALBEDO_URLS.silver), loadMap(ALBEDO_URLS.black)])
    .then(([silver, black]) => {
      maps = { silver, black };
      state.textures = maps;
      buildModel();
    })
    .catch(() => canvas.dispatchEvent(new CustomEvent('ring:error', { bubbles: true })));

  return state;
}

/* Swap the finish (silver titanium <-> graphite black) on the full ring or the shell layers */
function applyFinish(st, finish) {
  const cfg = FINISH[finish] || FINISH.silver;
  st.finish = finish;
  const maps = st.textures;
  if (!maps || !st.loaded) return;
  const tex = maps[cfg.map];
  const apply = (mat, colorHex) => {
    mat.map = tex;
    mat.color.setHex(colorHex);
    mat.metalness = cfg.metalness;
    mat.roughness = cfg.roughness;
    mat.clearcoat = cfg.clearcoat;
    mat.clearcoatRoughness = cfg.clearcoatRoughness;
    mat.envMapIntensity = cfg.envMapIntensity;
    mat.anisotropy = cfg.anisotropy;
    mat.needsUpdate = true;
  };
  if (st.mesh) apply(st.mesh.material, cfg.color);
  if (st.isExploded) {
    st.shellParts.forEach((part) => apply(part.material, part.userData.index === 0 ? cfg.color : cfg.colorCore));
  }
  st.dirty = true;
}

function setExplode(canvas, exploded) {
  const state = SCENES.find((s) => s.canvas === canvas);
  if (!state || !state.isExploded) return;
  state.explodeTarget = exploded ? 1 : 0;
  state.camZTarget = exploded ? 9.4 : 7.4;
  state.dirty = true;
  updateStageCaption(canvas);
}

function setFinish(canvas, finish) {
  const state = SCENES.find((s) => s.canvas === canvas);
  if (!state) return;
  applyFinish(state, finish);
  updateStageCaption(canvas);
}

/* Keeps the captions / legend text in sync with the stage state */
function updateStageCaption(canvas) {
  const s = SCENES.find((x) => x.canvas === canvas);
  if (!s) return;
  const stage = canvas.closest('[data-ring-stage]');
  const wrap = stage?.parentElement;
  const black = s.finish === 'black';
  if (stage) stage.dataset.finish = s.finish;
  const cap = wrap?.querySelector('[data-explode-caption]');
  if (cap) {
    cap.textContent = s.explodeTarget
      ? 'Exploded — five functional layers'
      : black
        ? 'Assembled — graphite black'
        : 'Assembled — brushed titanium';
  }
  const shell = wrap?.querySelector('[data-shell-label]');
  if (shell) shell.textContent = black ? 'Graphite shell' : 'Titanium shell';
}

/* ------------------------------------------------------------------ */
/* Render loop                                                         */
/* ------------------------------------------------------------------ */
let lastFrame = performance.now();

function easeInOut(t) {
  return t < 0.5 ? 4 * t * t * t : 1 - Math.pow(-2 * t + 2, 3) / 2;
}

function render(dt) {
  if (document.hidden) return;
  for (const s of SCENES) {
    if (!s.loaded) continue;
    const active = s.visible && (!reduceMotion || s.dirty);
    if (!active && !s.dirty) continue;

    // Adaptive quality: drop to 1x pixel ratio on slow (software / low-power) GPUs
    if (!s.lowQuality && !reduceMotion && dt < 0.2) {
      s.perfTime += dt;
      s.perfFrames += 1;
      if (s.perfFrames >= 20) {
        if (s.perfTime / s.perfFrames > 0.042) {
          s.lowQuality = true;
          s.resize?.();
        }
        s.perfTime = 0;
        s.perfFrames = 0;
      }
    }

    const t = (s.time += dt);

    if (!reduceMotion) {
      // explode tween
      if (Math.abs(s.explodeTarget - s.explode) > 0.001) {
        s.explode += (s.explodeTarget - s.explode) * Math.min(1, dt * 3.2);
        s.dirty = true;
      } else if (s.explode !== s.explodeTarget) {
        s.explode = s.explodeTarget;
        s.dirty = true;
      }

      // camera dolly
      if (Math.abs(s.camZTarget - s.camZ) > 0.01 && s.isExploded) {
        s.camZ += (s.camZTarget - s.camZ) * Math.min(1, dt * 3.0);
        s.camera.position.z = s.camZ;
      }

      // orbit
      s.yaw += (s.yawTarget - s.yaw) * Math.min(1, dt * 4.5);
      s.pitch += (s.pitchTarget - s.pitch) * Math.min(1, dt * 4.5);

      if (s.isExploded) {
        // swap between the continuous ring and the exploded layer stack around the tween edge
        setLayerVisibility(s, s.explode > 0.02);
        // gentle sway so the layer stack stays readable
        const sway = Math.sin(t * 0.32) * 0.5;
        s.turntable.rotation.y = s.baseY + sway + s.yaw + (s.explode > 0.02 ? 0.32 : 0);
        s.tilt.rotation.x = 1.02 + s.explode * 0.34 + s.pitch;
        s.turntable.position.y = Math.sin(t * 0.6) * 0.04;
        s.turntable.position.x = -s.explode * 0.08;
        for (const p of s.parts) {
          p.position.z = (p.userData.index - 2) * 0.66 * easeInOut(s.explode);
          p.position.x = 0;
        }
      } else {
        s.turntable.rotation.y = s.baseY + t * s.spin + s.yaw;
        s.tilt.rotation.x = 1.08 + s.pitch;
        s.turntable.position.y = Math.sin(t * s.spin * 1.35) * 0.055;
      }
    } else if (s.dirty) {
      // static, reduced-motion frame
      s.turntable.rotation.y = s.baseY;
      if (s.isExploded) {
        setLayerVisibility(s, s.explodeTarget > 0.5);
        for (const p of s.parts) {
          p.position.z = (p.userData.index - 2) * 0.66 * s.explodeTarget;
        }
      }
    }

    if (s.signals) {
      s.signals.mat.uniforms.uTime.value = reduceMotion ? 0.42 : t;
      if (s.cloud) {
        const pulse = reduceMotion ? 1 : 1 + Math.sin(t * 1.6) * 0.07;
        s.cloud.scale.setScalar(0.52 * pulse);
      }
      if (s.scene.userData.halos) {
        s.scene.userData.halos.forEach((h, i) => {
          const k = reduceMotion ? 1 : 1 + Math.sin(t * 1.2 + i * 1.2) * 0.04;
          h.scale.setScalar(k);
        });
      }
    }

    s.renderer.render(s.scene, s.camera);
    s.dirty = false;
  }
}

/* Assembled ring (continuous mesh) vs exploded layers */
function setLayerVisibility(s, showParts) {
  if (!s.isExploded || !s.mesh || s.showParts === showParts) return;
  s.showParts = showParts;
  s.mesh.visible = !showParts;
  s.parts.forEach((p) => {
    p.visible = showParts;
  });
}

function loop(now) {
  const dt = Math.min(Math.max((now - lastFrame) / 1000, 0), 0.05);
  lastFrame = now;
  render(dt);
  requestAnimationFrame(loop);
}

/* ------------------------------------------------------------------ */
/* Public API                                                          */
/* ------------------------------------------------------------------ */
function init() {
  // Dev/preview escape hatch: ?no3d skips WebGL entirely and shows the CSS poster
  if (new URLSearchParams(location.search).has('no3d')) {
    document.querySelectorAll('[data-ring-stage]').forEach((el) => el.classList.add('no-webgl'));
    return;
  }
  const canvases = document.querySelectorAll('canvas[data-ring-scene]');
  canvases.forEach((canvas) => {
    try {
      createScene(canvas);
    } catch (err) {
      console.warn('[OpenSlash] 3D unavailable:', err);
      canvas.closest('[data-ring-stage]')?.classList.add('no-webgl');
    }
  });

  document.querySelectorAll('[data-explode-toggle]').forEach((btn) => {
    btn.addEventListener('click', () => {
      const canvas = document.querySelector('canvas[data-ring-scene="exploded"]');
      if (!canvas) return;
      const on = btn.getAttribute('aria-pressed') !== 'true';
      btn.setAttribute('aria-pressed', String(on));
      btn.querySelector('[data-explode-label]').textContent = on ? 'Assembled view' : 'Exploded view';
      const wrap = canvas.closest('[data-ring-stage]')?.parentElement;
      wrap?.classList.toggle('is-exploded', on);
      setExplode(canvas, on);
    });
  });

  document.querySelectorAll('[data-finish-toggle]').forEach((btn) => {
    btn.addEventListener('click', () => {
      const stage = btn.closest('[data-ring-stage]');
      const canvas = stage?.querySelector('canvas[data-ring-scene]');
      if (!stage || !canvas) return;
      const finish = btn.dataset.finishToggle === 'black' ? 'black' : 'silver';
      stage.querySelectorAll('[data-finish-toggle]').forEach((b) => {
        b.setAttribute('aria-pressed', String(b === btn));
      });
      setFinish(canvas, finish);
    });
  });

  if (SCENES.length) requestAnimationFrame(loop);

  // Lightweight diagnostics hook (used by QA scripts; safe to read from the console)
  window.__openslashRing = {
    info: () =>
      SCENES.map((sc) => ({
        variant: sc.variant,
        loaded: sc.loaded,
        visible: sc.visible,
        dirty: sc.dirty,
        mesh: !!sc.mesh,
        parts: sc.parts.length,
        finish: sc.finish,
        time: Number(sc.time.toFixed(2)),
        opacity: getComputedStyle(sc.canvas).opacity,
        size: [sc.canvas.width, sc.canvas.height],
      })),
    render: () => {
      SCENES.forEach((sc) => {
        sc.dirty = true;
      });
      render(0.016);
    },
  };

  window.addEventListener('pagehide', () => {
    SCENES.forEach((s) => s.renderer.dispose());
  });
}

if (document.readyState === 'loading') {
  document.addEventListener('DOMContentLoaded', init);
} else {
  init();
}
