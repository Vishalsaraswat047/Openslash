package app.slash.mobile.connect;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

import app.slash.mobile.BuildConfig;

/**
 * Native Supabase session for OpenSlash Mobile.
 *
 * The WebView bundle owns the interactive Google sign-in (deep link flow in
 * MainActivity); this class gives the native connector layer the SAME
 * account: password-grant sign-in via the Auth REST API, refresh-token
 * rotation, and import of a WebView-obtained session (mobileSetSession).
 * The trusted local UI can request the current access token. Only native
 * code rotates the refresh token, shared by the activity and background jobs.
 */
public final class SupabaseSession {
    private static final String PREFS = "slash_supabase_session";
    private static final Object REFRESH = new Object();

    private final Context ctx;

    public SupabaseSession(Context ctx) {
        this.ctx = ctx.getApplicationContext();
    }

    private SharedPreferences prefs() {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public synchronized boolean signInWithPassword(String email, String password) throws Exception {
        JSONObject body = new JSONObject()
                .put("email", email == null ? "" : email.trim().toLowerCase())
                .put("password", password == null ? "" : password);
        JSONObject resp = postToken("grant_type=password", body);
        synchronized (SupabaseSession.class) { store(resp); }
        return isSignedIn();
    }

    /** Import a session obtained by the WebView Google flow. */
    public synchronized boolean importFromJson(JSONObject session) throws Exception {
        JSONObject user = session.optJSONObject("user");
        JSONObject normalized = new JSONObject()
                .put("access_token", session.optString("access_token", session.optString("accessToken", "")))
                .put("refresh_token", session.optString("refresh_token", session.optString("refreshToken", "")))
                .put("expires_at", session.optLong("expires_at", 0))
                .put("expires_in", session.optLong("expires_in", session.optLong("expiresIn", 3600)));
        if (user != null) normalized.put("user", user);
        else {
            JSONObject u = new JSONObject();
            u.put("id", session.optString("userId", session.optString("user_id", "")));
            if (session.has("email")) u.put("email", session.optString("email", ""));
            normalized.put("user", u);
        }
        synchronized (SupabaseSession.class) { store(normalized); }
        return isSignedIn();
    }

    private void store(JSONObject resp) throws Exception {
        JSONObject user = resp.optJSONObject("user");
        String access = resp.optString("access_token", "");
        String refresh = resp.optString("refresh_token", "");
        long expiresIn = resp.optLong("expires_in", 3600);
        if (access.isEmpty()) throw new Exception("sign-in response carried no access token");
        long expiry = resp.optLong("expires_at", 0);
        prefs().edit()
                .putString("access_token", access)
                .putString("refresh_token", refresh)
                .putLong("expires_at", expiry > 0 ? expiry * 1000L : System.currentTimeMillis() + expiresIn * 1000L)
                .putString("user_id", user != null ? user.optString("id", "") : "")
                .putString("email", user != null ? user.optString("email", "") : "")
                .apply();
    }

    public boolean isSignedIn() {
        return !prefs().getString("access_token", "").isEmpty();
    }

    public String userId() {
        return prefs().getString("user_id", "");
    }

    public String email() {
        return prefs().getString("email", "");
    }

    /** Current access token, refreshing first when it is stale. */
    public long expiresAt() { return prefs().getLong("expires_at", 0) / 1000; }

    public String accessToken() throws Exception {
        synchronized (REFRESH) { return refreshIfNeeded(); }
    }

    private String refreshIfNeeded() throws Exception {
        String access = prefs().getString("access_token", "");
        long expiresAt = prefs().getLong("expires_at", 0);
        if (!access.isEmpty() && expiresAt > System.currentTimeMillis() + 60_000L) return access;
        String refresh = prefs().getString("refresh_token", "");
        if (refresh.isEmpty()) return access.isEmpty() || expiresAt <= System.currentTimeMillis() ? null : access;
        JSONObject body = new JSONObject().put("refresh_token", refresh);
        JSONObject resp = postToken("grant_type=refresh_token", body);
        synchronized (SupabaseSession.class) {
            // A sign-out/account switch while the network call was running must win.
            if (!refresh.equals(prefs().getString("refresh_token", ""))) return null;
            store(resp);
        }
        return prefs().getString("access_token", null);
    }

    public String clearLocal() {
        synchronized (SupabaseSession.class) {
            String access = prefs().getString("access_token", "");
            prefs().edit().clear().apply();
            return access;
        }
    }

    public void revoke(String access) {
        try {
            if (!access.isEmpty()) {
                HttpURLConnection conn = open("/auth/v1/logout?scope=local", "POST");
                conn.setRequestProperty("Authorization", "Bearer " + access);
                conn.getResponseCode();
                conn.disconnect();
            }
        } catch (Exception ignored) { }
    }

    private JSONObject postToken(String grantQuery, JSONObject body) throws Exception {
        HttpURLConnection conn = open("/auth/v1/token?" + grantQuery, "POST");
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json");
        try (OutputStream out = conn.getOutputStream()) {
            out.write(body.toString().getBytes(StandardCharsets.UTF_8));
        }
        String text = readBody(conn);
        int code = conn.getResponseCode();
        if (code < 200 || code >= 300) {
            String msg = "Supabase sign-in failed (HTTP " + code + ")";
            try {
                msg += ": " + new JSONObject(text).optString("error_description", new JSONObject(text).optString("msg", text));
            } catch (Exception ignored) { }
            throw new Exception(msg);
        }
        return new JSONObject(text);
    }

    private HttpURLConnection open(String path, String method) throws Exception {
        String base = BuildConfig.SUPABASE_URL.replaceAll("/+$", "");
        HttpURLConnection conn = (HttpURLConnection) new URL(base + path).openConnection();
        conn.setInstanceFollowRedirects(false);
        conn.setRequestMethod(method);
        conn.setConnectTimeout(10_000);
        conn.setReadTimeout(20_000);
        conn.setRequestProperty("apikey", BuildConfig.SUPABASE_ANON_KEY);
        conn.setRequestProperty("Accept", "application/json");
        return conn;
    }

    private static String readBody(HttpURLConnection conn) throws Exception {
        java.io.InputStream in = conn.getResponseCode() >= 400 ? conn.getErrorStream() : conn.getInputStream();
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
