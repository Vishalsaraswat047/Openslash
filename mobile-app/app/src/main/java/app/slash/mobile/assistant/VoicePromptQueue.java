package app.slash.mobile.assistant;

import android.content.Context;
import android.content.SharedPreferences;
import android.webkit.WebView;

import org.json.JSONArray;

import java.util.ArrayList;

/**
 * Hands voice prompts from the floating assistant to the chat surface
 * without foregrounding OpenSlash: prompts are persisted on-device and
 * injected into the (possibly backgrounded) MainActivity WebView via the
 * internal window.__slashVoiceCommand bridge. Local tasks then
 * run behind the assistant and their results land in the persistent chat;
 * if the shell is not alive yet, the queue drains on next launch.
 */
public final class VoicePromptQueue {

    private static final String PREFS = "slash_voice_queue";
    private static final String KEY = "prompts";

    private static Context appCtx;
    private static WebView webView;
    private static boolean delivering;

    private VoicePromptQueue() { }

    public static synchronized void register(Context ctx, WebView wv) {
        appCtx = ctx.getApplicationContext();
        webView = wv;
    }

    public static synchronized void unregister(WebView wv) {
        if (webView == wv) webView = null;
    }

    public static synchronized void enqueue(Context ctx, String prompt) {
        if (prompt == null || prompt.trim().isEmpty()) return;
        appCtx = ctx.getApplicationContext();
        ArrayList<String> q = load();
        q.add(prompt.trim());
        save(q);
        tryDeliver();
    }

    /** Inject queued prompts into the chat WebView, one at a time. */
    public static synchronized void tryDeliver() {
        if (delivering || webView == null || appCtx == null) return;
        final ArrayList<String> q = load();
        if (q.isEmpty()) return;
        final WebView wv = webView;
        final String prompt = q.get(0);
        delivering = true;
        final int[] attempts = {0};
        final Runnable[] self = new Runnable[1];
        self[0] = () -> {
            synchronized (VoicePromptQueue.class) {
                ArrayList<String> cur = load();
                if (webView != wv || cur.isEmpty() || !cur.get(0).equals(prompt)) {
                    delivering = false;
                    return;
                }
                final String quoted = org.json.JSONObject.quote(prompt);
                wv.evaluateJavascript(
                        "(window.__slashVoiceCommand ? (window.__slashVoiceCommand(" + quoted + "), 'true') : 'false')",
                        value -> {
                            if ("\"true\"".equals(value)) {
                                synchronized (VoicePromptQueue.class) {
                                    ArrayList<String> now = load();
                                    if (!now.isEmpty() && now.get(0).equals(prompt)) {
                                        now.remove(0);
                                        save(now);
                                    }
                                    delivering = false;
                                }
                                tryDeliver();
                            } else if (attempts[0]++ < 120) {
                                wv.postDelayed(self[0], 500);
                            } else {
                                // Handler never appeared; keep queued for the
                                // next MainActivity/page load instead of losing it.
                                synchronized (VoicePromptQueue.class) { delivering = false; }
                            }
                        });
            }
        };
        wv.postDelayed(self[0], 300);
    }

    private static ArrayList<String> load() {
        ArrayList<String> out = new ArrayList<>();
        if (appCtx == null) return out;
        try {
            String raw = prefs().getString(KEY, "[]");
            JSONArray arr = new JSONArray(raw == null ? "[]" : raw);
            for (int i = 0; i < arr.length(); i++) out.add(arr.optString(i, ""));
        } catch (Exception ignored) { }
        out.removeIf(s -> s == null || s.trim().isEmpty());
        return out;
    }

    private static void save(ArrayList<String> q) {
        if (appCtx == null) return;
        try {
            JSONArray arr = new JSONArray(q);
            prefs().edit().putString(KEY, arr.toString()).apply();
        } catch (Exception ignored) { }
    }

    private static SharedPreferences prefs() {
        return appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
