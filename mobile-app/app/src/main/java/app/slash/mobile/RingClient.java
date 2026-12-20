package app.slash.mobile;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

import app.slash.mobile.connect.SupabaseSession;

/** The WebView, Android assistant and background sync share one authenticated transport. */
public final class RingClient {
    private final SupabaseSession session;
    private final String device;
    private final String owner;

    public RingClient(Context context) {
        session = new SupabaseSession(context);
        owner = session.userId();
        device = deviceId(context, owner);
    }

    static synchronized String deviceId(Context ctx, String user) {
        SharedPreferences prefs = ctx.getSharedPreferences("slash_install", Context.MODE_PRIVATE);
        String key = "id:" + user;
        String id = prefs.getString(key, "");
        if (id.isEmpty()) {
            id = "android_" + UUID.randomUUID().toString().replace("-", "");
            prefs.edit().putString(key, id).apply();
        }
        return id;
    }

    public JSONObject request(String path, String method, JSONObject body) throws Exception {
        String jwt = session.accessToken();
        if (jwt == null || jwt.isEmpty() || owner.isEmpty() || !owner.equals(session.userId())) {
            return response(401, new JSONObject().put("error", "Sign in to use OpenSlash Cloud."));
        }
        JSONObject result = requestWithToken(path, method, body, jwt);
        if (!owner.equals(session.userId())) throw new IllegalStateException("Account changed");
        return result;
    }

    JSONObject requestWithToken(String path, String method, JSONObject body, String jwt) throws Exception {
        // No arbitrary URLs or redirects: credentials must stay on the configured backend.
        if (!path.matches("/api/ring/[A-Za-z0-9_/-]+(?:[?][^#\\s]*)?")
                || !("GET".equals(method) || "POST".equals(method))) {
            throw new IllegalArgumentException("Unsupported ring request");
        }
        URL endpoint = new URL(BuildConfig.BACKEND_URL.replaceAll("/+$", "") + path);
        if (!"https".equals(endpoint.getProtocol()) && !"10.0.2.2".equals(endpoint.getHost())
                && !"127.0.0.1".equals(endpoint.getHost()) && !"localhost".equals(endpoint.getHost())) {
            throw new IllegalArgumentException("HTTPS required");
        }
        HttpURLConnection connection = (HttpURLConnection) endpoint.openConnection();
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setRequestMethod(method);
            connection.setConnectTimeout(15000);
            connection.setReadTimeout("POST".equals(method) ? 100000 : 25000);
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("Authorization", "Bearer " + jwt);
            connection.setRequestProperty("x-ring-device", device);
            if ("POST".equals(method)) {
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/json");
                byte[] data = (body == null ? "{}" : body.toString()).getBytes(StandardCharsets.UTF_8);
                connection.setFixedLengthStreamingMode(data.length);
                try (OutputStream out = connection.getOutputStream()) { out.write(data); }
            }
            int status = connection.getResponseCode();
            InputStream stream = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
            StringBuilder json = new StringBuilder();
            if (stream != null) {
                try (BufferedReader input = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                    char[] buffer = new char[4096];
                    int n;
                    while ((n = input.read(buffer)) != -1) {
                        if (json.length() + n > 4_000_000) throw new IllegalStateException("Response too large");
                        json.append(buffer, 0, n);
                    }
                }
            }
            if (status == 204) return response(status, new JSONObject());
            try { return response(status, new JSONObject(json.toString())); }
            catch (org.json.JSONException malformed) {
                return response(status >= 400 ? status : 502,
                        new JSONObject().put("error", "OpenSlash Cloud did not return a valid response."));
            }
        } finally { connection.disconnect(); }
    }

    private static JSONObject response(int status, JSONObject data) throws Exception {
        return new JSONObject().put("status", status).put("data", data);
    }
}
