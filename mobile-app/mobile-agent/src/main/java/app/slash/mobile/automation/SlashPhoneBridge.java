package app.slash.mobile.automation;

import android.util.Base64;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Single entry point the OpenSlash Android shell (or a future embedded
 * MCP server in the style of DroidPod's libtsfunnel.so) calls to execute
 * one phone_* tool. Wire format is IDENTICAL to the DroidPod contract:
 * verdict JSON first line, settled screen tree after; screenshots travel
 * as base64 JPEG alongside (field `screenshot_b64`).
 *
 * Canonical lane (docs/OPENMES_MOBILE_DROIDPOD.md):
 *   1. phone-control via this bridge (on-device) OR a paired DroidPod phone
 *      over remote MCP (@ride/mobile-execution DroidPodClient) — same tools.
 *   2. android-build (Gradle) and adb fallback never masquerade as this lane.
 */
public final class SlashPhoneBridge {

    private SlashPhoneBridge() { }

    public static boolean isReady() {
        return SlashAccessibilityService.instance != null;
    }

    /** Execute one tool. `argsJson` may be null/empty. Never throws. */
    public static String call(String tool, String argsJson) {
        try {
            JSONObject args = (argsJson == null || argsJson.isEmpty()) ? new JSONObject() : new JSONObject(argsJson);
            // Fast realtime web context: network-only, no accessibility
            // needed, no browser launch — accurate snippets in ~1-3s.
            if ("phone_web_context".equals(tool)) {
                return webContext(args);
            }
            SlashAccessibilityService a11y = SlashAccessibilityService.instance;
            if (a11y == null) {
                return ActionOutcome.notSent("accessibility_disabled",
                        "Slash accessibility service is not running. Enable it in Settings > Accessibility.")
                        .toText();
            }
            // REA Execution kill-switches (Settings → REA Execution, synced
            // via setExecutionPrefs): mobile automation off refuses every
            // mutating tool; browser automation off refuses URL opens.
            try {
                String rawPrefs = a11y.getSharedPreferences("slash_agent_config", android.content.Context.MODE_PRIVATE)
                        .getString("exec_prefs", "{}");
                JSONObject prefs = rawPrefs != null && !rawPrefs.isEmpty() ? new JSONObject(rawPrefs) : new JSONObject();
                boolean mutating = tool != null && (tool.equals("phone_click") || tool.equals("phone_type")
                        || tool.equals("phone_scroll") || tool.equals("phone_global_action")
                        || tool.equals("phone_open_app") || tool.equals("phone_open_url")
                        || tool.equals("phone_reply_notification") || tool.equals("phone_clipboard_set")
                        || tool.equals("phone_share") || tool.equals("phone_dial")
                        || tool.equals("phone_open_app_settings"));
                if (mutating && !prefs.optBoolean("mobileAuto", true)) {
                    return ActionOutcome.notSent("disabled_by_settings",
                            "Mobile automation is off (Settings → REA Execution). Turn it on to let OpenSlash control apps.")
                            .toText();
                }
                if ("phone_open_url".equals(tool) && !prefs.optBoolean("browserAuto", true)) {
                    return ActionOutcome.notSent("disabled_by_settings",
                            "Browser automation is off (Settings → REA Execution).")
                            .toText();
                }
            } catch (Exception ignored) { }
            switch (tool == null ? "" : tool) {
                case "phone_status": {
                    JSONObject st = a11y.statusJson();
                    // Merge notification-listener health when available.
                    SlashNotificationListenerService nls = SlashNotificationListenerService.instance;
                    st.put("notification_listener_enabled", nls != null);
                    if (nls != null) st.put("caller_id", nls.callerId);
                    return st.toString();
                }
                case "phone_get_tree": {
                    int maxNodes = clamp(args.optInt("max_nodes", 120), 10, 300);
                    ScreenSnapshot snap = a11y.capture();
                    if (SlashAccessibilityService.isSensitivePackage(snap.foregroundPackage)) {
                        return ActionOutcome.notSent(ActionOutcome.ERR_BLOCKED_APP, "Protected app on screen.")
                                .withScreen("screen: package=" + snap.foregroundPackage + " error=blocked_app nodes=0").toText();
                    }
                    String rendered = snap.render();
                    if (maxNodes < snap.nodes.size()) {
                        // Cheap line cap (full tiered trim lives in DroidPod ScreenTree).
                        String[] lines = rendered.split("\n");
                        StringBuilder sb = new StringBuilder();
                        int kept = 0;
                        for (String l : lines) {
                            if (l.startsWith("[")) { if (kept >= maxNodes) break; kept++; }
                            sb.append(l).append('\n');
                        }
                        rendered = sb.toString().trim();
                    }
                    JSONObject v = new JSONObject();
                    v.put("nodes", snap.nodes.size());
                    v.put("truncated", snap.truncated);
                    return v.toString() + "\n" + rendered;
                }
                case "phone_screenshot": {
                    AtomicReference<ActionOutcome> err = new AtomicReference<>();
                    byte[] jpg = a11y.takeScreenshotJpeg(args.optInt("quality", 75), err);
                    if (jpg == null) {
                        ActionOutcome o = err.get() != null ? err.get()
                                : ActionOutcome.notSent("screenshot_failed", "Screenshot failed.");
                        return o.toText();
                    }
                    JSONObject v = new JSONObject();
                    v.put("screenshot_b64", Base64.encodeToString(jpg, Base64.NO_WRAP));
                    v.put("mime_type", "image/jpeg");
                    return v.toString();
                }
                case "phone_wait": {
                    String text = optStr(args, "text");
                    String gone = optStr(args, "text_gone");
                    String pkg = optStr(args, "package");
                    if (text == null && gone == null && pkg == null) {
                        return ActionOutcome.notSent(ActionOutcome.ERR_INVALID_ARGS,
                                "phone_wait needs text, text_gone, or package.").toText();
                    }
                    return a11y.waitFor(text, gone, args.optBoolean("exact", false), pkg,
                            args.optInt("timeout_ms", 5000)).toText();
                }
                case "phone_click": {
                    Integer nodeId = args.has("node_id") ? args.optInt("node_id") : null;
                    Integer x = args.has("x") ? args.optInt("x") : null;
                    Integer y = args.has("y") ? args.optInt("y") : null;
                    return a11y.click(nodeId, optStr(args, "text"), optStr(args, "res_id"), x, y,
                            args.optBoolean("long_click", false)).toText();
                }
                case "phone_type": {
                    Integer nodeId = args.has("node_id") ? args.optInt("node_id") : null;
                    String text = args.has("text") ? args.optString("text") : null;
                    boolean submit = args.optBoolean("submit", false);
                    if (text == null && !submit) {
                        return ActionOutcome.notSent(ActionOutcome.ERR_INVALID_ARGS, "phone_type needs text (or submit:true).").toText();
                    }
                    return a11y.typeText(nodeId, text, args.optBoolean("append", false), submit).toText();
                }
                case "phone_scroll": {
                    return a11y.scroll(args.optString("direction", "down"),
                            args.has("node_id") ? args.optInt("node_id") : null,
                            optStr(args, "until_text"), args.optBoolean("exact", false),
                            clamp(args.optInt("max_scrolls", 8), 1, 25)).toText();
                }
                case "phone_global_action":
                    return a11y.globalAction(args.optString("action", "")).toText();
                case "phone_list_apps": {
                    String q = optStr(args, "query");
                    org.json.JSONArray apps = new org.json.JSONArray();
                    int count = 0;
                    for (String[] a : a11y.launchableApps()) {
                        if (q != null && !q.isEmpty()
                                && !a[0].toLowerCase().contains(q.toLowerCase())
                                && !a[1].toLowerCase().contains(q.toLowerCase())) continue;
                        JSONObject o = new JSONObject();
                        o.put("name", a[0]); o.put("package", a[1]);
                        apps.put(o); count++;
                    }
                    JSONObject v = new JSONObject();
                    v.put("count", count); v.put("apps", apps);
                    return v.toString();
                }
                case "phone_open_app": {
                    String app = optStr(args, "app");
                    if (app == null || app.isEmpty()) {
                        return ActionOutcome.notSent(ActionOutcome.ERR_INVALID_ARGS, "phone_open_app needs app.").toText();
                    }
                    return a11y.openApp(app).toText();
                }
                case "phone_open_url": {
                    String url = optStr(args, "url");
                    if (url == null || !(url.startsWith("https://") || url.startsWith("http://"))) {
                        if (!args.optBoolean("allow_deep_link", false) || url == null
                                || url.startsWith("intent:") || url.startsWith("file:") || url.startsWith("content:")
                                || url.startsWith("javascript:") || url.startsWith("data:")) {
                            return ActionOutcome.notSent("blocked_scheme", "Only http(s) URLs (or allow_deep_link app links) are opened.").toText();
                        }
                    }
                    android.content.Intent intent = new android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url));
                    intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                    try {
                        a11y.startActivity(intent);
                        return ActionOutcome.sent().toText();
                    } catch (Exception e) {
                        return ActionOutcome.notSent("no_handler", e.toString()).toText();
                    }
                }
                case "phone_notifications": {
                    SlashNotificationListenerService nls = SlashNotificationListenerService.instance;
                    if (nls == null) {
                        return ActionOutcome.notSent("notification_listener_disabled",
                                "Notification access is off. Enable it in Settings > Notifications > Device & app notifications.").toText();
                    }
                    return nls.listJson(optStr(args, "package_filter"),
                            clamp(args.optInt("limit", 30), 1, 100),
                            args.optBoolean("only_replyable", false)).toString();
                }
                case "phone_clipboard_get": {
                    android.content.ClipboardManager cm =
                            (android.content.ClipboardManager) a11y.getSystemService(android.content.Context.CLIPBOARD_SERVICE);
                    String text = "";
                    if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip() != null && cm.getPrimaryClip().getItemCount() > 0) {
                        CharSequence cs = cm.getPrimaryClip().getItemAt(0).coerceToText(a11y);
                        text = cs != null ? cs.toString() : "";
                    }
                    JSONObject v = new JSONObject();
                    v.put("text", text);
                    v.put("length", text.length());
                    return v.toString();
                }
                case "phone_clipboard_set": {
                    String text = optStr(args, "text");
                    if (text == null) text = "";
                    android.content.ClipboardManager cm =
                            (android.content.ClipboardManager) a11y.getSystemService(android.content.Context.CLIPBOARD_SERVICE);
                    if (cm == null) return ActionOutcome.notSent("no_handler", "Clipboard unavailable.").toText();
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("OpenSlash", args.optString("text", "")));
                    return ActionOutcome.sent().with("length", args.optString("text", "").length()).toText();
                }
                case "phone_share": {
                    String text = optStr(args, "text");
                    if (text == null || text.isEmpty()) {
                        return ActionOutcome.notSent(ActionOutcome.ERR_INVALID_ARGS, "phone_share needs text.").toText();
                    }
                    android.content.Intent intent = new android.content.Intent(android.content.Intent.ACTION_SEND);
                    intent.setType("text/plain");
                    intent.putExtra(android.content.Intent.EXTRA_TEXT, text);
                    String title = optStr(args, "title");
                    intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                    a11y.startActivity(android.content.Intent.createChooser(intent, title != null ? title : "Share"));
                    return ActionOutcome.sent().toText();
                }
                case "phone_dial": {
                    String number = optStr(args, "number");
                    if (number == null || number.isEmpty()) {
                        return ActionOutcome.notSent(ActionOutcome.ERR_INVALID_ARGS, "phone_dial needs a number.").toText();
                    }
                    // ACTION_DIAL: opens the dialer pre-filled; never auto-calls.
                    android.content.Intent intent = new android.content.Intent(android.content.Intent.ACTION_DIAL,
                            android.net.Uri.parse("tel:" + android.net.Uri.encode(number.trim())));
                    intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                    try {
                        a11y.startActivity(intent);
                        return ActionOutcome.sent().with("number", number.trim()).toText();
                    } catch (Exception e) {
                        return ActionOutcome.notSent("no_handler", e.toString()).toText();
                    }
                }
                case "phone_open_app_settings": {
                    String app = optStr(args, "app");
                    String pkg = optStr(args, "package");
                    if (pkg == null && app != null) {
                        try {
                            a11y.getPackageManager().getPackageInfo(app, 0);
                            pkg = app;
                        } catch (Exception ignored) {
                            for (String[] a : a11y.launchableApps()) {
                                if (a[0].equalsIgnoreCase(app) || a[1].equalsIgnoreCase(app)) { pkg = a[1]; break; }
                            }
                        }
                    }
                    android.content.Intent intent;
                    if (pkg != null) {
                        intent = new android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                android.net.Uri.parse("package:" + pkg));
                    } else {
                        intent = new android.content.Intent(android.provider.Settings.ACTION_SETTINGS);
                    }
                    intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                    try {
                        a11y.startActivity(intent);
                        return ActionOutcome.sent().toText();
                    } catch (Exception e) {
                        return ActionOutcome.notSent("no_handler", e.toString()).toText();
                    }
                }
                case "phone_reply_notification": {
                    SlashNotificationListenerService nls = SlashNotificationListenerService.instance;
                    if (nls == null) {
                        return ActionOutcome.notSent("notification_listener_disabled", "Notification access is off.").toText();
                    }
                    if (optStr(args, "caller_id") != null) nls.callerId = args.optString("caller_id");
                    return nls.reply(optStr(args, "reply_key"), optStr(args, "message"),
                            optStr(args, "operation_id"), args.optBoolean("allow_duplicate", false)).toString();
                }
                default:
                    return ActionOutcome.notSent("unknown_action", "Unknown phone tool: " + tool).toText();
            }
        } catch (Exception e) {
            return ActionOutcome.unknown(ActionOutcome.ERR_INTERNAL, "Bridge error: " + e).toText();
        }
    }

    // ── fast realtime web context (DuckDuckGo HTML → title/snippet/url) ────

    private static final java.util.Map<String, String[]> WEB_CACHE =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final long WEB_CACHE_TTL_MS = 5 * 60 * 1000L;

    private static String webContext(JSONObject args) {
        String query = args.optString("query", "").trim();
        if (query.isEmpty()) query = args.optString("q", "").trim();
        if (query.isEmpty()) return "{\"error\":\"phone_web_context needs query\"}";
        int limit = clamp(args.optInt("limit", 5), 1, 8);
        String cacheKey = query.toLowerCase(java.util.Locale.ROOT) + "|" + limit;
        String[] hit = WEB_CACHE.get(cacheKey);
        if (hit != null && System.currentTimeMillis() - Long.parseLong(hit[0]) < WEB_CACHE_TTL_MS) {
            return hit[1];
        }
        String error = null;
        org.json.JSONArray results = new org.json.JSONArray();
        String source = "duckduckgo-html";
        try {
            String enc = java.net.URLEncoder.encode(query, java.nio.charset.StandardCharsets.UTF_8);
            String html = fetchText("https://html.duckduckgo.com/html/?q=" + enc);
            results = parseDdg(html, limit, false);
            if (results.length() == 0) {
                source = "duckduckgo-lite";
                String lite = fetchText("https://lite.duckduckgo.com/lite/?q=" + enc);
                results = parseDdg(lite, limit, true);
            }
        } catch (Exception e) {
            error = e.toString();
        }
        JSONObject out = new JSONObject();
        try {
            out.put("query", query);
            out.put("fetched_at_ms", System.currentTimeMillis());
            out.put("source", source);
            out.put("count", results.length());
            out.put("results", results);
            if (error != null) out.put("error", error);
        } catch (Exception ignored) { }
        String text = out.toString();
        if (results.length() > 0) {
            WEB_CACHE.put(cacheKey, new String[]{String.valueOf(System.currentTimeMillis()), text});
        }
        return text;
    }

    private static String fetchText(String url) throws Exception {
        java.net.HttpURLConnection conn = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
        conn.setConnectTimeout(4000);
        conn.setReadTimeout(5000);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent",
                "Mozilla/5.0 (Linux; Android 16; V2509) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0 Mobile Safari/537.36");
        conn.setRequestProperty("Accept-Language", "en-IN,en;q=0.9");
        int code = conn.getResponseCode();
        java.io.InputStream in = code >= 200 && code < 400 ? conn.getInputStream() : conn.getErrorStream();
        if (in == null) throw new Exception("HTTP " + code + " for " + url);
        try (java.io.BufferedReader br = new java.io.BufferedReader(
                new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            char[] buf = new char[8192];
            int n;
            while ((n = br.read(buf)) > 0) {
                sb.append(buf, 0, n);
                if (sb.length() > 1_500_000) break;
            }
            return sb.toString();
        }
    }

    private static org.json.JSONArray parseDdg(String html, int limit, boolean lite) {
        org.json.JSONArray out = new org.json.JSONArray();
        String titlePat = lite
                ? "(?s)<a[^>]*class=['\"]result-link['\"][^>]*href=\"([^\"]+)\"[^>]*>(.*?)</a>"
                : "(?s)<a[^>]*class=\"result__a\"[^>]*href=\"([^\"]+)\"[^>]*>(.*?)</a>";
        String titlePat2 = lite
                ? "(?s)<a[^>]*href=\"([^\"]+)\"[^>]*class=['\"]result-link['\"][^>]*>(.*?)</a>"
                : "(?s)<a[^>]*href=\"([^\"]+)\"[^>]*class=\"result__a\"[^>]*>(.*?)</a>";
        String snipPat = lite
                ? "(?s)class=['\"]result-snippet['\"][^>]*>(.*?)</t[dh]>"
                : "(?s)class=\"result__snippet\"[^>]*>(.*?)</a>";
        java.util.List<String[]> found = new ArrayList<>();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(titlePat).matcher(html);
        while (m.find() && found.size() < limit * 2) found.add(new String[]{resolveDdgUrl(m.group(1)), cleanText(m.group(2))});
        if (found.isEmpty()) {
            m = java.util.regex.Pattern.compile(titlePat2).matcher(html);
            while (m.find() && found.size() < limit * 2) found.add(new String[]{resolveDdgUrl(m.group(1)), cleanText(m.group(2))});
        }
        java.util.List<String> snippets = new ArrayList<>();
        java.util.regex.Matcher sm = java.util.regex.Pattern.compile(snipPat).matcher(html);
        while (sm.find() && snippets.size() < limit * 2) snippets.add(cleanText(sm.group(1)));
        for (int i = 0; i < found.size() && out.length() < limit; i++) {
            String url = found.get(i)[0];
            String title = found.get(i)[1];
            if (url.isEmpty() || title.isEmpty()) continue;
            try {
                JSONObject r = new JSONObject();
                r.put("title", title);
                r.put("url", url);
                r.put("snippet", i < snippets.size() ? snippets.get(i) : "");
                out.put(r);
            } catch (Exception ignored) { }
        }
        return out;
    }

    private static String resolveDdgUrl(String href) {
        if (href == null) return "";
        String h = href.trim();
        int uddg = h.indexOf("uddg=");
        if (uddg >= 0) {
            String v = h.substring(uddg + 5);
            int amp = v.indexOf('&');
            if (amp >= 0) v = v.substring(0, amp);
            try {
                return java.net.URLDecoder.decode(v, java.nio.charset.StandardCharsets.UTF_8);
            } catch (Exception ignored) { return v; }
        }
        if (h.startsWith("//")) return "https:" + h;
        return h;
    }

    private static String cleanText(String html) {
        if (html == null) return "";
        String s = html.replaceAll("(?s)<[^>]+>", " ");
        s = s.replace("&amp;", "&").replace("&quot;", "\"").replace("&#x27;", "'")
                .replace("&#39;", "'").replace("&apos;", "'").replace("&lt;", "<")
                .replace("&gt;", ">").replace("&nbsp;", " ");
        s = s.replaceAll("&#?(\\w+);", " ");
        return s.replaceAll("\\s+", " ").trim();
    }

    private static String optStr(JSONObject o, String k) {
        if (!o.has(k) || o.isNull(k)) return null;
        String v = o.optString(k, "");
        return v.isEmpty() ? null : v;
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
