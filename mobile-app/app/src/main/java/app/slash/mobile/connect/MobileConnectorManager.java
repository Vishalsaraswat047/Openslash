package app.slash.mobile.connect;

import android.app.Activity;
import android.content.ComponentName;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.AlarmClock;
import android.provider.ContactsContract;
import android.provider.MediaStore;
import android.provider.Settings;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URLEncoder;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

import app.slash.mobile.BuildConfig;
import app.slash.mobile.automation.SlashPhoneBridge;

/**
 * Mobile Connect manager — Android-first connector execution.
 *
 * Four execution lanes, per connector (mirrors the backend mobile catalog):
 *   api          official actions via the server broker (same account
 *                as desktop; refresh tokens never leave the broker)
 *   intent       launch / deep-link / share intents
 *   accessibility phone_* automation fallback (consent + service required);
 *                REFUSED for restricted finance entries
 *   device       Android system intents (settings, dialer, sms, alarm…)
 *
 * The embedded catalog below is the offline fallback; with remoteMerge the
 * backend catalog (/api/connect/mobile/catalog, 300+ apps) is fetched and
 * merged by package name.
 */
public final class MobileConnectorManager {

    public static final class Entry {
        public final String appId;
        public final String name;
        public final String category;
        public final String packageName; // nullable
        public final String method;      // api | intent | device | restricted
        public final boolean restricted;

        Entry(String appId, String name, String category, String pkg, String method) {
            this.appId = appId;
            this.name = name;
            this.category = category;
            this.packageName = pkg;
            this.method = method;
            this.restricted = "restricted".equals(method);
        }
    }

    private static Entry e(String appId, String name, String category, String pkg, String method) {
        return new Entry(appId, name, category, pkg, method);
    }

    /** Embedded fallback catalog (Phase-1 API set + popular intent apps +
     * device utilities). The backend catalog is the full inventory. */
    public static final List<Entry> ENTRIES = new ArrayList<>();
    static {
        // Phase 1 — official API via broker (same connections as desktop)
        ENTRIES.add(e("gmail", "Gmail", "communication", "com.google.android.gmail", "api"));
        ENTRIES.add(e("google_calendar", "Google Calendar", "productivity", "com.google.android.calendar", "api"));
        ENTRIES.add(e("google_drive", "Google Drive", "file_storage", "com.google.android.apps.docs", "api"));
        ENTRIES.add(e("telegram", "Telegram", "communication", "org.telegram.messenger", "api"));
        ENTRIES.add(e("slack", "Slack", "communication", "com.slack", "api"));
        ENTRIES.add(e("github", "GitHub", "developer_tools", "com.github.android", "api"));
        ENTRIES.add(e("discord", "Discord", "communication", "com.discord", "api"));
        ENTRIES.add(e("notion", "Notion", "productivity", null, "api"));
        ENTRIES.add(e("microsoft_outlook", "Microsoft Outlook", "communication", "com.microsoft.office.outlook", "api"));
        ENTRIES.add(e("todoist", "Todoist", "productivity", "com.todoist", "api"));
        ENTRIES.add(e("airtable", "Airtable", "databases", null, "api"));
        ENTRIES.add(e("spotify", "Spotify", "music_entertainment", "com.spotify.music", "api"));
        // Intent-first apps
        ENTRIES.add(e("whatsapp", "WhatsApp", "communication", "com.whatsapp", "intent"));
        ENTRIES.add(e("whatsapp_business", "WhatsApp Business", "communication", "com.whatsapp.w4b", "intent"));
        ENTRIES.add(e("instagram", "Instagram", "social_media", "com.instagram.android", "intent"));
        ENTRIES.add(e("messenger", "Messenger", "communication", "com.facebook.orca", "intent"));
        ENTRIES.add(e("youtube", "YouTube", "social_media", "com.google.android.youtube", "intent"));
        ENTRIES.add(e("chrome", "Google Chrome", "browsers", "com.android.chrome", "intent"));
        ENTRIES.add(e("google_maps", "Google Maps", "travel", "com.google.android.apps.maps", "intent"));
        ENTRIES.add(e("netflix", "Netflix", "music_entertainment", "com.netflix.mediaclient", "intent"));
        ENTRIES.add(e("amazon", "Amazon", "shopping", "com.amazon.mshop.android.shopping", "intent"));
        ENTRIES.add(e("flipkart", "Flipkart", "shopping", "com.flipkart.android", "intent"));
        ENTRIES.add(e("swiggy", "Swiggy", "shopping", "in.swiggy.android", "intent"));
        ENTRIES.add(e("zomato", "Zomato", "shopping", "com.application.zomato", "intent"));
        ENTRIES.add(e("uber", "Uber", "travel", "com.ubercab", "intent"));
        ENTRIES.add(e("chatgpt", "ChatGPT", "ai", "com.openai.chatgpt", "intent"));
        ENTRIES.add(e("claude", "Claude", "ai", "com.anthropic.claude", "intent"));
        ENTRIES.add(e("dropbox", "Dropbox", "file_storage", "com.dropbox.android", "intent"));
        ENTRIES.add(e("trello", "Trello", "productivity", "com.trello", "intent"));
        // Finance — restricted (official API + approval only)
        ENTRIES.add(e("gpay", "Google Pay", "finance", "com.google.android.apps.nbu.paisa.user", "restricted"));
        ENTRIES.add(e("phonepe", "PhonePe", "finance", "com.phonepe.app", "restricted"));
        ENTRIES.add(e("paytm", "Paytm", "finance", "net.one97.paytm", "restricted"));
        ENTRIES.add(e("paypal", "PayPal", "finance", "com.paypal.android.p2pmobile", "restricted"));
        ENTRIES.add(e("binance", "Binance", "finance", "com.binance.dev", "restricted"));
        // Device utilities
        ENTRIES.add(e("settings", "Android Settings", "device_utilities", "com.android.settings", "device"));
        ENTRIES.add(e("contacts", "Contacts", "device_utilities", "com.google.android.contacts", "device"));
        ENTRIES.add(e("dialer", "Phone Dialer", "device_utilities", "com.google.android.dialer", "device"));
        ENTRIES.add(e("sms", "SMS", "device_utilities", "com.google.android.apps.messaging", "device"));
        ENTRIES.add(e("clock", "Clock", "device_utilities", "com.google.android.deskclock", "device"));
        ENTRIES.add(e("calculator", "Calculator", "device_utilities", "com.google.android.calculator", "device"));
        ENTRIES.add(e("files", "Files", "device_utilities", "com.google.android.documentsui", "device"));
        ENTRIES.add(e("photos", "Photos", "device_utilities", "com.google.android.apps.photos", "device"));
    }

    private static final class ApiProvider {
        final String base;
        final String auth; // bearer | bot | botpath
        final Map<String, String[]> actions = new HashMap<>(); // id -> [method, path]
        final Map<String, String> headers = new HashMap<>();

        ApiProvider(String base, String auth) {
            this.base = base;
            this.auth = auth;
        }

        ApiProvider act(String id, String method, String path) {
            actions.put(id, new String[]{method, path});
            return this;
        }
    }

    private static final Map<String, ApiProvider> API_PROVIDERS = new HashMap<>();
    static {
        API_PROVIDERS.put("gmail", new ApiProvider("https://gmail.googleapis.com/gmail/v1", "bearer")
                .act("list_messages", "GET", "/users/me/messages")
                .act("get_message", "GET", "/users/me/messages/{id}")
                .act("send_message", "POST", "/users/me/messages/send")
                .act("create_draft", "POST", "/users/me/messages/drafts")
                .act("trash_message", "POST", "/users/me/messages/{id}/trash"));
        API_PROVIDERS.put("google_drive", new ApiProvider("https://www.googleapis.com/drive/v3", "bearer")
                .act("list_files", "GET", "/files")
                .act("get_file", "GET", "/files/{fileId}")
                .act("create_folder", "POST", "/files"));
        API_PROVIDERS.put("google_calendar", new ApiProvider("https://www.googleapis.com/calendar/v3", "bearer")
                .act("list_events", "GET", "/calendars/primary/events")
                .act("create_event", "POST", "/calendars/primary/events")
                .act("delete_event", "DELETE", "/calendars/primary/events/{eventId}"));
        API_PROVIDERS.put("slack", new ApiProvider("https://slack.com/api", "bearer")
                .act("list_channels", "GET", "/conversations.list")
                .act("post_message", "POST", "/chat.postMessage")
                .act("list_history", "GET", "/conversations.history")
                .act("list_users", "GET", "/users.list"));
        API_PROVIDERS.put("github", new ApiProvider("https://api.github.com", "bearer")
                .act("get_current_user", "GET", "/user")
                .act("list_repos", "GET", "/user/repos")
                .act("list_issues", "GET", "/repos/{owner}/{repo}/issues")
                .act("create_issue", "POST", "/repos/{owner}/{repo}/issues"));
        API_PROVIDERS.put("telegram", new ApiProvider("https://api.telegram.org/bot{token}", "botpath")
                .act("get_me", "GET", "/getMe")
                .act("send_message", "POST", "/sendMessage")
                .act("get_updates", "GET", "/getUpdates"));
        ApiProvider notion = new ApiProvider("https://api.notion.com/v1", "bearer");
        notion.headers.put("Notion-Version", "2022-06-28");
        notion.act("search", "POST", "/search").act("get_page", "GET", "/pages/{page_id}").act("list_users", "GET", "/users");
        API_PROVIDERS.put("notion", notion);
        API_PROVIDERS.put("discord", new ApiProvider("https://discord.com/api/v10", "bot")
                .act("list_guilds", "GET", "/users/@me/guilds")
                .act("list_channels", "GET", "/guilds/{guild.id}/channels")
                .act("send_message", "POST", "/channels/{channel.id}/messages"));
        API_PROVIDERS.put("microsoft_graph", new ApiProvider("https://graph.microsoft.com/v1.0", "bearer")
                .act("get_me", "GET", "/me")
                .act("list_messages", "GET", "/me/messages")
                .act("send_mail", "POST", "/me/sendMail"));
        API_PROVIDERS.put("microsoft_outlook", API_PROVIDERS.get("microsoft_graph"));
        API_PROVIDERS.put("spotify", new ApiProvider("https://api.spotify.com/v1", "bearer")
                .act("get_me", "GET", "/me")
                .act("search", "GET", "/search")
                .act("play", "PUT", "/me/player/play")
                .act("pause", "PUT", "/me/player/pause"));
        API_PROVIDERS.put("todoist", new ApiProvider("https://api.todoist.com/rest/v2", "bearer")
                .act("list_tasks", "GET", "/tasks")
                .act("create_task", "POST", "/tasks"));
        API_PROVIDERS.put("airtable", new ApiProvider("https://api.airtable.com/v0", "bearer")
                .act("list_records", "GET", "/{baseId}/{tableId}")
                .act("create_record", "POST", "/{baseId}/{tableId}"));
    }

    private final Activity activity;
    private final SupabaseSession session;

    public MobileConnectorManager(Activity activity, SupabaseSession session) {
        this.activity = activity;
        this.session = session;
    }

    private Context ctx() {
        return activity.getApplicationContext();
    }

    public boolean isInstalled(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        try {
            ctx().getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    private Entry findEntry(JSONObject req) {
        String appId = req.optString("appId", req.optString("app_id", ""));
        String pkg = req.optString("packageName", req.optString("package_name", ""));
        for (Entry en : ENTRIES) {
            if (!appId.isEmpty() && en.appId.equals(appId)) return en;
            if (!pkg.isEmpty() && pkg.equals(en.packageName)) return en;
        }
        return null;
    }

    private JSONObject entryJson(Entry en, boolean installed) {
        JSONObject o = new JSONObject();
        try {
            o.put("appId", en.appId);
            o.put("name", en.name);
            o.put("category", en.category);
            o.put("packageName", en.packageName == null ? JSONObject.NULL : en.packageName);
            o.put("method", en.method);
            o.put("restricted", en.restricted);
            o.put("installed", installed);
            o.put("platform", "android");
            if (installed && en.packageName != null) {
                String icon = appIconDataUrl(en.packageName);
                if (!icon.isEmpty()) o.put("icon", icon);
            }
        } catch (Exception ignored) { }
        return o;
    }

    /** Real launcher icon as a small data URL (Connect rows show app logos). */
    private String appIconDataUrl(String pkg) {
        try {
            android.graphics.drawable.Drawable d = ctx().getPackageManager().getApplicationIcon(pkg);
            int size = 96;
            android.graphics.Bitmap bmp = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888);
            android.graphics.Canvas canvas = new android.graphics.Canvas(bmp);
            d.setBounds(0, 0, size, size);
            d.draw(canvas);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, bos);
            byte[] bytes = bos.toByteArray();
            if (bytes.length > 60000) return "";
            return "data:image/png;base64," + android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP);
        } catch (Exception ignored) {
            return "";
        }
    }

    /** Provider lane fields from the merged catalog: chosen provider, per-lane
     *  tool counts and the provider-native ids used to connect/execute. */
    private void copyProviderFields(JSONObject re, JSONObject out) {
        try {
            String chosen = re.optString("chosenProvider", "");
            if (!chosen.isEmpty() && !"null".equals(chosen)) out.put("provider", chosen);
            JSONObject byProvider = re.optJSONObject("toolsByProvider");
            if (byProvider != null) out.put("toolsByProvider", byProvider);
            JSONObject refs = re.optJSONObject("providerRefs");
            if (refs != null) out.put("providerRefs", refs);
            String iconUrl = re.optString("iconUrl", "");
            if (!iconUrl.isEmpty() && !"null".equals(iconUrl) && !out.has("icon")) out.put("icon", iconUrl);
        } catch (Exception ignored) { }
    }

    /** Installed-aware catalog for the JS bundle (optionally merged with
     * the backend's full mobile catalog by package name). */
    public JSONObject catalogJson(boolean remoteMerge) {
        Map<String, JSONObject> byPkg = new HashMap<>();
        JSONArray arr = new JSONArray();
        for (Entry en : ENTRIES) {
            boolean installed = en.packageName != null && isInstalled(en.packageName);
            JSONObject o = entryJson(en, installed);
            arr.put(o);
            if (en.packageName != null) byPkg.put(en.packageName, o);
        }
        if (remoteMerge) {
            boolean merged = false;
            try {
                JSONObject remote = fetchJson(BuildConfig.BACKEND_URL.replaceAll("/+$", "") + "/api/connect/mobile/catalog", null, "GET");
                JSONArray remoteEntries = remote.optJSONArray("entries");
                if (remoteEntries != null) {
                    Map<String, JSONObject> byId = new HashMap<>();
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject o = arr.optJSONObject(i);
                        if (o != null) byId.put(o.optString("appId", ""), o);
                    }
                    for (int i = 0; i < remoteEntries.length(); i++) {
                        JSONObject re = remoteEntries.optJSONObject(i);
                        if (re == null) continue;
                        String appId = re.optString("app_id", "");
                        String pkg = re.optString("package_name", "");
                        // Android optString renders JSON null as the literal "null".
                        if ("null".equals(pkg)) pkg = "";
                        JSONObject exec = re.optJSONObject("execution");
                        String method = exec != null ? exec.optString("primary", "intent") : "intent";
                        JSONArray acts = re.optJSONArray("actions");
                        JSONObject local = appId.isEmpty() ? null : byId.get(appId);
                        if (local == null && !pkg.isEmpty()) local = byPkg.get(pkg);
                        if (local != null) {
                            local.put("method", method);
                            local.put("backendStatus", re.optString("status", ""));
                            if (acts != null) local.put("actions", acts);
                            JSONArray prov = re.optJSONArray("providers");
                            if (prov != null) local.put("providers", prov);
                            if (re.has("toolCount")) local.put("toolCount", re.optInt("toolCount", 0));
                            copyProviderFields(re, local);
                        } else {
                            boolean installed = !pkg.isEmpty() && isInstalled(pkg);
                            JSONObject o = new JSONObject()
                                    .put("appId", appId)
                                    .put("name", re.optString("name", ""))
                                    .put("category", re.optString("category", ""))
                                    .put("packageName", pkg.isEmpty() ? JSONObject.NULL : pkg)
                                    .put("method", method)
                                    .put("restricted", exec != null && exec.optBoolean("restricted", false))
                                    .put("backendStatus", re.optString("status", ""))
                                    .put("installed", installed)
                                    .put("platform", "android");
                            if (acts != null) o.put("actions", acts);
                            JSONArray prov2 = re.optJSONArray("providers");
                            if (prov2 != null) o.put("providers", prov2);
                            if (re.has("toolCount")) o.put("toolCount", re.optInt("toolCount", 0));
                            copyProviderFields(re, o);
                            if (installed) {
                                String icon = appIconDataUrl(pkg);
                                if (!icon.isEmpty()) o.put("icon", icon);
                            } else {
                                String iconUrl = re.optString("iconUrl", "");
                                if (!iconUrl.isEmpty() && !"null".equals(iconUrl)) o.put("icon", iconUrl);
                            }
                            arr.put(o);
                            if (!appId.isEmpty()) byId.put(appId, o);
                            if (!pkg.isEmpty()) byPkg.put(pkg, o);
                        }
                    }
                    merged = true;
                    android.util.Log.i("SlashConnect", "catalog remote merge ok entries=" + arr.length() + " remote=" + remoteEntries.length());
                    try {
                        java.io.File cache = new java.io.File(ctx().getFilesDir(), "connect-catalog-cache.json");
                        try (java.io.FileOutputStream fos = new java.io.FileOutputStream(cache)) {
                            fos.write(arr.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                        }
                    } catch (Exception ignored) { }
                }
            } catch (Exception ignored) {
                android.util.Log.i("SlashConnect", "catalog remote merge failed: " + ignored + " merged=" + merged + " arr=" + arr.length());
                // Embedded catalog remains available offline; fall back to
                // the last successful merged catalog cache when present.
                try {
                    java.io.File cache = new java.io.File(ctx().getFilesDir(), "connect-catalog-cache.json");
                    if (cache.isFile() && cache.length() > 2) {
                        String text = new String(java.nio.file.Files.readAllBytes(cache.toPath()), java.nio.charset.StandardCharsets.UTF_8);
                        JSONArray cached = new JSONArray(text);
                        if (cached.length() > arr.length()) arr = cached;
                    }
                } catch (Exception ignored2) { }
            }
            if (merged) {
                // fall through with merged arr
            }
        }
        int installedCount = 0;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null && o.optBoolean("installed", false)) installedCount++;
        }
        JSONObject out = new JSONObject();
        try {
            out.put("entries", arr);
            out.put("total", arr.length());
            out.put("installedCount", installedCount);
            out.put("signedIn", session.isSignedIn());
            out.put("userId", session.userId());
            out.put("email", session.email());
            out.put("backendUrl", BuildConfig.BACKEND_URL);
            out.put("supabaseUrl", BuildConfig.SUPABASE_URL);
        } catch (Exception ignored) { }
        return out;
    }

    public JSONObject statusJson() {
        JSONObject out = new JSONObject();
        try {
            out.put("signedIn", session.isSignedIn());
            out.put("userId", session.userId());
            out.put("email", session.email());
            out.put("backendUrl", BuildConfig.BACKEND_URL);
            out.put("supabaseUrl", BuildConfig.SUPABASE_URL);
            out.put("entries", ENTRIES.size());
        } catch (Exception ignored) { }
        try {
            String phoneStatus = SlashPhoneBridge.call("phone_status", "{}");
            String first = phoneStatus.split("\n", 2)[0];
            out.put("phone", new JSONObject(first));
        } catch (Exception ignored) { }
        return out;
    }

    private JSONObject err(String kind, String message) {
        JSONObject o = new JSONObject();
        try {
            o.put("ok", false);
            o.put("errorKind", kind);
            o.put("error", message);
        } catch (Exception ignored) { }
        return o;
    }

    private static JSONObject obj(String k, Object v) {
        try {
            return new JSONObject().put(k, v);
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    private JSONObject ok(JSONObject extra) {
        JSONObject o = new JSONObject();
        try {
            o.put("ok", true);
            if (extra != null) {
                Iterator<String> keys = extra.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    o.put(k, extra.get(k));
                }
            }
        } catch (Exception ignored) { }
        return o;
    }

    /** Main entry: {appId|packageName, action, arguments{...}} */
    public JSONObject execute(JSONObject req) {
        try {
            if (req == null) req = new JSONObject();
            String action = req.optString("action", "");
            JSONObject args = req.optJSONObject("arguments");
            if (args == null) args = new JSONObject();
            Entry entry = findEntry(req);

            boolean accessibilityAction = action.startsWith("tap_") || action.startsWith("type_")
                    || action.equals("wait_text") || action.equals("get_screen") || action.equals("scroll")
                    || action.equals("global_action") || action.equals("notifications");
            if (accessibilityAction && entry != null && entry.restricted) {
                return err("restricted", entry.name + " is a restricted finance app: accessibility automation is refused. Use its official API with explicit approval.");
            }

            switch (action) {
                case "status": {
                    JSONObject o = new JSONObject();
                    o.put("installed", entry != null && entry.packageName != null && isInstalled(entry.packageName));
                    if (entry != null) {
                        o.put("appId", entry.appId);
                        o.put("method", entry.method);
                        o.put("packageName", entry.packageName == null ? JSONObject.NULL : entry.packageName);
                    }
                    return ok(o);
                }
                case "open_app": {
                    if (entry == null || entry.packageName == null) return err("validation", "open_app needs a known appId/packageName");
                    return openApp(entry);
                }
                case "open_deep_link": {
                    String url = args.optString("url", "");
                    if (url.isEmpty()) return err("validation", "open_deep_link needs arguments.url");
                    return openUrl(url);
                }
                case "share_text": {
                    String text = args.optString("text", "");
                    String pkg = args.optString("packageName", entry != null && entry.packageName != null ? entry.packageName : "");
                    if (text.isEmpty()) return err("validation", "share_text needs arguments.text");
                    return shareText(text, pkg);
                }
                case "share_file": {
                    String path = args.optString("path", "");
                    String mime = args.optString("mime", "application/octet-stream");
                    String pkg = args.optString("packageName", "");
                    return shareFile(path, mime, pkg);
                }
                case "device_action":
                    return deviceAction(args);
                case "execute_api": {
                    String provider = args.optString("provider", entry != null ? entry.appId : "");
                    String apiAction = args.optString("apiAction", args.optString("api_action", ""));
                    JSONObject params = args.optJSONObject("params");
                    if (params == null) params = new JSONObject();
                    return serverExecute(provider, apiAction, params, args);
                }
                case "tap_text": {
                    JSONObject a = new JSONObject().put("text", args.optString("text", ""));
                    if (args.has("node_id")) a.put("node_id", args.optInt("node_id"));
                    return a11y("phone_click", a);
                }
                case "type_text": {
                    JSONObject a = new JSONObject()
                            .put("text", args.optString("text", ""))
                            .put("submit", args.optBoolean("submit", false));
                    return a11y("phone_type", a);
                }
                case "wait_text": {
                    JSONObject a = new JSONObject()
                            .put("text", args.optString("text", ""))
                            .put("timeout_ms", args.optInt("timeout_ms", 5000));
                    return a11y("phone_wait", a);
                }
                case "get_screen":
                    return a11y("phone_get_tree", new JSONObject().put("max_nodes", args.optInt("max_nodes", 120)));
                case "notifications":
                    return a11y("phone_notifications", new JSONObject());
                case "scroll": {
                    JSONObject a = new JSONObject()
                            .put("direction", args.optString("direction", "down"))
                            .put("until_text", args.optString("until_text", ""));
                    return a11y("phone_scroll", a);
                }
                case "global_action":
                    return a11y("phone_global_action", new JSONObject().put("action", args.optString("action", "back")));
                case "execute_server": {
                    // Same universal server executor as desktop/Brain:
                    // POST /api/connectors/execute with the shared account.
                    String provider = args.optString("provider", entry != null ? entry.appId : "");
                    String actionId = args.optString("actionId", args.optString("action_id", args.optString("apiAction", "")));
                    JSONObject input = args.optJSONObject("input");
                    if (input == null) input = args.optJSONObject("params");
                    if (input == null) input = new JSONObject();
                    return serverExecute(provider, actionId, input, args);
                }
                default:
                    return err("unknown_action", "unknown mobile connect action: " + action);
            }
        } catch (Exception e) {
            return err("error", String.valueOf(e.getMessage()));
        }
    }

    private JSONObject a11y(String tool, JSONObject args) {
        String text = SlashPhoneBridge.call(tool, args.toString());
        JSONObject o = new JSONObject();
        try {
            o.put("tool", tool);
            o.put("output", text.length() > 4000 ? text.substring(0, 4000) : text);
            String first = text.split("\n", 2)[0];
            try {
                JSONObject parsed = new JSONObject(first);
                if (parsed.has("outcome")) o.put("outcome", parsed.optString("outcome"));
            } catch (Exception ignored) { }
        } catch (Exception ignored) { }
        return ok(o);
    }

    private JSONObject openApp(Entry entry) {
        if (!isInstalled(entry.packageName)) {
            if ("device".equals(entry.method) || "intent".equals(entry.method)) {
                // Fall through to accessibility open-by-name when available.
                JSONObject a = obj("app", entry.packageName);
                JSONObject res = a11y("phone_open_app", a);
                if (res.optBoolean("ok", false)) return res;
            }
            return err("not_installed", entry.name + " (" + entry.packageName + ") is not installed");
        }
        Intent launch = ctx().getPackageManager().getLaunchIntentForPackage(entry.packageName);
        if (launch == null) return err("no_launch_intent", entry.name + " has no launchable activity");
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        activity.runOnUiThread(() -> activity.startActivity(launch));
        return ok(obj("launched", entry.packageName));
    }

    private JSONObject openUrl(String url) {
        Intent view = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
        view.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
        final boolean[] started = {false};
        activity.runOnUiThread(() -> {
            try {
                activity.startActivity(view);
                started[0] = true;
            } catch (Exception ignored) { }
        });
        if (started[0]) return ok(obj("launched", url));
        return a11y("phone_open_url", obj("url", url));
    }

    private JSONObject shareText(String text, String pkg) {
        Intent intent = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text);
        if (pkg != null && !pkg.isEmpty()) intent.setPackage(pkg);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        final Intent chooser = pkg == null || pkg.isEmpty() ? Intent.createChooser(intent, "Share") : intent;
        chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        activity.runOnUiThread(() -> activity.startActivity(chooser));
        return ok(obj("shared", pkg == null ? "" : pkg));
    }

    private JSONObject shareFile(String path, String mime, String pkg) {
        try {
            if (Build.VERSION.SDK_INT < 29) return err("unsupported", "share_file needs Android 10+ (MediaStore staging)");
            File src = new File(path);
            if (!src.isFile()) return err("not_found", "share_file path does not exist: " + path);
            ContentValues values = new ContentValues();
            values.put(MediaStore.Downloads.DISPLAY_NAME, src.getName());
            values.put(MediaStore.Downloads.MIME_TYPE, mime);
            values.put(MediaStore.Downloads.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS + "/OpenSlash");
            Uri uri = ctx().getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri == null) return err("storage_error", "could not stage file in MediaStore");
            try (InputStream in = new FileInputStream(src);
                 OutputStream out = ctx().getContentResolver().openOutputStream(uri)) {
                if (out == null) return err("storage_error", "could not open MediaStore output");
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
            Intent intent = new Intent(Intent.ACTION_SEND)
                    .setType(mime)
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            if (pkg != null && !pkg.isEmpty()) intent.setPackage(pkg);
            final Intent chooser = pkg == null || pkg.isEmpty() ? Intent.createChooser(intent, "Share") : intent;
            chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            activity.runOnUiThread(() -> activity.startActivity(chooser));
            return ok(new JSONObject().put("sharedUri", uri.toString()));
        } catch (Exception e) {
            return err("error", String.valueOf(e.getMessage()));
        }
    }

    private JSONObject deviceAction(JSONObject args) {
        String what = args.optString("deviceAction", args.optString("device_action", ""));
        Intent intent = null;
        switch (what) {
            case "open_settings": intent = new Intent(Settings.ACTION_SETTINGS); break;
            case "open_wifi_settings": intent = new Intent(Settings.ACTION_WIFI_SETTINGS); break;
            case "open_bluetooth_settings": intent = new Intent(Settings.ACTION_BLUETOOTH_SETTINGS); break;
            case "open_location_settings": intent = new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS); break;
            case "open_accessibility_settings": intent = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS); break;
            case "open_battery_settings": intent = new Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS); break;
            case "open_notification_settings":
                intent = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, ctx().getPackageName());
                break;
            case "dial": {
                String number = args.optString("number", "");
                if (number.isEmpty()) return err("validation", "dial needs arguments.number");
                intent = new Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + number));
                break;
            }
            case "sms": {
                String number = args.optString("number", "");
                intent = new Intent(Intent.ACTION_VIEW, Uri.parse("smsto:" + number))
                        .putExtra("sms_body", args.optString("body", ""));
                break;
            }
            case "alarm": {
                intent = new Intent(AlarmClock.ACTION_SET_ALARM)
                        .putExtra(AlarmClock.EXTRA_HOUR, args.optInt("hour", 7))
                        .putExtra(AlarmClock.EXTRA_MINUTES, args.optInt("minute", 0))
                        .putExtra(AlarmClock.EXTRA_MESSAGE, args.optString("label", "OpenSlash alarm"))
                        .putExtra(AlarmClock.EXTRA_SKIP_UI, false);
                break;
            }
            case "show_alarms": intent = new Intent(AlarmClock.ACTION_SHOW_ALARMS); break;
            case "open_contacts": intent = new Intent(Intent.ACTION_VIEW, ContactsContract.Contacts.CONTENT_URI); break;
            case "open_camera": intent = new Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE); break;
            case "open_calculator": intent = launchFor("com.google.android.calculator", "com.android.calculator2"); break;
            case "open_clock": intent = launchFor("com.google.android.deskclock", null); break;
            case "open_photos": intent = launchFor("com.google.android.apps.photos", "com.android.gallery3d"); break;
            case "open_files": {
                intent = launchFor("com.google.android.documentsui", null);
                if (intent == null) intent = new Intent(Intent.ACTION_GET_CONTENT).setType("*/*");
                break;
            }
            case "open_app_settings": {
                String pkg = args.optString("packageName", "");
                if (pkg.isEmpty()) return err("validation", "open_app_settings needs arguments.packageName");
                intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + pkg));
                break;
            }
            default:
                return err("unknown_action", "unknown device action: " + what);
        }
        if (intent == null) return err("unsupported", "no activity handles device action: " + what);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        final Intent launch = intent;
        activity.runOnUiThread(() -> activity.startActivity(launch));
        return ok(obj("launched", what));
    }

    private Intent launchFor(String primary, String fallback) {
        Intent i = ctx().getPackageManager().getLaunchIntentForPackage(primary);
        if (i == null && fallback != null) i = ctx().getPackageManager().getLaunchIntentForPackage(fallback);
        return i;
    }

    // ── Authenticated cloud execution ──────────────────────────────────────────

    private JSONObject serverExecute(String provider, String actionId, JSONObject input, JSONObject args) {
        try {
            String jwt = session.accessToken();
            if (jwt == null || jwt.isEmpty()) {
                return err("needs_sign_in", "Sign in to your OpenSlash account on mobile first (same Supabase account as desktop), then retry.");
            }
            if (provider.isEmpty() || actionId.isEmpty()) {
                return err("validation", "execute_server needs provider and actionId");
            }
            JSONObject body = new JSONObject()
                    .put("app_id", provider)
                    .put("action_id", actionId)
                    .put("input", input)
                    .put("approved", false); // Consequential operations require a scoped task approval.
            if (args.has("connectionId")) body.put("connection_id", args.optString("connectionId", ""));
            if (args.has("idempotencyKey")) body.put("idempotency_key", args.optString("idempotencyKey", ""));
            JSONObject resp = postJson(BuildConfig.BACKEND_URL.replaceAll("/+$", "") + "/api/connectors/execute", body, jwt);
            return resp;
        } catch (IllegalStateException e) {
            return err("needs_sign_in", "Sign in to your OpenSlash account on mobile first (same Supabase account as desktop), then retry.");
        } catch (Exception e) {
            return err("network", String.valueOf(e.getMessage()));
        }
    }

    private JSONObject postJson(String url, JSONObject body, String bearer) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setInstanceFollowRedirects(false);
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setConnectTimeout(10_000);
        conn.setReadTimeout(20_000);
        conn.setRequestProperty("Content-Type", "application/json");
        conn.setRequestProperty("Accept", "application/json");
        if (bearer != null && !bearer.isEmpty()) conn.setRequestProperty("Authorization", "Bearer " + bearer);
        try (OutputStream out = conn.getOutputStream()) {
            out.write(body.toString().getBytes(StandardCharsets.UTF_8));
        }
        String text = readAll(conn);
        int code = conn.getResponseCode();
        if (code < 200 || code >= 300) throw new Exception("HTTP " + code + ": " + text);
        return new JSONObject(text);
    }

    private JSONObject fetchJson(String url, String bearer, String method) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod(method == null ? "GET" : method);
        // Render free instances cold-start slowly — catalog fetch needs headroom.
        conn.setConnectTimeout(30_000);
        conn.setReadTimeout(120_000);
        conn.setRequestProperty("Accept", "application/json");
        if (bearer != null && !bearer.isEmpty()) conn.setRequestProperty("Authorization", "Bearer " + bearer);
        String text = readAll(conn);
        int code = conn.getResponseCode();
        if (code < 200 || code >= 300) throw new Exception("HTTP " + code);
        return new JSONObject(text);
    }

    private static String readAll(HttpURLConnection conn) throws Exception {
        InputStream in = conn.getResponseCode() >= 400 ? conn.getErrorStream() : conn.getInputStream();
        if (in == null) return "";
        StringBuilder sb = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            int n = 0;
            while ((line = r.readLine()) != null && n < 1024 * 1024) {
                sb.append(line);
                n += line.length();
            }
        }
        return sb.toString();
    }
}
