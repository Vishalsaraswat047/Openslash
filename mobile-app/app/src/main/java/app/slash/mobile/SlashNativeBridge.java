package app.slash.mobile;

import android.Manifest;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.util.Base64;
import android.webkit.JavascriptInterface;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Locale;
import java.util.concurrent.Executors;

import app.slash.mobile.connect.MobileConnectorManager;
import app.slash.mobile.connect.SupabaseSession;

/**
 * The `SlashNativeBridge` JavascriptInterface the slash-assistant WebView
 * bundle speaks to (see packages/slash-assistant/src/runtime/transports/native.ts):
 *
 *   JS → Java : SlashNativeBridge.call(method, payloadJson)
 *               payload is either the RPC envelope {"id":…, "args":[…]}
 *               (answer via __slashNativeResult) or a bare object for
 *               fire-and-forget calls (dictation).
 *   Java → JS : window.__slashNativeResult('{"id":…,"ok":true,"result":…}')
 *               window.__slashNativeEvent('…SlashEvent…')
 *               window.dispatchEvent(new CustomEvent("slash:dictation",{detail}))
 *
 * Everything runs in this APK: phone_* execution (mobile-agent), the agent
 * loop (AgentRunner), speech, files, sharing. No external phone, no PC.
 */
public final class SlashNativeBridge {

    private final MainActivity activity;
    private final AgentRunner runner;
    private final SupabaseSession supabaseSession;
    private final MobileConnectorManager connectManager;
    private SpeechRecognizer recognizer;
    static final int REQ_DICTATION = 42;
    private boolean waitingForMic;
    private final java.util.concurrent.ExecutorService account = Executors.newSingleThreadExecutor();

    // Pending pickFiles RPC envelope awaiting an activity result.
    private String pendingPickId;
    private boolean pendingPickIsRpc;

    public SlashNativeBridge(MainActivity activity) {
        this.activity = activity;
        this.runner = new AgentRunner(activity, this::emitEvent);
        this.supabaseSession = new SupabaseSession(activity);
        this.connectManager = new MobileConnectorManager(activity, supabaseSession);
    }

    // ── JS → Java entry ──────────────────────────────────────────────────────
    @JavascriptInterface
    public void call(String method, String payloadJson) {
        // RPC payloads include private transcripts, approvals and session credentials.
        String payload = payloadJson == null || payloadJson.isEmpty() ? "{}" : payloadJson;
        JSONObject env;
        try {
            env = new JSONObject(payload);
        } catch (Exception e) {
            env = new JSONObject();
        }
        String rpcId = env.has("id") ? env.optString("id") : null;
        JSONArray args = env.optJSONArray("args");
        try {
            switch (method == null ? "" : method) {
                case "ringRequest": {
                    JSONObject req = args == null ? null : args.optJSONObject(0);
                    if (req == null) throw new IllegalArgumentException("Missing ring request");
                    RingClient client = new RingClient(activity);
                    TaskAlerts.NETWORK.execute(() -> {
                        try {
                            JSONObject result = client.request(req.optString("path", ""),
                                    req.optString("method", "GET"), req.optJSONObject("body"));
                            if (rpcId != null) reply(rpcId, result, null);
                        } catch (Exception e) {
                            if (rpcId != null) reply(rpcId, null, "Couldn't reach OpenSlash Cloud. Check your connection.");
                        }
                    });
                    break;
                }
                case "mobileAccessToken": {
                    account.execute(() -> {
                        try {
                            String jwt = supabaseSession.accessToken();
                            JSONObject result = new JSONObject().put("access_token", jwt == null ? "" : jwt)
                                    .put("userId", supabaseSession.userId()).put("email", supabaseSession.email())
                                    .put("expires_at", supabaseSession.expiresAt());
                            if (rpcId != null) reply(rpcId, result, null);
                        } catch (Exception e) {
                            if (rpcId != null) reply(rpcId, null, "Unable to refresh session");
                        }
                    });
                    break;
                }
                case "syncAlerts": {
                    TaskAlerts.NETWORK.execute(() -> {
                        try { TaskAlerts.sync(activity); } catch (Exception ignored) { }
                    });
                    if (rpcId != null) reply(rpcId, new JSONObject(), null);
                    break;
                }
                case "consumeNotification": {
                    String id = activity.consumeNotification();
                    if (rpcId != null) reply(rpcId, new JSONObject().put("taskId", id == null ? JSONObject.NULL : id), null);
                    break;
                }
                case "requestNotifications": {
                    activity.runOnUiThread(() -> activity.requestNotifications(true, enabled -> {
                        try {
                            if (rpcId != null) reply(rpcId, new JSONObject().put("enabled", enabled), null);
                        } catch (Exception ignored) { }
                    }));
                    break;
                }
                case "ringHaptic": {
                    JSONObject input = args == null ? null : args.optJSONObject(0);
                    String kind = input == null ? "" : input.optString("pattern");
                    android.os.Vibrator vibrator = activity.getSystemService(android.os.Vibrator.class);
                    if (vibrator != null && vibrator.hasVibrator()) {
                        long[] pattern = "attention".equals(kind) ? new long[]{0, 60, 80, 60}
                                : "done".equals(kind) ? new long[]{0, 30, 55, 20} : new long[]{0, 18};
                        vibrator.vibrate(android.os.VibrationEffect.createWaveform(pattern, -1));
                    }
                    if (rpcId != null) reply(rpcId, new JSONObject(), null);
                    break;
                }
                case "send": {
                    JSONObject req = args != null && args.length() > 0 ? args.optJSONObject(0) : new JSONObject();
                    if (req == null) req = new JSONObject();
                    String runId = runner.start(req);
                    JSONObject result = new JSONObject().put("runId", runId);
                    if (rpcId != null) reply(rpcId, result, null);
                    break;
                }
                case "cancel": {
                    String runId = args != null && args.length() > 0 ? args.optString(0) : "";
                    runner.cancel(runId);
                    if (rpcId != null) reply(rpcId, new JSONObject(), null);
                    break;
                }
                case "regenerate":
                case "edit": {
                    // Re-run the thread's last prompt (single-turn wire host).
                    String threadId = args != null && args.length() > 0 ? args.optString(0) : "main";
                    JSONObject req = new JSONObject().put("threadId", threadId).put("prompt", "");
                    String runId = runner.start(req);
                    if (rpcId != null) reply(rpcId, new JSONObject().put("runId", runId), null);
                    break;
                }
                case "respondApproval":
                    if (rpcId != null) reply(rpcId, new JSONObject(), null);
                    break;
                case "phoneCall": {
                    JSONObject call = args != null && args.length() > 0 ? args.optJSONObject(0) : new JSONObject();
                    String tool = call != null ? call.optString("tool", "") : "";
                    JSONObject toolArgs = call != null ? call.optJSONObject("args") : null;
                    if (toolArgs == null) toolArgs = new JSONObject();
                    String idCopy = rpcId;
                    final JSONObject toolArgsFinal = toolArgs;
                    TaskAlerts.NETWORK.execute(() -> {
                        String text = app.slash.mobile.automation.SlashPhoneBridge.call(tool, toolArgsFinal.toString());
                        JSONObject r = new JSONObject();
                        try {
                            r.put("text", text);
                            JSONObject first = new JSONObject(text.split("\n", 2)[0]);
                            if (first.has("outcome")) r.put("outcome", first.optString("outcome"));
                        } catch (Exception ignored) { }
                        if (idCopy != null) reply(idCopy, r, null);
                    });
                    break;
                }
                case "listModels": {
                    JSONArray models = new JSONArray();
                    JSONObject cfg = runner.getModelConfigMasked();
                    String model = cfg.optString("model", "");
                    try {
                        JSONObject m = new JSONObject();
                        m.put("id", model.isEmpty() ? "on-device-commands" : model);
                        m.put("name", model.isEmpty() ? "On-device commands (offline)" : model);
                        models.put(m);
                    } catch (Exception ignored) { }
                    if (rpcId != null) reply(rpcId, new JSONObject().put("models", models), null);
                    break;
                }
                case "setModelConfig": {
                    JSONObject a = args != null && args.length() > 0 ? args.optJSONObject(0) : env;
                    String reasoning = a.optString("reasoningModel", a.optString("model", ""));
                    runner.setModelConfig(a.optString("baseUrl", a.optString("base_url", "")),
                            a.optString("apiKey", a.optString("api_key", "")),
                            reasoning,
                            a.optString("codingModel", ""),
                            a.optBoolean("clear", false));
                    if (rpcId != null) reply(rpcId, new JSONObject().put("ok", true), null);
                    break;
                }
                case "getModelConfig":
                    if (rpcId != null) reply(rpcId, runner.getModelConfigMasked(), null);
                    break;
                case "setExecutionPrefs": {
                    // Settings sync: execution/voice/notification prefs JSON.
                    JSONObject a = args != null && args.length() > 0 ? args.optJSONObject(0) : env;
                    try {
                        activity.getSharedPreferences("slash_agent_config", android.content.Context.MODE_PRIVATE)
                                .edit().putString("exec_prefs", a != null ? a.toString() : "{}").apply();
                    } catch (Exception ignored) { }
                    if (rpcId != null) reply(rpcId, new JSONObject().put("ok", true), null);
                    break;
                }
                case "clearWebCache":
                    activity.runOnUiThread(activity::clearWebCache);
                    if (rpcId != null) reply(rpcId, new JSONObject().put("ok", true), null);
                    break;
                case "pickFiles":
                    pendingPickIsRpc = rpcId != null;
                    pendingPickId = rpcId;
                    activity.runOnUiThread(() -> activity.launchFilePicker());
                    break;
                case "stageAttachment": {
                    String name = args != null && args.length() > 0 ? args.optString(0) : "file";
                    String b64 = args != null && args.length() > 1 ? args.optString(1) : "";
                    String idCopy = rpcId;
                    Executors.newSingleThreadExecutor().submit(() -> {
                        try {
                            byte[] bytes = Base64.decode(b64, Base64.DEFAULT);
                            File dir = new File(activity.getCacheDir(), "attachments");
                            //noinspection ResultOfMethodCallIgnored
                            dir.mkdirs();
                            File out = new File(dir, sanitize(name));
                            try (FileOutputStream fos = new FileOutputStream(out)) {
                                fos.write(bytes);
                            }
                            JSONObject r = new JSONObject().put("ref", out.getAbsolutePath()).put("size", bytes.length);
                            if (idCopy != null) reply(idCopy, r, null);
                        } catch (Exception e) {
                            if (idCopy != null) reply(idCopy, null, String.valueOf(e.getMessage()));
                        }
                    });
                    break;
                }
                case "startDictation":
                    startDictation();
                    // Speech results arrive as dictation DOM events; the RPC
                    // itself must still answer or the JS side hangs 30s.
                    if (rpcId != null) reply(rpcId, new JSONObject(), null);
                    break;
                case "stopDictation":
                    activity.runOnUiThread(() -> {
                        cancelDictation();
                        emitDictationState("stop");
                    });
                    if (rpcId != null) reply(rpcId, new JSONObject(), null);
                    break;
                case "speak":
                case "stopSpeak":
                    // OpenSlash has no TTS: voice is input only, results are
                    // text notifications in the app. Refuse silently.
                    if (rpcId != null) reply(rpcId, new JSONObject().put("ok", false).put("tts", "disabled"), null);
                    break;
                case "openExternal": {
                    String url = args != null && args.length() > 0 ? args.optString(0) : "";
                    Uri target = Uri.parse(url);
                    if (!java.util.Arrays.asList("https", "http", "mailto", "geo", "tel", "content", "market")
                            .contains(target.getScheme())) {
                        if (rpcId != null) reply(rpcId, null, "Unsupported link");
                        break;
                    }
                    activity.runOnUiThread(() -> {
                        try {
                            Intent view = new Intent(Intent.ACTION_VIEW, target);
                            view.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                            if ("content".equals(target.getScheme()) && "media".equals(target.getAuthority())) {
                                view.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                            }
                            activity.startActivity(view);
                            if (rpcId != null) reply(rpcId, new JSONObject().put("ok", true), null);
                        } catch (Exception ignored) {
                            if (rpcId != null) reply(rpcId, null, "No app can open this link");
                        }
                    });
                    break;
                }
                case "openAccessibilitySettings": {
                    activity.runOnUiThread(() -> {
                        try {
                            Intent intent = new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS);
                            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                            activity.startActivity(intent);
                        } catch (Exception ignored) { }
                    });
                    if (rpcId != null) reply(rpcId, new JSONObject(), null);
                    break;
                }
                case "openAssistantSettings": {
                    activity.runOnUiThread(() -> {
                        try {
                            Intent intent = new Intent(android.provider.Settings.ACTION_VOICE_INPUT_SETTINGS);
                            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                            activity.startActivity(intent);
                        } catch (Exception ignored) { }
                    });
                    if (rpcId != null) reply(rpcId, new JSONObject(), null);
                    break;
                }
                case "share": {
                    String text = args != null && args.length() > 0 ? args.optString(0) : "";
                    activity.runOnUiThread(() -> {
                        Intent intent = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text);
                        activity.startActivity(Intent.createChooser(intent, "Share"));
                    });
                    if (rpcId != null) reply(rpcId, new JSONObject(), null);
                    break;
                }
                case "toast": {
                    String msg = args != null && args.length() > 0 ? args.optString(0) : "";
                    activity.runOnUiThread(() -> Toast.makeText(activity, msg, Toast.LENGTH_LONG).show());
                    if (rpcId != null) reply(rpcId, new JSONObject(), null);
                    break;
                }
                case "saveDownload": {
                    String ref = args != null && args.length() > 0 ? args.optString(0) : "";
                    String name = args != null && args.length() > 1 ? args.optString(1) : "download";
                    String idCopy = rpcId;
                    Executors.newSingleThreadExecutor().submit(() -> {
                        try {
                            boolean ok = saveToDownloads(ref, name);
                            if (idCopy != null) reply(idCopy, new JSONObject().put("ok", ok), ok ? null : "save failed");
                        } catch (Exception e) {
                            if (idCopy != null) reply(idCopy, null, String.valueOf(e.getMessage()));
                        }
                    });
                    break;
                }
                case "exportMarkdown": {
                    String md = args != null && args.length() > 0 ? args.optString(0) : "";
                    String idCopy = rpcId;
                    Executors.newSingleThreadExecutor().submit(() -> {
                        try {
                            File out = new File(activity.getCacheDir(), "export.md");
                            try (FileOutputStream fos = new FileOutputStream(out)) {
                                fos.write(md.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                            }
                            activity.runOnUiThread(() -> {
                                Intent intent = new Intent(Intent.ACTION_SEND).setType("text/plain")
                                        .putExtra(Intent.EXTRA_TEXT, md)
                                        .putExtra(Intent.EXTRA_SUBJECT, "OpenSlash export");
                                activity.startActivity(Intent.createChooser(intent, "Share"));
                            });
                            if (idCopy != null) reply(idCopy, new JSONObject().put("ok", true), null);
                        } catch (Exception e) {
                            if (idCopy != null) {
                                JSONObject failRes = new JSONObject();
                                try { failRes.put("ok", false); } catch (Exception ignored) { }
                                reply(idCopy, failRes, null);
                            }
                        }
                    });
                    break;
                }
                case "loadThread":
                    if (rpcId != null) reply(rpcId, null, null);
                    break;
                case "saveThreads": {
                    // ALL chats saved on this phone itself: app-private file
                    // (filesDir/slash-chats.json), never leaves the device.
                    JSONObject snap = args != null && args.length() > 0 ? args.optJSONObject(0) : null;
                    if (snap != null) {
                        java.io.File out = new java.io.File(activity.getFilesDir(), "slash-chats.json");
                        try (java.io.FileOutputStream fos = new java.io.FileOutputStream(out)) {
                            fos.write(snap.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                        } catch (Exception ignored) { }
                    }
                    if (rpcId != null) reply(rpcId, new JSONObject().put("ok", true), null);
                    break;
                }
                case "loadThreads": {
                    java.io.File in = new java.io.File(activity.getFilesDir(), "slash-chats.json");
                    JSONObject snap = null;
                    try {
                        if (in.isFile()) {
                            byte[] buf = new byte[(int) Math.min(in.length(), 16L * 1024 * 1024)];
                            try (java.io.FileInputStream fis = new java.io.FileInputStream(in)) {
                                int read = fis.read(buf);
                                if (read > 0) snap = new JSONObject(new String(buf, 0, read, java.nio.charset.StandardCharsets.UTF_8));
                            }
                        }
                    } catch (Exception ignored) { snap = null; }
                    if (rpcId != null) reply(rpcId, snap, null);
                    break;
                }
                case "mobileConnectCatalog": {
                    JSONObject a = args != null && args.length() > 0 ? args.optJSONObject(0) : null;
                    boolean remote = a == null || a.optBoolean("remote", true);
                    String idCopy = rpcId;
                    TaskAlerts.NETWORK.execute(() -> {
                        JSONObject r = connectManager.catalogJson(remote);
                        if (idCopy != null) reply(idCopy, r, null);
                    });
                    break;
                }
                case "mobileConnectExecute": {
                    JSONObject a = args != null && args.length() > 0 ? args.optJSONObject(0) : new JSONObject();
                    String idCopy = rpcId;
                    final JSONObject reqCopy = a;
                    TaskAlerts.NETWORK.execute(() -> {
                        JSONObject r = connectManager.execute(reqCopy);
                        if (idCopy != null) reply(idCopy, r, null);
                    });
                    break;
                }
                case "mobileConnectStatus": {
                    String idCopy = rpcId;
                    TaskAlerts.NETWORK.execute(() -> {
                        JSONObject r = connectManager.statusJson();
                        if (idCopy != null) reply(idCopy, r, null);
                    });
                    break;
                }
                case "mobileSignIn": {
                    JSONObject a = args != null && args.length() > 0 ? args.optJSONObject(0) : new JSONObject();
                    String idCopy = rpcId;
                    final String email = a != null ? a.optString("email", "") : "";
                    final String password = a != null ? a.optString("password", "") : "";
                    account.execute(() -> {
                        try {
                            boolean ok = supabaseSession.signInWithPassword(email, password);
                            if (ok) sessionReady();
                            JSONObject r = new JSONObject()
                                    .put("ok", ok)
                                    .put("signedIn", supabaseSession.isSignedIn())
                                    .put("userId", supabaseSession.userId())
                                    .put("email", supabaseSession.email());
                            if (idCopy != null) reply(idCopy, r, null);
                        } catch (Exception e) {
                            if (idCopy != null) reply(idCopy, null, String.valueOf(e.getMessage()));
                        }
                    });
                    break;
                }
                case "mobileSignOut": {
                    account.execute(() -> {
                        RingClient previous = new RingClient(activity);
                        String previousAccess = supabaseSession.clearLocal();
                        TaskAlerts.clear(activity);
                        activity.consumeNotification();
                        activity.getSharedPreferences("slash_voice_queue", Context.MODE_PRIVATE).edit().clear().apply();
                        TaskAlerts.NETWORK.execute(() -> {
                            TaskAlerts.unregister(previous, previousAccess);
                            supabaseSession.revoke(previousAccess);
                        });
                        if (rpcId != null) {
                            try {
                                reply(rpcId, new JSONObject().put("ok", true), null);
                            } catch (Exception ignored) { }
                        }
                    });
                    break;
                }
                case "mobileSetSession": {
                    JSONObject a = args != null && args.length() > 0 ? args.optJSONObject(0) : null;
                    String idCopy = rpcId;
                    final JSONObject sessCopy = a;
                    account.execute(() -> {
                        try {
                            boolean ok = sessCopy != null && supabaseSession.importFromJson(sessCopy);
                            if (ok) sessionReady();
                            JSONObject r = new JSONObject()
                                    .put("ok", ok)
                                    .put("signedIn", supabaseSession.isSignedIn())
                                    .put("userId", supabaseSession.userId())
                                    .put("email", supabaseSession.email());
                            if (idCopy != null) reply(idCopy, r, null);
                        } catch (Exception e) {
                            if (idCopy != null) reply(idCopy, null, String.valueOf(e.getMessage()));
                        }
                    });
                    break;
                }
                default:
                    if (rpcId != null) reply(rpcId, null, "Unknown bridge method: " + method);
                    break;
            }
        } catch (Exception e) {
            if (rpcId != null) reply(rpcId, null, String.valueOf(e.getMessage()));
        }
    }

    /**
     * Save a generated file (docx/xlsx/pptx from docgen) into the phone's
     * public Downloads/OpenSlash collection via MediaStore. Synchronous JS
     * interface: returns "ok:<content-uri>" or "error:<message>". The file
     * really exists afterwards — callers must not claim success otherwise.
     */
    @JavascriptInterface
    public String saveFile(String name, String mime, String base64) {
        try {
            String safe = name == null ? "OpenSlash-file" : name.replaceAll("[/\\\\]", "_");
            byte[] bytes = android.util.Base64.decode(base64 == null ? "" : base64, android.util.Base64.DEFAULT);
            if (Build.VERSION.SDK_INT >= 29) {
                android.content.ContentValues values = new android.content.ContentValues();
                values.put(android.provider.MediaStore.Downloads.DISPLAY_NAME, safe);
                values.put(android.provider.MediaStore.Downloads.MIME_TYPE,
                        mime == null || mime.isEmpty() ? "application/octet-stream" : mime);
                values.put(android.provider.MediaStore.Downloads.RELATIVE_PATH,
                        android.os.Environment.DIRECTORY_DOWNLOADS + "/OpenSlash");
                Uri uri = activity.getContentResolver().insert(
                        android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                if (uri == null) return "error:MediaStore insert returned null";
                try (java.io.OutputStream out = activity.getContentResolver().openOutputStream(uri)) {
                    if (out == null) return "error:could not open output for " + safe;
                    out.write(bytes);
                }
                return "ok:" + uri.toString();
            }
            java.io.File dir = new java.io.File(activity.getExternalFilesDir(null), "OpenSlash");
            if (!dir.exists()) dir.mkdirs();
            java.io.File outFile = new java.io.File(dir, safe);
            try (java.io.FileOutputStream fos = new java.io.FileOutputStream(outFile)) {
                fos.write(bytes);
            }
            return "ok:" + outFile.getAbsolutePath();
        } catch (Exception e) {
            return "error:" + e.getMessage();
        }
    }

    // ── activity results ─────────────────────────────────────────────────────
    public void onFilesPicked(int resultCode, Intent data) {
        String id = pendingPickId;
        boolean isRpc = pendingPickIsRpc;
        pendingPickId = null;
        if (!isRpc) return;
        JSONArray files = new JSONArray();
        try {
            if (resultCode == android.app.Activity.RESULT_OK && data != null && data.getData() != null) {
                Uri uri = data.getData();
                JSONObject f = new JSONObject();
                f.put("name", displayName(uri));
                f.put("size", sizeOf(uri));
                f.put("ref", uri.toString());
                f.put("mimeType", activity.getContentResolver().getType(uri));
                files.put(f);
            }
            if (id != null) reply(id, new JSONObject().put("files", files), null);
        } catch (Exception e) {
            if (id != null) reply(id, null, String.valueOf(e.getMessage()));
        }
    }

    private String displayName(Uri uri) {
        String name = uri.getLastPathSegment();
        try (android.database.Cursor c = activity.getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int i = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                if (i >= 0) name = c.getString(i);
            }
        } catch (Exception ignored) { }
        return name == null || name.isEmpty() ? "file" : name;
    }

    private long sizeOf(Uri uri) {
        try (android.database.Cursor c = activity.getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int i = c.getColumnIndex(android.provider.OpenableColumns.SIZE);
                if (i >= 0) return c.getLong(i);
            }
        } catch (Exception ignored) { }
        return -1;
    }

    private static String sanitize(String name) {
        String s = name == null ? "file" : name.replaceAll("[^A-Za-z0-9._-]", "_");
        return s.isEmpty() ? "file" : s;
    }

    // ── dictation + speech ───────────────────────────────────────────────────
    private void sessionReady() {
        activity.runOnUiThread(() -> {
            if (activity.isDestroyed() || activity.isFinishing()) return;
            TaskAlerts.configure(activity);
            activity.requestNotifications(false, null);
        });
    }

    void onMicPermission(boolean granted) {
        if (!waitingForMic) return;
        waitingForMic = false;
        if (granted) startRecognizer();
        else emitDictationState("stop");
    }

    private void cancelDictation() {
        waitingForMic = false;
        if (recognizer != null) {
            recognizer.cancel();
            recognizer.destroy();
            recognizer = null;
        }
    }

    void destroy() {
        cancelDictation();
        account.shutdown();
    }

    private void startDictation() {
        activity.runOnUiThread(() -> {
            if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                if (waitingForMic) return;
                waitingForMic = true;
                activity.requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_DICTATION);
                emitDictationState("permission");
                return;
            }
            startRecognizer();
        });
    }

    private void startRecognizer() {
        try {
            if (recognizer != null) recognizer.destroy();
            recognizer = SpeechRecognizer.createSpeechRecognizer(activity);
            SpeechRecognizer owner = recognizer;
            recognizer.setRecognitionListener(new RecognitionListener() {
                @Override public void onReadyForSpeech(Bundle p) { if (owner == recognizer) emitDictationState("start"); }
                @Override public void onBeginningOfSpeech() { }
                @Override public void onRmsChanged(float r) { }
                @Override public void onBufferReceived(byte[] b) { }
                @Override public void onEndOfSpeech() { }
                @Override public void onError(int e) {
                    if (owner != recognizer) return;
                    owner.destroy();
                    recognizer = null;
                    emitDictationState("stop");
                }
                @Override public void onResults(Bundle results) {
                    if (owner != recognizer) return;
                    owner.destroy();
                    recognizer = null;
                    ArrayList<String> matches = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    if (matches != null && !matches.isEmpty()) emitDictationText(matches.get(0));
                    emitDictationState("stop");
                }
                @Override public void onPartialResults(Bundle p) { }
                @Override public void onEvent(int t, Bundle p) { }
            });
            Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false);
            try {
                String raw = activity.getSharedPreferences("slash_agent_config", android.content.Context.MODE_PRIVATE)
                        .getString("exec_prefs", "{}");
                String voiceLang = raw != null ? new JSONObject(raw).optString("voiceLang", "") : "";
                if (!voiceLang.isEmpty()) intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, voiceLang);
            } catch (Exception ignored) { }
            recognizer.startListening(intent);
        } catch (Exception e) {
            emitDictationState("stop");
        }
    }

    private void emitDictationText(String text) {
        JSONObject detail = new JSONObject();
        try { detail.put("type", "dictation.text").put("text", text); } catch (Exception ignored) { }
        JSONObject ev = new JSONObject();
        try { ev.put("detail", detail); } catch (Exception ignored) { }
        dispatchDictation(detail);
    }

    private void emitDictationState(String phase) {
        JSONObject detail = new JSONObject();
        try { detail.put("type", "voice.state").put("phase", phase); } catch (Exception ignored) { }
        dispatchDictation(detail);
    }

    private void dispatchDictation(JSONObject detail) {
        String script = "window.dispatchEvent(new CustomEvent('slash:dictation',{detail:" + detail + "}))";
        activity.runOnUiThread(() -> activity.evaluateInWebView(script));
    }

    // ── downloads ────────────────────────────────────────────────────────────
    private boolean saveToDownloads(String ref, String name) throws Exception {
        File src = new File(ref);
        Uri target;
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.Downloads.DISPLAY_NAME, sanitize(name));
            values.put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream");
            values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
            target = activity.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (target == null) return false;
        } else {
            File dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
            target = Uri.fromFile(new File(dir, sanitize(name)));
        }
        try (InputStream in = ref.startsWith("content://")
                ? activity.getContentResolver().openInputStream(Uri.parse(ref))
                : new java.io.FileInputStream(src);
             OutputStream out = activity.getContentResolver().openOutputStream(target)) {
            if (in == null || out == null) return false;
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return true;
        }
    }

    // ── Java → JS ────────────────────────────────────────────────────────────
    public void emitEvent(JSONObject event) {
        android.util.Log.i("SlashBridge", "event " + event.optString("type") + " run=" + event.optString("runId"));
        String script = "window.__slashNativeEvent && window.__slashNativeEvent(" + JSONObject.quote(event.toString()) + ")";
        activity.runOnUiThread(() -> activity.evaluateInWebView(script));
    }

    private void reply(String rpcId, JSONObject result, String error) {
        JSONObject envelope = new JSONObject();
        try {
            envelope.put("id", rpcId);
            if (error != null) {
                envelope.put("ok", false);
                envelope.put("error", error);
            } else {
                envelope.put("ok", true);
                if (result == null) envelope.put("result", JSONObject.NULL);
                else envelope.put("result", result);
            }
        } catch (Exception ignored) { }
        String script = "window.__slashNativeResult && window.__slashNativeResult(" + JSONObject.quote(envelope.toString()) + ")";
        activity.runOnUiThread(() -> activity.evaluateInWebView(script));
    }
}
