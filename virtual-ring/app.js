/* OpenSlash Virtual Ring simulator client.
 * Hardware abstraction: VirtualAdapter (browser mic/touch/simulated
 * battery+haptics) is the only adapter live today; PhysicalAdapter has
 * the identical surface for the future BLE ring (throws until hardware
 * exists — never faked). All AI/voice/execution happens server-side. */
"use strict";
const $ = (id) => document.getElementById(id);
const QUICK_ACTION = "mute"; // double-tap behavior (configurable)

const HAPTICS = {
  activate: [25],
  notify: [25, 60, 25],
  alert: [140],
  approval: [40, 55, 40, 55, 40],
  done: [30, 50, 30],
  error: [90, 60, 90, 60, 180],
  cancel: [45],
};

function logLine(msg) {
  const li = document.createElement("li");
  li.textContent = msg;
  const ul = $("devLog");
  ul.prepend(li);
  while (ul.children.length > 40) ul.lastChild.remove();
}
function lastExchange(obj) {
  $("devLast").textContent = typeof obj === "string" ? obj : JSON.stringify(obj).slice(0, 900);
}
let toastTimer = null;
function toast(msg) {
  const t = $("toast");
  t.textContent = msg;
  t.hidden = false;
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => { t.hidden = true; }, 2600);
}

// ── Virtual device adapter (browser mic + touch + simulated battery) ──────
class VirtualAdapter {
  constructor() {
    this.stream = null;
    this.recorder = null;
    this.chunks = [];
    this.analyser = null;
    this.audioCtx = null;
    this.level = 87;
    this.charging = false;
  }
  async startMic() {
    const request = this.request = {};
    const stream = await navigator.mediaDevices.getUserMedia({
      audio: { echoCancellation: true, noiseSuppression: true, autoGainControl: true },
    });
    if (request !== this.request) {
      for (const track of stream.getTracks()) track.stop();
      return;
    }
    this.stream = stream;
    const mime = ["audio/webm;codecs=opus", "audio/webm", "audio/mp4", ""].find(
      (m) => !m || (typeof MediaRecorder !== "undefined" && MediaRecorder.isTypeSupported(m)),
    );
    this.recorder = new MediaRecorder(this.stream, mime ? { mimeType: mime } : undefined);
    this.chunks = [];
    this.recorder.ondataavailable = (e) => { if (e.data && e.data.size) this.chunks.push(e.data); };
    const Ctor = window.AudioContext || window.webkitAudioContext;
    this.audioCtx = new Ctor();
    const src = this.audioCtx.createMediaStreamSource(this.stream);
    this.analyser = this.audioCtx.createAnalyser();
    this.analyser.fftSize = 512;
    src.connect(this.analyser);
    this.recorder.start(200);
    return mime || "audio/webm";
  }
  rms() {
    if (!this.analyser) return 0;
    const data = new Uint8Array(this.analyser.fftSize);
    this.analyser.getByteTimeDomainData(data);
    let sum = 0;
    for (const v of data) { const d = (v - 128) / 128; sum += d * d; }
    return Math.sqrt(sum / data.length);
  }
  async stopMic() {
    const rec = this.recorder;
    this.recorder = null;
    if (rec && rec.state !== "inactive") {
      await new Promise((res) => { rec.onstop = res; try { rec.stop(); } catch { res(); } });
    }
    this.teardownTracks();
    if (!this.chunks.length) return null;
    return new Blob(this.chunks, { type: rec ? rec.mimeType : "audio/webm" });
  }
  cancelMic() {
    this.request = null;
    try { this.recorder?.stop(); } catch {}
    this.recorder = null;
    this.chunks = [];
    this.teardownTracks();
  }
  teardownTracks() {
    if (this.stream) for (const t of this.stream.getTracks()) t.stop();
    this.stream = null;
    if (this.audioCtx) { void this.audioCtx.close().catch(() => {}); this.audioCtx = null; }
    this.analyser = null;
  }
  vibrate(pattern) {
    try { navigator.vibrate?.(pattern); } catch {}
    const ring = $("ring");
    ring.classList.remove("hapticPulse");
    void ring.offsetWidth;
    ring.classList.add("hapticPulse");
    logLine("haptic " + JSON.stringify(pattern));
  }
}

/* Physical ring adapter — same surface, real hardware later (BLE mic,
 * touch/gesture events, real battery, real haptic motor). Deliberately
 * throws: pretending hardware exists would fake the whole point. */
class PhysicalAdapter {
  async startMic() { throw new Error("physical ring not connected (BLE adapter pending)"); }
  async stopMic() { throw new Error("physical ring not connected (BLE adapter pending)"); }
  cancelMic() {}
  rms() { return 0; }
  vibrate() { throw new Error("physical ring not connected (BLE adapter pending)"); }
}

const adapter = new VirtualAdapter();
void PhysicalAdapter;

// 25 waveform bars inside the ring core (built here so the markup stays light).
for (let i = 0; i < 25; i++) $("wave").appendChild(document.createElement("i"));

// ── Browser speech fallback ────────────────────────────────────────────────
// Used when the server has no ElevenLabs key (or this browser cannot record)
// so voice still works wherever the Web Speech API is available. Text is
// collected locally; audio never leaves the browser on this path.
const SpeechRecognitionCtor = window.SpeechRecognition || window.webkitSpeechRecognition;
class BrowserSpeech {
  constructor() {
    this.rec = null; this.active = false; this.stopping = false;
    this.finals = []; this.interim = ""; this.errorCode = null;
    this.phase = 0; this.pending = null; this.onFail = null;
    this.resolveStop = null; this.stopTimer = 0;
  }
  get supported() { return Boolean(SpeechRecognitionCtor); }
  text() { return [...this.finals, this.interim].filter(Boolean).join(" ").trim(); }
  start() {
    if (!SpeechRecognitionCtor) return Promise.reject(new Error("browser speech unavailable"));
    const rec = this.rec = new SpeechRecognitionCtor();
    rec.continuous = true;
    rec.interimResults = true;
    rec.lang = navigator.language || "en-US";
    this.finals = []; this.interim = ""; this.errorCode = null; this.stopping = false;
    rec.onresult = (e) => {
      this.interim = "";
      for (let i = e.resultIndex; i < e.results.length; i++) {
        const r = e.results[i];
        const t = String(r[0]?.transcript || "").trim();
        if (!t) continue;
        if (r.isFinal) this.finals.push(t); else this.interim += (this.interim ? " " : "") + t;
      }
      const shown = this.text();
      if (shown) $("transcript").textContent = "“" + shown + "”";
    };
    rec.onerror = (e) => {
      if (this.rec !== rec) return;
      const code = e.error || "speech_error";
      // Chrome fires "no-speech" after a quiet pause; restart on end instead of failing.
      if (code === "no-speech" && this.active && !this.stopping) { this.errorCode = null; return; }
      this.errorCode = code;
      const pending = this.pending;
      this.active = false;
      if (pending && !pending.settled) { pending.settled = true; pending.reject(new Error(code)); }
      if (this.onFail && !this.stopping) this.onFail(code);
      this.flush();
    };
    rec.onend = () => {
      if (this.rec !== rec) return;
      if (this.active && !this.stopping && !this.errorCode) {
        try { rec.start(); return; } catch { /* fall through to finish */ }
      }
      this.active = false;
      this.flush();
    };
    return new Promise((resolve, reject) => {
      const pending = this.pending = { settled: false, resolve, reject };
      rec.onstart = () => {
        if (pending.settled) return;
        pending.settled = true; this.pending = null; this.active = true; resolve();
      };
      try { rec.start(); } catch (err) { pending.settled = true; this.pending = null; reject(err); return; }
      setTimeout(() => {
        if (pending.settled) return;
        pending.settled = true; this.pending = null;
        try { rec.abort(); } catch {}
        reject(new Error("speech input did not start"));
      }, 8000);
    });
  }
  rms() {
    if (!this.active) return 0;
    this.phase += 0.33;
    return 0.12 + Math.abs(Math.sin(this.phase)) * 0.16 + Math.abs(Math.sin(this.phase * 2.3 + 1)) * 0.06;
  }
  stop() {
    if (!this.rec) return Promise.resolve(this.text());
    this.stopping = true;
    return new Promise((resolve) => {
      this.resolveStop = resolve;
      try { this.rec.stop(); } catch { this.finish(); }
      this.stopTimer = setTimeout(() => this.finish(), 1500);
    });
  }
  flush() {
    const done = this.resolveStop;
    if (!done) return;
    this.resolveStop = null;
    clearTimeout(this.stopTimer);
    done(this.text());
  }
  finish() {
    const rec = this.rec;
    this.rec = null; this.active = false; this.stopping = true;
    try { rec?.abort?.(); } catch {}
    this.flush();
  }
  cancel() {
    this.stopping = true; this.active = false; this.finals = []; this.interim = "";
    clearTimeout(this.stopTimer);
    const pending = this.pending; this.pending = null;
    if (pending && !pending.settled) { pending.settled = true; pending.reject(new Error("cancelled")); }
    const rec = this.rec; this.rec = null;
    try { rec?.abort?.(); } catch {}
    if (this.resolveStop) { const r = this.resolveStop; this.resolveStop = null; r(""); }
  }
}
const speech = new BrowserSpeech();
let useBrowserSpeech = false;

// ── Cloud client (device session; keys never leave the backend) ───────────
let cfg = null;
let cloudBase = "https://openslash-backend-2en2.onrender.com"; // standalone copy: the cloud backend that serves /ring on Render
function cloud(path) { return cloudBase + path; }
let dev = null;
try { dev = JSON.parse(localStorage.getItem("ring.device.v1") || "null"); } catch { dev = null; }
let threadId = localStorage.getItem("ring.threadId") || "";
let devSecret = localStorage.getItem("ring.devSecret") || "";

function authHeaders(extra) {
  const h = { ...(extra || {}) };
  if (dev) { h["x-ring-device"] = dev.deviceId; h["x-ring-token"] = dev.linkToken; }
  return h;
}
async function api(path, body, extraHeaders) {
  const res = await fetch(cloud(path), {
    method: body === undefined ? "GET" : "POST",
    headers: authHeaders({ "Content-Type": "application/json", ...(extraHeaders || {}) }),
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const text = await res.text();
  let json = null;
  try { json = JSON.parse(text); } catch {}
  lastExchange({ path, status: res.status, body: json ?? text.slice(0, 400) });
  if (!res.ok) throw new Error(json?.error || `http_${res.status}`);
  return json;
}
async function registerDevice() {
  const secret = devSecret || cfg?.devSecret || "";
  if (!secret) { $("pairPanel").open = true; $("pairCode").focus(); return null; }
  const res = await fetch(cloud("/api/ring/devices/register"), {
    method: "POST",
    headers: { "Content-Type": "application/json", "x-ring-dev-secret": secret },
    body: JSON.stringify({ name: "OpenSlash Ring (virtual)", deviceId: dev?.deviceId || undefined }),
  });
  const json = await res.json().catch(() => ({}));
  if (!res.ok) { logLine("register failed: " + (json.error || res.status)); return null; }
  dev = { deviceId: json.deviceId, linkToken: json.linkToken };
  localStorage.setItem("ring.device.v1", JSON.stringify(dev));
  localStorage.setItem("ring.devSecret", secret);
  devSecret = secret;
  $("devIdField").value = dev.deviceId;
  logLine("device registered " + dev.deviceId);
  return dev;
}

// ── State machine (14 ring states) ─────────────────────────────────────────
const STATE_LABELS = {
  disconnected: "Not connected",
  connected: "Connected",
  idle: "Ready — tap the ring to speak",
  activating: "Starting microphone…",
  listening: "Listening — tap the ring again to send",
  processing: "Transcribing…",
  thinking: "Thinking…",
  executing: "Working on it…",
  waiting_for_approval: "Waiting for your approval",
  completed: "Done",
  failed: "Something went wrong",
  muted: "Microphone muted",
  reconnecting: "Reconnecting…",
};
let state = "disconnected";
let muted = false;
let power = true;
let currentTaskId = localStorage.getItem("ring.taskId") || null;
const spokenTasks = new Set();

function rememberTask(taskId) {
  if (taskId) { try { localStorage.setItem("ring.taskId", taskId); } catch {} }
  else { try { localStorage.removeItem("ring.taskId"); } catch {} }
}
function clearCurrentTask() {
  currentTaskId = null;
  currentApprovalId = null;
  rememberTask(null);
}

function setState(next, detail) {
  state = next;
  document.body.dataset.state = next;
  $("stateLabel").textContent = STATE_LABELS[next] || next;
  renderConnection();
  $("cancelBtn").hidden = !(next === "listening" || next === "activating");
  if (detail) logLine(`state ${next}: ${detail}`);
}
function haptic(name) { adapter.vibrate(HAPTICS[name] || 25); }

// ── Voice capture flow ─────────────────────────────────────────────────────
let captureMode = null;
let waveRaf = 0;

function drawWave() {
  const bars = $("wave").children;
  const rms = useBrowserSpeech ? speech.rms() : adapter.rms ? adapter.rms() : 0;
  for (let i = 0; i < bars.length; i++) {
    const v = Math.min(24, 3 + rms * 260 * (0.5 + Math.abs(Math.sin(i * 1.7 + Date.now() / 300)) * 0.7));
    bars[i].style.height = v.toFixed(1) + "px";
  }
  if (state === "listening") waveRaf = requestAnimationFrame(drawWave);
}
function startWave() { cancelAnimationFrame(waveRaf); drawWave(); }

async function startListening(mode) {
  if (!power) { toast("Ring is powered off"); return; }
  if (!dev) { toast("Ring not registered yet"); return; }
  if (muted) { setState("muted"); toast("Microphone is muted"); return; }
  if (state === "listening" || state === "activating") return;
  const capture = captureMode = { mode };
  // No server transcription key? Use the browser's speech engine when it exists.
  useBrowserSpeech = !cfg?.elevenlabsConfigured && speech.supported;
  setState("activating");
  haptic("activate");
  try {
    // Never hang in "activating" if the permission prompt is ignored or
    // no audio device ever answers getUserMedia.
    await Promise.race([
      useBrowserSpeech ? speech.start() : adapter.startMic(),
      new Promise((_, rej) => setTimeout(() => rej(new Error("microphone did not start (no device or permission ignored)")), 20000)),
    ]);
  } catch (e) {
    if (captureMode !== capture) return;
    if (useBrowserSpeech) speech.cancel(); else adapter.cancelMic();
    logLine((useBrowserSpeech ? "speech error: " : "mic error: ") + e.message);
    setState("failed", useBrowserSpeech ? "speech input unavailable" : "microphone unavailable");
    haptic("error");
    $("transcript").textContent = useBrowserSpeech
      ? "Voice input unavailable (" + e.message + ") — allow microphone access, or type a command below."
      : "Microphone unavailable — allow mic access, or type a command below.";
    return;
  }
  if (captureMode !== capture) return;
  if (useBrowserSpeech) {
    speech.onFail = (code) => {
      if (captureMode !== capture || state !== "listening") return;
      captureMode = null;
      speech.cancel();
      cancelAnimationFrame(waveRaf);
      haptic("error");
      if (code === "aborted") { $("transcript").textContent = "Didn't catch that — tap and try again."; setState("idle"); return; }
      $("transcript").textContent = "Voice input stopped (" + code + ") — tap the ring to try again, or type below.";
      setState("failed");
    };
  }
  setState("listening");
  startWave();
  // Capture stays on until the user taps the ring again (manual stop).
}

async function submitCapture() {
  if (state !== "listening" && state !== "activating") return;
  const wasSpeech = useBrowserSpeech;
  captureMode = null;
  setState("processing");
  cancelAnimationFrame(waveRaf);
  if (wasSpeech) {
    const spoken = String((await speech.stop()) || "").trim();
    if (!spoken) { setState("idle"); $("transcript").textContent = "Didn't catch that — tap and try again."; return; }
    $("transcript").textContent = "“" + spoken + "”";
    await sendCommand(spoken);
    return;
  }
  const blob = await adapter.stopMic();
  if (!blob || blob.size === 0) { setState("idle"); return; }
  let transcript = "";
  try {
    const buf = new Uint8Array(await blob.arrayBuffer());
    let bin = "";
    for (let i = 0; i < buf.length; i += 0x8000) bin += String.fromCharCode(...buf.subarray(i, i + 0x8000));
    const out = await api("/api/ring/transcribe", {
      audioBase64: btoa(bin),
      mimeType: blob.type || "audio/webm",
    });
    transcript = String(out?.text ?? "").trim();
  } catch (e) {
    logLine("transcribe failed: " + e.message);
    haptic("error");
    if (e.message === "elevenlabs_not_configured" && speech.supported) {
      cfg = { ...(cfg || {}), elevenlabsConfigured: false };
      setState("idle");
      $("transcript").textContent = "Cloud transcription isn't configured — tap the ring to use your browser's speech input, or type below.";
      return;
    }
    setState("failed", "transcription failed");
    $("transcript").textContent = e.message === "elevenlabs_not_configured"
      ? "Voice transcription isn't available in this browser — type the command below."
      : "Transcription failed (" + e.message + ") — type the command below.";
    return;
  }
  if (!transcript) { setState("idle"); $("transcript").textContent = "Didn't catch that — tap and try again."; return; }
  $("transcript").textContent = "“" + transcript + "”";
  await sendCommand(transcript);
}

function cancelListening() {
  captureMode = null;
  adapter.cancelMic();
  speech.cancel();
  cancelAnimationFrame(waveRaf);
  haptic("cancel");
  $("transcript").textContent = "";
  setState(muted ? "muted" : "idle", "cancelled");
}

/**
 * OpenSlash has no TTS: the ring never speaks. Every result is delivered as
 * text in the mobile app's notification centre; the simulator only shows it.
 */
async function speak(text) {
  if (!text) return;
  const shown = String(text).slice(0, 1200);
  logLine("result (app notification): " + shown.slice(0, 300));
  const reply = document.getElementById("replyText");
  if (reply) reply.textContent = shown;
}

let currentApprovalId = null;
let deciding = false;
async function sendCommand(text) {
  if (deciding || state === "thinking") return;
  currentApprovalId = null;
  $("approvalCard").hidden = true;
  setState("thinking");
  haptic("notify");
  const idem = "ring-" + Date.now() + "-" + Math.random().toString(36).slice(2, 9);
  let r;
  try {
    r = await api("/api/ring/command", { transcript: text, threadId: threadId || undefined, idempotencyKey: idem });
  } catch (e) {
    setState("failed", e.message);
    haptic("error");
    $("replyText").textContent = "Cloud request failed: " + e.message;
    return;
  }
  if (r.threadId) { threadId = r.threadId; localStorage.setItem("ring.threadId", threadId); }
  currentTaskId = r.taskId || null;
  currentApprovalId = r.approvalId || null;
  rememberTask(currentTaskId);
  showTask(r, text);
  renderSources(r.sources);
  if (r.approvalRequired) {
    setState("waiting_for_approval", r.replyText);
    $("replyText").textContent = r.replyText;
    showApproval(r);
    haptic("approval");
    await speak(r.replyText);
    return;
  }
  await speak(r.replyText);
  if (r.state === "failed") { setState("failed"); haptic("error"); clearCurrentTask(); }
  else if (r.state === "running") { setState("executing", "Working on your request"); return; }
  else { setState("completed"); haptic("done"); spokenTasks.add(r.taskId); clearCurrentTask(); }
}

function showApproval(source) {
  const p = source?.progress || {};
  const appId = source?.tool?.appId ?? source?.appId ?? source?.task?.appId ?? p.appId;
  const actionId = source?.tool?.actionId ?? source?.actionId ?? source?.task?.actionId ?? p.actionId;
  const args = source?.tool?.args ?? p.args ?? {};
  const lines = [];
  if (appId || actionId) lines.push([appId || "action", String(actionId || "").replaceAll("_", " ")].join(" · ").trim());
  for (const [key, value] of Object.entries(args)) {
    lines.push(key + ": " + (typeof value === "string" ? value : JSON.stringify(value)));
  }
  $("approvalSummary").textContent = lines.join("\n");
  $("approvalCard").hidden = false;
}

function renderSources(sources) {
  const el = $("sources");
  if (!el) return;
  const list = Array.isArray(sources) ? sources.slice(0, 5) : [];
  if (!list.length) {
    el.hidden = true;
    el.innerHTML = "";
    return;
  }
  el.hidden = false;
  el.innerHTML = "";
  const label = document.createElement("span");
  label.className = "sources-label";
  label.textContent = "Live web sources:";
  el.appendChild(label);
  list.forEach((s, i) => {
    const a = document.createElement("a");
    a.href = String(s.url || "#");
    a.target = "_blank";
    a.rel = "noreferrer noopener";
    a.textContent = String(s.title || s.url || "source").slice(0, 70);
    if (i > 0) el.appendChild(document.createTextNode(" · "));
    el.appendChild(a);
  });
}

function showTask(r, titleOverride) {
  const card = $("taskCard");
  card.hidden = false;
  $("taskTitle").textContent = titleOverride || r.title || r.replyText || "";
  $("taskStatus").textContent = r.state || r.status || "";
  $("taskId").textContent = r.taskId || "";
  if (!r.approvalRequired) $("approvalCard").hidden = true;
}

// ── Approval ───────────────────────────────────────────────────────────────
async function decideApproval(allow) {
  if (!currentTaskId || !currentApprovalId || deciding) return;
  deciding = true;
  $("approvalCard").hidden = true;
  setState("executing");
  try {
    const r = await api(`/api/ring/tasks/${currentTaskId}/approval`, { allow, approvalId: currentApprovalId });
    currentApprovalId = null;
    $("taskStatus").textContent = r.state || "";
    $("replyText").textContent = r.replyText || "";
    await speak(r.replyText);
    if (r.state === "completed") { setState("completed"); haptic("done"); }
    else if (r.state === "cancelled") { setState("idle"); haptic("cancel"); }
    else { setState("failed"); haptic("error"); }
    spokenTasks.add(currentTaskId);
    clearCurrentTask();
  } catch (e) {
    setState("failed", e.message);
    haptic("error");
    $("replyText").textContent = "Approval request failed: " + e.message;
  } finally {
    deciding = false;
    if (currentApprovalId) void pollCurrentTask();
  }
}
$("approveBtn").addEventListener("click", () => void decideApproval(true));
$("denyBtn").addEventListener("click", () => void decideApproval(false));

// ── Ring gestures ──────────────────────────────────────────────────────────
// One control: tap the ring to start the mic, tap again to stop & send.
const ring = $("ring");
ring.addEventListener("pointerdown", (e) => {
  e.preventDefault();
  ring.setPointerCapture?.(e.pointerId);
});
ring.addEventListener("click", () => {
  if (!dev) { $("pairPanel").open = true; $("pairCode").focus(); return; }
  if (state === "listening") { void submitCapture(); return; }
  if (state === "idle" || state === "connected" || state === "completed" || state === "failed") {
    if (muted) { setState("muted"); toast("Microphone is muted — unmute below"); return; }
    void startListening("tap");
  }
});
ring.addEventListener("pointercancel", () => {
  if (state === "listening") cancelListening();
});
window.addEventListener("keydown", (e) => {
  if (e.key === "Escape") {
    if (state === "listening" || state === "activating") cancelListening();
  }
});
$("cancelBtn").addEventListener("click", cancelListening);

// ── Mute ───────────────────────────────────────────────────────────────────
function toggleMute() {
  muted = !muted;
  $("muteBtn").textContent = muted ? "Unmute mic" : "Mute mic";
  $("devMute").textContent = muted ? "Unmute" : "Mute / unmute";
  if (muted) {
    if (state === "listening" || state === "activating") cancelListening();
    setState("muted");
    logLine("microphone muted (capture stopped; cloud unaffected)");
  } else {
    setState("idle");
    logLine("microphone unmuted");
  }
}
$("muteBtn").addEventListener("click", toggleMute);

// ── Text fallback (typed commands take the identical cloud path) ──────────
$("textForm").addEventListener("submit", (e) => {
  e.preventDefault();
  const inp = $("textInput");
  const v = inp.value.trim();
  if (!v || !dev || !power || deciding || !["idle", "connected", "completed", "failed", "muted"].includes(state)) return;
  inp.value = "";
  $("transcript").textContent = "“" + v + "”";
  void sendCommand(v);
});

// ── Realtime (relay WS + poll fallback, dedupe + reconnect) ───────────────
let ws = null;
let authenticated = false;
let superseded = false;
let wsBackoff = 1000;
let reconnectTimer;
let helloTimer = null;
/** Confirm the stored browser pairing is still valid on this backend (DB resets
 *  or a disconnect elsewhere would otherwise loop on "Reconnecting…"). */
async function deviceStillValid() {
  if (!dev) return false;
  try {
    const res = await fetch(cloud("/api/ring/status"), { headers: authHeaders() });
    if (res.status === 401 || res.status === 403) return false;
    return true;
  } catch {
    return true; // network blip: keep retrying
  }
}
function renderConnection() {
  const pill = $("connPill");
  const online = power && authenticated && ws?.readyState === WebSocket.OPEN;
  const mode = online ? "online" : superseded ? "superseded" : power && dev ? "reconnecting" : "off";
  pill.dataset.conn = mode;
  const label = $("connText");
  if (label) label.textContent = online ? "Connected" : superseded ? "Active elsewhere" : power && dev ? "Reconnecting" : "Not connected";
  pill.classList.toggle("on", online);
}
function disconnectWs() {
  clearTimeout(reconnectTimer);
  const previous = ws;
  authenticated = false;
  ws = null;
  previous?.close();
  renderConnection();
}
const seenEvents = new Set();
function connectWs() {
  if (!dev || !power) return;
  superseded = false;
  disconnectWs();
  // Connect the relay on the cloud origin, not a proxy page host that may not
  // forward WebSocket upgrades (which left paired rings stuck reconnecting).
  let proto = location.protocol === "https:" ? "wss" : "ws";
  let host = location.host;
  if (cloudBase) {
    try {
      const u = new URL(cloudBase);
      proto = u.protocol === "https:" ? "wss" : "ws";
      host = u.host;
    } catch {}
  }
  const url = `${proto}://${host}/slash/link?deviceId=${encodeURIComponent(dev.deviceId)}&linkToken=${encodeURIComponent(dev.linkToken)}`;
  const socket = ws = new WebSocket(url);
  clearTimeout(helloTimer);
  helloTimer = setTimeout(async () => {
    if (socket !== ws || authenticated) return;
    // Connected but never greeted: either the pairing is stale or the cloud
    // is unreachable. Verify once instead of showing "Reconnecting…" forever.
    const ok = await deviceStillValid();
    if (socket === ws) {
      try { socket.close(); } catch {}
    }
    if (!ok) {
      clearPairing();
      dev = null;
      power = false;
      setState("disconnected");
      $("pairPanel").open = true;
      $("pairMessage").textContent = "This pairing expired. Enter a new code from the app.";
      renderConnection();
      logLine("stored pairing rejected — enter a new six-digit code");
      renderPairBoxes();
      $("pairCode").focus();
    }
  }, 4500);
  ws.onmessage = (ev) => {
    if (socket !== ws) return;
    let msg;
    try { msg = JSON.parse(String(ev.data)); } catch { return; }
    if (msg.type === "link.hello") {
      authenticated = true;
      wsBackoff = 1000;
      clearTimeout(helloTimer);
      renderConnection();
      if (["disconnected", "reconnecting", "connected"].includes(state)) setState(muted ? "muted" : "idle");
      void pollCurrentTask();
      return;
    }
    const key = [msg.type, msg.taskId, msg.status, msg.notification?.id, msg.at].join(":");
    if (seenEvents.has(key)) return;
    seenEvents.add(key);
    if (seenEvents.size > 400) seenEvents.clear();
    if (msg.type === "notification" && msg.notification?.title) {
      toast(msg.notification.title);
      haptic("notify");
    }
    if (msg.type === "task.update" && msg.taskId && msg.taskId === currentTaskId) {
      $("taskStatus").textContent = msg.status || "";
      logLine(`ws task.update ${msg.status}`);
      if (!deciding && ["cancelled", "completed", "failed"].includes(msg.status)) void pollCurrentTask();
    }
  };
  ws.onclose = (event) => {
    if (socket !== ws || !power) return;
    clearTimeout(helloTimer);
    ws = null;
    authenticated = false;
    if (event.code === 4409) {
      superseded = true;
      if (state === "listening" || state === "activating") cancelListening();
      setState("disconnected");
      $("stateLabel").textContent = "Ring active elsewhere — use Reconnect to switch here.";
      return;
    }
    if (event.code === 4401) {
      clearPairing();
      location.reload();
      return;
    }
    renderConnection();
    reconnectTimer = setTimeout(connectWs, wsBackoff);
    wsBackoff = Math.min(15000, wsBackoff * 2);
  };
  ws.onerror = () => socket.close();
}
async function pollCurrentTask() {
  if (!power || !currentTaskId || !dev || deciding || spokenTasks.has(currentTaskId)) return;
  const taskId = currentTaskId;
  try {
    const r = await api(`/api/ring/tasks/${taskId}`);
    if (!power || taskId !== currentTaskId || deciding || !r.task || spokenTasks.has(taskId)) return;
    $("taskCard").hidden = false;
    $("taskTitle").textContent = r.task.title || $("taskTitle").textContent || "Your request";
    $("taskId").textContent = r.task.taskId || taskId;
    $("taskStatus").textContent = r.task?.status || "";
    if (r.task.status === "waiting_for_approval" && r.task.approvalId) {
      // A reload (or another tab) may not know the approval id yet — adopt the
      // server's pending id; the approval endpoint still validates it.
      if (r.task.approvalId !== currentApprovalId) {
        currentApprovalId = r.task.approvalId;
        logLine("resumed pending approval " + taskId);
      }
      $("replyText").textContent = r.task.resultSummary || "This request needs your approval before it runs.";
      showApproval(r.task);
      if (state !== "waiting_for_approval" && state !== "speaking") { setState("waiting_for_approval"); haptic("approval"); }
      return;
    }
    currentApprovalId = null;
    $("approvalCard").hidden = true;
    if (r.task.status === "cancelled") {
      spokenTasks.add(taskId);
      $("replyText").textContent = r.task.resultSummary || "Cancelled.";
      setState("idle");
      clearCurrentTask();
      return;
    }
    // Desktop-executed tasks finish here: announce completion once.
    if (r.task?.status === "completed" && !spokenTasks.has(currentTaskId)) {
      spokenTasks.add(currentTaskId);
      $("replyText").textContent = r.task.resultSummary || "Done.";
      clearCurrentTask();
      await speak(r.task.resultSummary || "Done.");
      setState("completed");
      haptic("done");
    } else if (r.task?.status === "failed" && !spokenTasks.has(currentTaskId)) {
      spokenTasks.add(currentTaskId);
      $("replyText").textContent = r.task.error || "Task failed.";
      setState("failed");
      haptic("error");
      clearCurrentTask();
    }
  } catch { /* poll is best-effort */ }
}
setInterval(() => {
  if ((state === "waiting_for_approval" || state === "executing") && dev) void pollCurrentTask();
}, 4000);

// ── Battery simulation ─────────────────────────────────────────────────────
function renderBattery() {
  const lvl = Math.round(adapter.level);
  const pill = $("batteryPill");
  pill.textContent = lvl + "%" + (adapter.charging ? " · charging" : "");
  pill.style.setProperty("--level", String(lvl));
  pill.classList.toggle("charging", adapter.charging);
  pill.classList.toggle("low", lvl < 20 && lvl >= 10);
  pill.classList.toggle("critical", lvl < 10);
  $("devBattery").value = String(lvl);
  $("devBatteryVal").textContent = lvl + "%";
}
let lowWarned = false;
setInterval(() => {
  if (adapter.charging) adapter.level = Math.min(100, adapter.level + 1.5);
  else {
    const drain = state === "listening" ? 0.06 : state === "executing" ? 0.03 : 0.004;
    adapter.level = Math.max(0, adapter.level - drain);
  }
  if (adapter.level < 20 && !lowWarned) { lowWarned = true; haptic("alert"); toast("Ring battery low (" + Math.round(adapter.level) + "%)"); }
  if (adapter.level >= 25) lowWarned = false;
  renderBattery();
}, 1000);

// ── Dev panel ──────────────────────────────────────────────────────────────
$("devToggle").addEventListener("click", () => {
  const p = $("devPanel");
  p.hidden = !p.hidden;
  if (!p.hidden) void refreshHealth();
});
async function refreshHealth() {
  try {
    const h = await (await fetch(cloud("/ring/health"))).json();
    logLine(`cloud model=${h.model} openrouter=${h.openrouterConfigured} elevenlabs=${h.elevenlabsConfigured} supabase=${h.supabaseConfigured} cloudSync=${h.cloudSync}`);
    lastExchange(h);
  } catch (e) {
    logLine("health failed: " + e.message);
  }
}
$("devPower").addEventListener("click", () => {
  power = !power;
  $("devPower").textContent = power ? "Power off" : "Power on";
  if (!power) {
    cancelListening();
    disconnectWs();
    setState("disconnected");
  } else {
    setState("connected");
    connectWs();
  }
});
$("devRegister").addEventListener("click", async () => {
  const d = await registerDevice();
  if (d) { setState("idle"); connectWs(); toast("Ring registered — same account as mobile"); }
});
$("devReconnect").addEventListener("click", connectWs);
$("devNotify").addEventListener("click", () => { haptic("notify"); toast("Notification (simulated)"); });
$("devTap").addEventListener("click", () => {
  if (state === "listening") void submitCapture();
  else void startListening("tap");
});
$("devLong").addEventListener("click", () => void startListening("tap"));
$("devDouble").addEventListener("click", () => toggleMute());
$("devCancel").addEventListener("click", cancelListening);
$("devMute").addEventListener("click", toggleMute);
$("devHaptic").addEventListener("click", () => { for (const n of ["activate", "notify", "alert", "approval", "done", "error"]) haptic(n); });
$("devLowBatt").addEventListener("click", () => { adapter.level = 12; renderBattery(); });
$("devCharge").addEventListener("click", () => {
  adapter.charging = !adapter.charging;
  $("devCharge").textContent = "Charging: " + (adapter.charging ? "on" : "off");
});
$("devHealth").addEventListener("click", () => void refreshHealth());
$("devBattery").addEventListener("input", (e) => { adapter.level = Number(e.target.value); renderBattery(); });
$("devIdField").value = dev?.deviceId || "(not registered)";

// ── Init ───────────────────────────────────────────────────────────────────
function clearPairing() {
  disconnectWs();
  adapter.cancelMic();
  speech.cancel();
  localStorage.removeItem("ring.device.v1");
  localStorage.removeItem("ring.threadId");
  localStorage.removeItem("ring.taskId");
}
$("pairPanel").open = !dev;
$("pairForm").addEventListener("submit", async (event) => {
  event.preventDefault();
  const field = $("pairCode");
  if ($("pairSubmit").disabled) return;
  $("pairSubmit").disabled = true;
  field.removeAttribute("aria-invalid");
  renderPairBoxes();
  $("pairMessage").textContent = "Pairing…";
  try {
    // Never send the previous account's headers or log the new link token.
    const response = await fetch(cloud("/api/ring/pair/claim"), {
      method: "POST", headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ code: field.value.trim(), name: "OpenSlash Ring (virtual)" }),
    });
    const result = await response.json();
    if (!response.ok || !result.deviceId || !result.linkToken) {
      field.setAttribute("aria-invalid", "true");
      field.select();
      renderPairBoxes();
      throw new Error(result.error || "Pairing failed. Request a new code.");
    }
    clearPairing();
    localStorage.setItem("ring.device.v1", JSON.stringify({ deviceId: result.deviceId, linkToken: result.linkToken }));
    location.reload();
  } catch (error) {
    $("pairMessage").textContent = error.message;
    $("pairSubmit").disabled = false;
  }
});
window.addEventListener("storage", (event) => {
  if (event.key === "ring.device.v1") {
    disconnectWs();
    adapter.cancelMic();
    dev = null;
    power = false;
    setState("disconnected");
    $("stateLabel").textContent = "Pairing changed in another tab. Reload to use this ring.";
  }
});
// Six-digit pairing boxes mirror the input (which stays focusable and
// accepts one-time-code autofill).
const pairInput = $("pairCode");
const pairBoxes = Array.from(document.querySelectorAll("#codeBoxes span"));
function renderPairBoxes() {
  if (!pairInput) return;
  const digits = String(pairInput.value || "").replace(/\D/g, "").slice(0, 6);
  if (pairInput.value !== digits) pairInput.value = digits;
  const focused = document.activeElement === pairInput;
  pairBoxes.forEach((box, index) => {
    box.textContent = digits[index] || "";
    box.classList.toggle("is-filled", Boolean(digits[index]));
    box.classList.toggle("is-active", focused && index === Math.min(digits.length, 5));
  });
}
if (pairInput) {
  pairInput.addEventListener("input", renderPairBoxes);
  pairInput.addEventListener("focus", renderPairBoxes);
  pairInput.addEventListener("blur", renderPairBoxes);
}
renderPairBoxes();

(async () => {
  try { cfg = await (await fetch(cloud("/ring/config"))).json(); } catch { cfg = {}; }
  if (cfg && cfg.backendUrl) cloudBase = String(cfg.backendUrl).replace(/\/$/, "");
  logLine(`model=${cfg.model || "?"} openrouter=${cfg.openrouterConfigured} elevenlabs=${cfg.elevenlabsConfigured} supabase=${cfg.supabaseConfigured}`);
  const cloudPill = $("cloudPill");
  if (cloudPill) {
    cloudPill.hidden = false;
    cloudPill.textContent = cfg.supabaseConfigured ? "Cloud sync on" : "Cloud sync off";
    cloudPill.classList.toggle("on", Boolean(cfg.supabaseConfigured));
  }
  if (!devSecret && cfg.devSecret) { devSecret = cfg.devSecret; localStorage.setItem("ring.devSecret", devSecret); }
  renderBattery();
  if (dev) {
    $("devIdField").value = dev.deviceId;
    const valid = await deviceStillValid();
    if (!valid) {
      clearPairing();
      dev = null;
      power = false;
      $("pairPanel").open = true;
      setState("disconnected");
      $("pairMessage").textContent = "This pairing expired. Enter a new code from the app.";
      $("stateLabel").textContent = "Not connected";
      renderConnection();
      logLine("stored pairing rejected — enter a new six-digit code");
    } else {
      setState("reconnecting");
      connectWs();
      if (currentTaskId) void pollCurrentTask();
    }
  } else {
    setState("disconnected");
    logLine("Enter a pairing code from OpenSlash.");
  }
})();
