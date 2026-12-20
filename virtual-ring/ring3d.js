// Three.js layer for the virtual ring: renders the user's McLear ring
// model (OBJ + PBR maps) with studio reflections. State visuals are read
// live from <body data-state> (set by app.js) — no coupling the other
// way. On any failure the CSS ring fallback underneath stays visible.
import * as THREE from "three";
import { OBJLoader } from "three/addons/loaders/OBJLoader.js";
import { RoomEnvironment } from "three/addons/environments/RoomEnvironment.js";

const canvas = document.getElementById("ringCanvas");
if (canvas) {
  init().catch((err) => {
    document.body.classList.remove("ring3d-on");
    console.warn("[ring3d] unavailable, CSS fallback stays:", err);
    window.dispatchEvent(new CustomEvent("ring3d:error", { detail: String(err) }));
  });
}

async function init() {
  const renderer = new THREE.WebGLRenderer({ canvas, antialias: true, alpha: true });
  renderer.setPixelRatio(Math.min(window.devicePixelRatio || 1, 2));
  renderer.toneMapping = THREE.ACESFilmicToneMapping;
  renderer.toneMappingExposure = 1.12;
  renderer.outputColorSpace = THREE.SRGBColorSpace;

  const scene = new THREE.Scene();
  const pmrem = new THREE.PMREMGenerator(renderer);
  scene.environment = pmrem.fromScene(new RoomEnvironment(), 0.04).texture;

  const camera = new THREE.PerspectiveCamera(38, 1, 0.1, 100);
  camera.position.set(0, 0.35, 4.2);
  camera.lookAt(0, 0, 0);

  const key = new THREE.DirectionalLight(0xffffff, 2.2);
  key.position.set(3, 4, 5);
  scene.add(key);
  const rim = new THREE.DirectionalLight(0xbfd4ff, 1.1);
  rim.position.set(-4, 1.5, -3);
  scene.add(rim);
  scene.add(new THREE.AmbientLight(0xffffff, 0.25));
  // State-coloured accent light: tints the metal with specular rim
  // highlights instead of washing the whole model in emissive colour.
  const accent = new THREE.PointLight(0xffffff, 0, 9, 2);
  accent.position.set(1.3, 0.9, 2.4);
  scene.add(accent);

  const group = new THREE.Group();
  scene.add(group);

  const texLoader = new THREE.TextureLoader();
  const loadTex = (name, srgb) => {
    const t = texLoader.load(new URL(`assets/${name}`, import.meta.url).href);
    t.wrapS = t.wrapT = THREE.RepeatWrapping;
    if (srgb) t.colorSpace = THREE.SRGBColorSpace;
    t.anisotropy = 8;
    return t;
  };
  const material = new THREE.MeshStandardMaterial({
    map: loadTex("albedo.png", true),
    roughnessMap: loadTex("roughness.png", false),
    metalnessMap: loadTex("metalness.png", false),
    normalMap: loadTex("normal.png", false),
    aoMap: loadTex("occlusion.png", false),
    metalness: 1.0,
    roughness: 1.0,
    envMapIntensity: 1.15,
  });

  const obj = await new OBJLoader().loadAsync(new URL("assets/ring.obj", import.meta.url).href);
  obj.traverse((child) => {
    if (child.isMesh) {
      child.material = material;
      child.castShadow = false;
      child.receiveShadow = false;
    }
  });
  // Center + normalize to radius ~1.05, then stand the ring upright
  // facing the camera (product-shot orientation), whatever the source
  // export axis was: pick the model's smallest-dimension axis as the
  // ring axis and rotate it to +Z.
  const box = new THREE.Box3().setFromObject(obj);
  const center = box.getCenter(new THREE.Vector3());
  const size = box.getSize(new THREE.Vector3());
  obj.position.sub(center);
  const radius = Math.max(size.x, size.y, size.z) / 2 || 1;
  const s = 2.1 / (radius * 2);
  obj.scale.setScalar(s);
  const dims = [
    { axis: "x", v: size.x },
    { axis: "y", v: size.y },
    { axis: "z", v: size.z },
  ].sort((a, b) => a.v - b.v);
  const thin = dims[0].axis;
  const holder = new THREE.Group();
  holder.add(obj);
  if (thin === "y") holder.rotation.x = Math.PI / 2; // lying flat → upright
  else if (thin === "x") holder.rotation.y = Math.PI / 2; // edge-on → facing
  group.add(holder);

  const resize = () => {
    const w = canvas.clientWidth || 340;
    const h = canvas.clientHeight || 340;
    renderer.setSize(w, h, false);
    camera.aspect = w / h;
    camera.updateProjectionMatrix();
  };
  resize();
  window.addEventListener("resize", resize);
  if (typeof ResizeObserver !== "undefined") new ResizeObserver(resize).observe(canvas);

  window.__ring3dReady = true;
  document.body.classList.add("ring3d-on");
  window.dispatchEvent(new CustomEvent("ring3d:ready"));

  const glowFor = (state) => {
    switch (state) {
      case "listening": return { color: new THREE.Color(0x1db954), speed: 0.55, pulse: 0.55, light: 26 };
      case "activating": return { color: new THREE.Color(0x1db954), speed: 0.3, pulse: 0.35, light: 18 };
      case "processing":
      case "thinking": return { color: new THREE.Color(0x3b82f6), speed: 1.15, pulse: 0.4, light: 22 };
      case "executing": return { color: new THREE.Color(0xf59e0b), speed: 0.9, pulse: 0.45, light: 22 };
      case "waiting_for_approval": return { color: new THREE.Color(0xf59e0b), speed: 0.35, pulse: 0.8, light: 28 };
      case "speaking": return { color: new THREE.Color(0x60a5fa), speed: 0.3, pulse: 0.55, light: 24 };
      case "completed": return { color: new THREE.Color(0x1db954), speed: 0.15, pulse: 0.25, light: 14 };
      case "failed": return { color: new THREE.Color(0xef4444), speed: 0.1, pulse: 0.75, light: 26 };
      case "muted": return { color: new THREE.Color(0x222222), speed: 0.08, pulse: 0, light: 0 };
      case "reconnecting": return { color: new THREE.Color(0x3b82f6), speed: 0.7, pulse: 0.5, light: 18 };
      default: return { color: new THREE.Color(0x000000), speed: 0.16, pulse: 0.06, light: 0 };
    }
  };

  let last = performance.now();
  const tick = (nowMs) => {
    requestAnimationFrame(tick);
    const dt = Math.min(0.05, (nowMs - last) / 1000);
    last = nowMs;
    const state = document.body.dataset.state || "disconnected";
    const g = glowFor(state);
    group.rotation.y += g.speed * dt;
    group.rotation.x = Math.sin(nowMs / 2400) * 0.06;
    group.position.y = Math.sin(nowMs / 1900) * 0.035;
    const pulse = g.pulse > 0 ? 0.55 + Math.sin(nowMs / (state === "waiting_for_approval" ? 380 : 700)) * g.pulse : 0.55;
    // Subtle emissive floor (never washes the metal) + moving accent light
    const active = state !== "muted" && state !== "disconnected";
    material.emissive.copy(g.color);
    material.emissiveIntensity = active ? Math.max(0, pulse) * 0.16 : 0;
    material.envMapIntensity = state === "disconnected" ? 0.55 : 1.15;
    accent.color.copy(g.color);
    accent.intensity = active ? g.light * (0.65 + Math.max(0, pulse) * 0.7) : 0;
    accent.position.set(Math.cos(nowMs / 1400) * 1.5, Math.sin(nowMs / 1900) * 1.1, 2.3);
    renderer.render(scene, camera);
  };
  requestAnimationFrame(tick);
}
