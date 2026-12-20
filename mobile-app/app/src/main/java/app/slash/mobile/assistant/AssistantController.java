package app.slash.mobile.assistant;

import android.content.Context;
import android.content.Intent;
import android.media.MediaRecorder;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.util.Base64;
import android.util.Log;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Locale;
import java.util.concurrent.Executors;

import app.slash.mobile.BuildConfig;
import app.slash.mobile.RingClient;
import app.slash.mobile.TaskAlerts;
import app.slash.mobile.automation.SlashLiveService;
import app.slash.mobile.connect.SupabaseSession;

/**
 * Shared voice logic for the floating assistant (VoiceInteractionSession and
 * AssistantActivity).
 *
 * Speech path: Android allows only one mic owner at a time, so the two
 * engines never run together. When ElevenLabs is configured on the backend
 * and the user is signed in, we record with MediaRecorder and upload on
 * Stop to the backend /api/voice/transcribe proxy (ElevenLabs Scribe; the
 * API key lives only in server env — never in this APK). Otherwise the
 * Android SpeechRecognizer is the fallback and streams partials. The
 * overlay labels the active provider truthfully.
 */
public final class AssistantController implements RecognitionListener {

    private final Context ctx;
    private final AssistantOverlay overlay;
    private final Runnable onSendHide;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final boolean activityHost;

    private static volatile AssistantController active;
    private static final java.util.concurrent.ExecutorService VOICE = Executors.newFixedThreadPool(3);
    private final String conversation = "voice_" + java.util.UUID.randomUUID();
    private int interaction;
    private boolean processing;

    private SpeechRecognizer recognizer;
    private MediaRecorder recorder;
    private File audioFile;
    private boolean listening;
    private boolean liveMode;
    private boolean stopped;
    private boolean elevenChecked;
    private boolean elevenConfigured;
    private int consecutiveErrors;
    private boolean pendingVoiceResult;
    private int recordingSeq;

    public AssistantController(Context ctx, AssistantOverlay overlay, Runnable onSendHide) {
        this(ctx, overlay, onSendHide, false);
    }

    public AssistantController(Context ctx, AssistantOverlay overlay, Runnable onSendHide,
                               boolean activityHost) {
        this.ctx = ctx.getApplicationContext();
        this.overlay = overlay;
        this.onSendHide = onSendHide;
        this.activityHost = activityHost;
        active = this;
        // AgentRunner reports each finished run here so live results also
        // appear in front of the user, not only in chat. OpenSlash has no
        // TTS: results are shown as text, never spoken aloud.
        SlashLiveService.finishHandler = ok -> handler.post(() -> onExternalTaskDone(ok));
        checkElevenLabs();
    }

    private void checkElevenLabs() {
        VOICE.execute(() -> {
            boolean ok = false;
            try {
                HttpURLConnection conn = (HttpURLConnection) new URL(
                        BuildConfig.BACKEND_URL.replaceAll("/+$", "") + "/api/voice/status").openConnection();
                conn.setConnectTimeout(10_000);
                conn.setReadTimeout(20_000);
                if (conn.getResponseCode() == 200) {
                    String text = readAll(conn);
                    ok = new JSONObject(text).optBoolean("configured", false);
                }
            } catch (Exception ignored) { ok = false; }
            final boolean configured = ok;
            handler.post(() -> {
                elevenConfigured = configured;
                elevenChecked = true;
                if (!listening && !processing && !stopped) {
                    overlay.setStatus(providerLabel() + " ready");
                }
            });
        });
    }

    private String providerLabel() {
        if (!elevenConfigured) return "Android speech (ElevenLabs not configured)";
        return new SupabaseSession(ctx).isSignedIn()
                ? "ElevenLabs speech"
                : "Android speech (sign in for ElevenLabs)";
    }

    public void startListening() {
        if (stopped || listening || processing) return;
        if (ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            overlay.setStatus("Allow microphone access to speak to OpenSlash.");
            overlay.setListening(false);
            return;
        }
        // ElevenLabs path owns the mic alone: record now, upload on Stop.
        // Running SpeechRecognizer at the same time makes Google's service
        // refuse the mic ("cannot record now as OpenSlash is recording").
        if (elevenConfigured && new SupabaseSession(ctx).isSignedIn()) {
            if (ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                overlay.setStatus("Microphone permission missing — grant it in Android Settings.");
                overlay.setListening(false);
                return;
            }
            try { if (recognizer != null) recognizer.cancel(); } catch (Exception ignored) { }
            overlay.setStatus("Recording… · ElevenLabs speech");
            /* pill text updates on state changes only (no per-cycle churn) */
            overlay.setListening(true);
            listening = true;
            startRecording();
            if (recorder == null) {
                listening = false;
                overlay.setStatus("Microphone unavailable — tap the mic to retry.");
                overlay.setListening(false);
            } else {
                // Realtime auto-finish: if the user never taps Stop, send
                // after 20s instead of recording forever.
                final int seq = ++recordingSeq;
                handler.postDelayed(() -> {
                    if (recorder != null && recordingSeq == seq && !stopped) {
                        listening = false;
                        finishUtterance("");
                    }
                }, 20_000);
            }
            return;
        }
        try {
            if (recognizer == null) {
                recognizer = SpeechRecognizer.createSpeechRecognizer(ctx);
                recognizer.setRecognitionListener(this);
            }
            Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
            intent.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
            // Any-language realtime: device locale first, plus the
            // recognizer's own language detection/switching (Android 13+;
            // harmlessly ignored on older engines). ElevenLabs Scribe
            // (when configured) auto-detects on the server side.
            String langTag = Locale.getDefault().toLanguageTag();
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, langTag);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, langTag);
            intent.putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_DETECTION, true);
            intent.putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH, true);
            overlay.setStatus(liveMode ? "Live Mode · Listening…" : "Listening… · " + providerLabel());
            /* pill text updates on state changes only (no per-cycle churn) */
            overlay.setListening(true);
            listening = true;
            recognizer.startListening(intent);
        } catch (Exception e) {
            overlay.setStatus("Speech unavailable: " + e.getMessage());
        }
    }

    private void startRecording() {
        try {
            stopRecording();
            deleteRecording();
            audioFile = File.createTempFile("assistant-audio-", ".m4a", ctx.getCacheDir());
            recorder = android.os.Build.VERSION.SDK_INT >= 31 ? new MediaRecorder(ctx) : new MediaRecorder();
            recorder.setAudioSource(MediaRecorder.AudioSource.MIC);
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
            recorder.setAudioSamplingRate(16000);
            recorder.setAudioChannels(1);
            recorder.setOutputFile(audioFile.getAbsolutePath());
            recorder.prepare();
            recorder.start();
        } catch (Exception ignored) {
            try { if (recorder != null) recorder.release(); } catch (Exception ignored2) { }
            recorder = null;
            deleteRecording();
        }
    }

    private void deleteRecording() {
        if (audioFile != null) {
            audioFile.delete();
            audioFile = null;
        }
    }

    private void stopRecording() {
        try {
            if (recorder != null) {
                try { recorder.stop(); } catch (Exception ignored) { }
                recorder.release();
                recorder = null;
            }
        } catch (Exception ignored) { recorder = null; }
    }

    private byte[] stopRecordingBytes() {
        try {
            if (recorder != null) {
                try { recorder.stop(); } catch (Exception ignored) { }
                recorder.release();
                recorder = null;
            }
            if (audioFile != null && audioFile.isFile() && audioFile.length() > 0) {
                try (FileInputStream in = new FileInputStream(audioFile)) {
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
                    return bos.toByteArray();
                }
            }
        } catch (Exception ignored) { }
        finally { deleteRecording(); }
        return new byte[0];
    }

    public void stopListening() {
        interaction++;
        processing = false;
        recordingSeq++;
        listening = false;
        try { if (recognizer != null) recognizer.cancel(); } catch (Exception ignored) { }
        stopRecording();
        deleteRecording();
        overlay.setListening(false);
    }

    public void stopAll() {
        stopped = true;
        stopListening();
        overlay.setStatus("Stopped");
        overlay.setListening(false);
    }

    public boolean isRecording() { return recorder != null; }

    /** Stop button: while recording for ElevenLabs it finalizes + uploads;
     *  otherwise it cuts Live Mode (mic tap still works for one-off asks). */
    public void handleStopTap() {
        if (recorder != null) {
            listening = false;
            finishUtterance("");
        } else {
            endLive("Live Mode off");
        }
    }

    /** End Live Mode: stop listening and hide the dongle chip + live pill. */
    public void endLive(String status) {
        liveMode = false;
        stopListening();
        overlay.setLive(false);
        overlay.setStatus(status);
        overlay.setListening(false);
        LiveDongle.hide(ctx);
        SlashLiveService.stop(ctx);
    }

    private void showLivePill(String text) {
        try { SlashLiveService.start(ctx, "OpenSlash Live", text); } catch (Exception ignored) { }
    }

    private void updateLivePill(String text) {
        if (!liveMode) return;
        LiveDongle.setStatus(text);
        try {
            if (SlashLiveService.running) SlashLiveService.update(ctx, text);
            else showLivePill(text);
        } catch (Exception ignored) { }
    }

    /** "cut it" / "stop live mode" / plain "stop" while live ends the loop. */
    private boolean isLiveStopPhrase(String text) {
        if (!liveMode || text == null) return false;
        String t = text.trim().toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z ]", "").trim().replaceAll(" +", " ");
        if (t.isEmpty()) return false;
        if (t.equals("stop") || t.equals("cut it") || t.equals("cut")
                || t.equals("stop listening") || t.equals("stop assistant")
                || t.equals("thats all") || t.equals("never mind") || t.equals("nevermind")) {
            return true;
        }
        return t.contains("live mode") && (t.contains("stop") || t.contains("end")
                || t.contains("exit") || t.contains("cut"));
    }

    public void setLiveMode(boolean on) {
        liveMode = on;
        overlay.setLive(on);
        if (on) {
            showLivePill("Live — listening");
            if (!listening) startListening();
        } else {
            endLive("Live Mode off");
        }
    }

    public boolean isLiveMode() { return liveMode; }

    public void destroy() {
        stopped = true;
        if (active == this) active = null;
        SlashLiveService.finishHandler = null;
        if (liveMode) SlashLiveService.stop(ctx);
        LiveDongle.hide(ctx);
        stopListening();
        try { if (recognizer != null) recognizer.destroy(); } catch (Exception ignored) { }
        recognizer = null;
        handler.removeCallbacksAndMessages(null);
    }

    /**
     * OpenSlash is voice-in, notification-out: no TTS, no spoken output.
     * Results are shown as text in the overlay and in the notification centre.
     */
    private void speak(String text) {
        try {
            if (text != null && !text.trim().isEmpty()) {
                String shown = text.trim();
                overlay.setStatus(shown.length() > 80 ? shown.substring(0, 79) + "…" : shown);
            }
        } catch (Exception ignored) { }
        onTtsDone();
    }

    private void onTtsDone() {
        handler.post(() -> {
            if (stopped) return;
            overlay.setListening(false);
            resumeLive(400);
        });
    }

    private void resumeLive(long delay) {
        if (!liveMode || stopped) return;
        int turn = interaction;
        handler.postDelayed(() -> {
            if (turn == interaction && liveMode && !stopped) startListening();
        }, delay);
    }

    /** A chat run finished: show its result as text (no TTS anywhere). */
    private void onExternalTaskDone(boolean ok) {
        if (!pendingVoiceResult) return;
        pendingVoiceResult = false;
        if (stopped) return;
        String status = SlashLiveService.lastFinishStatus;
        String shown = (status == null || status.trim().isEmpty())
                ? (ok ? "Done ✓" : "Needs attention — see chat")
                : status.trim();
        if (shown.length() > 240) shown = shown.substring(0, 240) + "…";
        overlay.setTranscript(shown);
        overlay.setStatus(ok ? "Done ✓ — also in chat" : "Needs attention — see chat");
        updateLivePill(ok ? "Done — result is in OpenSlash chat" : "Needs attention — see chat");
        try { if (recognizer != null) recognizer.cancel(); } catch (Exception ignored) { }
        listening = false;
        String spoken = ok
                ? (shown.length() <= 140 ? shown : "Done. See OpenSlash chat for details.")
                : "That needs attention. See chat.";
        speak(spoken);
        if (activityHost && liveMode) {
            // Chat returns to front first (AgentRunner stealth return);
            // bring the assistant back over it so the loop can continue.
            handler.postDelayed(() -> {
                try {
                    Intent i = new Intent(ctx, AssistantActivity.class);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                            | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                    ctx.startActivity(i);
                } catch (Exception ignored) { }
            }, 1200);
        }
    }

    /** Final transcript: prefer ElevenLabs (backend proxy), fallback recognizer text. */
    private void finishUtterance(String recognizerText) {
        overlay.setListening(false);
        byte[] audio = stopRecordingBytes();
        String interim = recognizerText == null ? "" : recognizerText.trim();
        if (isLiveStopPhrase(interim)) {
            endLive("Live Mode off");
            speak("Live mode off");
            return;
        }
        if (audio.length > 2000 && !stopped) {
            overlay.setStatus("Transcribing…");
            processing = true;
            final int turn = interaction;
            VOICE.execute(() -> {
                String elevenText = transcribeViaBackend(audio);
                final String chosen = elevenText != null && !elevenText.trim().isEmpty()
                        ? elevenText.trim() : interim;
                handler.post(() -> {
                    if (stopped || turn != interaction) return;
                    processing = false;
                    if (chosen.isEmpty()) {
                        overlay.setStatus(liveMode ? "Listening…" : "Didn't catch that.");
                        resumeLive(700);
                    } else if (isLiveStopPhrase(chosen)) {
                        endLive("Live Mode off");
                        speak("Live mode off");
                    } else {
                        sendPrompt(chosen);
                    }
                });
            });
        } else if (!interim.isEmpty()) {
            sendPrompt(interim);
        } else {
            overlay.setStatus(liveMode ? "Listening…" : "Didn't catch that.");
            resumeLive(700);
        }
    }

    private String transcribeViaBackend(byte[] audio) {
        try {
            String jwt = new SupabaseSession(ctx).accessToken();
            if (jwt == null || jwt.isEmpty()) return null;
            JSONObject body = new JSONObject()
                    .put("audioBase64", Base64.encodeToString(audio, Base64.NO_WRAP))
                    .put("mimeType", "audio/mp4");
            HttpURLConnection conn = (HttpURLConnection) new URL(
                    BuildConfig.BACKEND_URL.replaceAll("/+$", "") + "/api/voice/transcribe").openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(15_000);
            conn.setReadTimeout(60_000);
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setRequestProperty("Authorization", "Bearer " + jwt);
            conn.setDoOutput(true);
            try (OutputStream out = conn.getOutputStream()) {
                out.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }
            int code = conn.getResponseCode();
            String text = readAll(conn);
            if (code < 200 || code >= 300) return null;
            String t = new JSONObject(text).optString("text", "");
            return t.isEmpty() ? null : t;
        } catch (Exception e) {
            Log.i("SlashAssistant", "elevenlabs transcribe failed: " + e.getMessage());
            return null;
        }
    }

    private static String readAll(HttpURLConnection conn) throws Exception {
        java.io.InputStream in = conn.getResponseCode() >= 400 ? conn.getErrorStream() : conn.getInputStream();
        if (in == null) return "";
        try (java.io.BufferedReader r = new java.io.BufferedReader(
                new java.io.InputStreamReader(in, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) sb.append(line);
            return sb.toString();
        }
    }

    private void sendPrompt(String text) {
        String prompt = text == null ? "" : text.trim();
        if (prompt.isEmpty()) return;
        consecutiveErrors = 0;
        overlay.setTranscript(prompt);
        String user = new SupabaseSession(ctx).userId();
        if (!user.isEmpty()) {
            // The system assistant can run with no activity or WebView alive.
            // Hand off directly to the same command endpoint as the virtual ring.
            submitCloud(prompt, user);
            return;
        }
        overlay.setStatus("Working in OpenSlash — results in chat…");
        pendingVoiceResult = true;
        // No spoken ack in Live Mode — it stutters the continuous loop.
        // Keep listening for the next task while this one runs behind.
        if (!liveMode) speak("Working on it");
        else resumeLive(800);
        // Tasks run behind the assistant; results land in the persistent
        // chat. OpenSlash is NOT brought to the foreground for this.
        VoicePromptQueue.enqueue(ctx, prompt);
        updateLivePill("Working on it — results will be in chat");
        if (!liveMode) {
            handler.postDelayed(() -> { if (onSendHide != null) onSendHide.run(); }, 900);
        }
    }

    private void submitCloud(String prompt, String user) {
        processing = true;
        int turn = interaction;
        String requestId = java.util.UUID.randomUUID().toString();
        overlay.setStatus("Processing…");
        updateLivePill("Processing your request");
        VOICE.execute(() -> {
            String result;
            String status;
            try {
                if (!user.equals(new SupabaseSession(ctx).userId())) throw new IllegalStateException("Account changed");
                JSONObject body = new JSONObject().put("transcript", prompt)
                        .put("threadId", conversation).put("idempotencyKey", requestId);
                JSONObject response = new RingClient(ctx).request("/api/ring/command", "POST", body);
                int code = response.optInt("status");
                JSONObject data = response.getJSONObject("data");
                if (code < 200 || code >= 300) {
                    status = "Needs attention";
                    result = code == 401 ? "Sign in to OpenSlash again." : "I couldn't confirm this request. Check Notifications.";
                } else {
                    String state = data.optString("state", data.optString("status"));
                    if (state.contains("approval")) status = "Review in Notifications";
                    else if (state.equals("failed")) status = "Needs attention";
                    else if (state.equals("completed")) status = "Completed";
                    else status = "Working · See Notifications";
                    result = data.optString("replyText", status);
                    if (result.isEmpty()) result = status;
                    TaskAlerts.refreshForeground();
                }
            } catch (Exception unavailable) {
                status = "Connection interrupted";
                result = "I couldn't confirm this request. Check Notifications before retrying.";
            }
            final String shown = result;
            final String label = status;
            handler.post(() -> {
                if (stopped || turn != interaction) return;
                processing = false;
                if (!user.equals(new SupabaseSession(ctx).userId())) { endLive("Account changed"); return; }
                overlay.setTranscript(shown);
                overlay.setStatus(label);
                updateLivePill(label);
                speak(shown.length() < 280 ? shown : label + ". Open Notifications for details.");
            });
        });
    }

    // ── RecognitionListener ────────────────────────────────────────────────

    @Override public void onReadyForSpeech(Bundle params) { overlay.setStatus("Listening…"); }
    @Override public void onBeginningOfSpeech() { }
    @Override public void onRmsChanged(float rmsdB) { }
    @Override public void onBufferReceived(byte[] buffer) { }
    @Override public void onEndOfSpeech() { overlay.setStatus("Processing…"); }

    @Override
    public void onPartialResults(Bundle results) {
        ArrayList<String> matches = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        if (matches != null && !matches.isEmpty()) overlay.setTranscript(matches.get(0));
    }

    @Override
    public void onResults(Bundle results) {
        if (stopped || !listening || recorder != null) return;
        listening = false;
        ArrayList<String> matches = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        String text = matches != null && !matches.isEmpty() ? matches.get(0) : "";
        finishUtterance(text);
    }

    @Override
    public void onError(int error) {
        if (stopped || !listening || recorder != null) return;
        listening = false;
        consecutiveErrors++;
        String msg;
        switch (error) {
            case SpeechRecognizer.ERROR_AUDIO: msg = "Audio error — try again."; break;
            case SpeechRecognizer.ERROR_NETWORK: msg = "Network unavailable for speech."; break;
            case SpeechRecognizer.ERROR_NO_MATCH: msg = "No match — processing what was recorded…"; finishUtterance(""); return;
            case SpeechRecognizer.ERROR_SPEECH_TIMEOUT: msg = "No speech heard."; break;
            case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS: msg = "Microphone permission missing — grant it in Android Settings."; break;
            default: msg = "Speech error (" + error + ").";
        }
        if (liveMode && error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) msg = "Listening…";
        overlay.setStatus(msg);
        overlay.setListening(false);
        try { if (recorder != null) { recorder.stop(); recorder.release(); recorder = null; } } catch (Exception ignored) { recorder = null; }
        if (consecutiveErrors < 4) resumeLive(900);
    }

    @Override public void onEvent(int eventType, Bundle params) { }
}
