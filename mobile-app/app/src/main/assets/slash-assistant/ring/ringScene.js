// Full WebGL render of the McLear ring (OBJ + PBR maps) for the app hero.
// Loaded on demand from the React layer; if WebGL or any asset fails the SVG
// ring poster stays in place.
import * as THREE from "./three/three.module.js";
import { OBJLoader } from "./three/addons/loaders/OBJLoader.js";
import { RoomEnvironment } from "./three/addons/environments/RoomEnvironment.js";

const asset = (name) => new URL(`./${name}`, import.meta.url).href;

// The ring stays black: only the rotation speed and white studio highlight
// change per state, never a coloured tint on the band.
const GLOW = {
  listening: { speed: 0.5, light: 12 },
  connected: { speed: 0.16, light: 8 },
  thinking: { speed: 0.95, light: 11 },
  waiting: { speed: 0.35, light: 11 },
  failed: { speed: 0.1, light: 10 },
  idle: { speed: 0.16, light: 6 },
};

export async function mountRing(canvas, opts = {}) {
  const renderer = new THREE.WebGLRenderer({ canvas, antialias: true, alpha: true, powerPreference: "high-performance" });
  renderer.setPixelRatio(Math.min(window.devicePixelRatio || 1, 2));
  renderer.toneMapping = THREE.ACESFilmicToneMapping;
  renderer.toneMappingExposure = 1.12;
  renderer.outputColorSpace = THREE.SRGBColorSpace;

  const scene = new THREE.Scene();
  const pmrem = new THREE.PMREMGenerator(renderer);
  scene.environment = pmrem.fromScene(new RoomEnvironment(), 0.04).texture;

  const camera = new THREE.PerspectiveCamera(36, 1, 0.1, 100);
  camera.position.set(0, 0.32, 4.25);
  camera.lookAt(0, 0, 0);

  const key = new THREE.DirectionalLight(0xffffff, 2.2);
  key.position.set(3, 4, 5);
  scene.add(key);
  const rim = new THREE.DirectionalLight(0xbfd4ff, 1.1);
  rim.position.set(-4, 1.5, -3);
  scene.add(rim);
  scene.add(new THREE.AmbientLight(0xffffff, 0.25));
  const accent = new THREE.PointLight(0xffffff, 0, 9, 2);
  accent.position.set(1.3, 0.9, 2.4);
  scene.add(accent);

  const texLoader = new THREE.TextureLoader();
  const loadTex = (name, srgb) => {
    const t = texLoader.load(asset(name));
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
    color: 0x17171b,
    metalness: 1.0,
    roughness: 1.0,
    envMapIntensity: 0.95,
  });
  // OBJ geometry lacks the second UV set aoMap reads; reuse the first so the
  // occlusion map actually applies.
  const obj = await new OBJLoader().loadAsync(asset("ring.obj"));
  obj.traverse((child) => {
    if (child.isMesh) {
      const g = child.geometry;
      if (g && g.attributes && g.attributes.uv && !g.attributes.uv2) g.setAttribute("uv2", g.attributes.uv);
      child.material = material;
    }
  });

  const box = new THREE.Box3().setFromObject(obj);
  const center = box.getCenter(new THREE.Vector3());
  const size = box.getSize(new THREE.Vector3());
  obj.position.sub(center);
  const radius = Math.max(size.x, size.y, size.z) / 2 || 1;
  const scale = 2.1 / (radius * 2);
  obj.scale.setScalar(scale);
  const dims = [
    { axis: "x", v: size.x },
    { axis: "y", v: size.y },
    { axis: "z", v: size.z },
  ].sort((a, b) => a.v - b.v);
  const thin = dims[0].axis;
  const holder = new THREE.Group();
  holder.add(obj);
  if (thin === "y") holder.rotation.x = Math.PI / 2;
  else if (thin === "x") holder.rotation.y = Math.PI / 2;

  const group = new THREE.Group();
  group.add(holder);
  group.rotation.x = 0.08;
  scene.add(group);

  const resize = () => {
    const w = canvas.clientWidth || canvas.parentElement?.clientWidth || 280;
    const h = canvas.clientHeight || canvas.parentElement?.clientHeight || 220;
    renderer.setSize(w, h, false);
    camera.aspect = w / h;
    camera.updateProjectionMatrix();
  };
  resize();
  window.addEventListener("resize", resize);
  let ro;
  if (typeof ResizeObserver !== "undefined") {
    ro = new ResizeObserver(resize);
    if (canvas.parentElement) ro.observe(canvas.parentElement);
  }

  let state = opts.state || "connected";
  let disposed = false;
  let raf = 0;
  let last = performance.now();

  const tick = (nowMs) => {
    if (disposed) return;
    raf = requestAnimationFrame(tick);
    const dt = Math.min(0.05, (nowMs - last) / 1000);
    last = nowMs;
    const g = GLOW[state] || GLOW.connected;
    group.rotation.y += g.speed * dt;
    group.rotation.x = 0.08 + Math.sin(nowMs / 2600) * 0.05;
    group.position.y = Math.sin(nowMs / 2000) * 0.03;
    material.emissiveIntensity = 0;
    accent.color.setHex(0xffffff);
    accent.intensity = g.light * (0.85 + Math.sin(nowMs / 1100) * 0.15);
    accent.position.set(Math.cos(nowMs / 1600) * 1.5, Math.sin(nowMs / 2000) * 1.1, 2.3);
    renderer.render(scene, camera);
  };
  raf = requestAnimationFrame(tick);

  return {
    setState(next) {
      if (next && (GLOW[next] || next === "idle")) state = next;
    },
    dispose() {
      disposed = true;
      cancelAnimationFrame(raf);
      window.removeEventListener("resize", resize);
      if (ro) ro.disconnect();
      try {
        pmrem.dispose();
        material.map?.dispose();
        material.roughnessMap?.dispose();
        material.metalnessMap?.dispose();
        material.normalMap?.dispose();
        material.aoMap?.dispose();
        material.dispose();
        obj.traverse((c) => {
          if (c.isMesh) c.geometry?.dispose?.();
        });
        renderer.dispose();
      } catch {
        /* best-effort cleanup */
      }
    },
  };
}
