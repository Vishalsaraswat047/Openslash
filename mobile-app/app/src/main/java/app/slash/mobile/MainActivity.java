package app.slash.mobile;

import android.app.Activity;
import android.content.Intent;
import android.content.res.AssetManager;
import android.net.Uri;
import android.os.Bundle;
import android.webkit.JavascriptInterface;
import android.webkit.MimeTypeMap;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.WebResourceRequest;
import android.os.Build;
import android.content.pm.PackageManager;
import android.Manifest;
import java.util.concurrent.atomic.AtomicReference;
import app.slash.mobile.connect.SupabaseSession;

import org.json.JSONObject;

import app.slash.mobile.assistant.VoicePromptQueue;

import java.io.InputStream;

/**
 * OpenSlash shell: a fullscreen WebView hosting the bundled
 * slash-assistant surface (assets/slash-assistant), with SlashNativeBridge
 * as the only host interface. Everything the surface needs Ã¢â‚¬â€ phone tools,
 * agent loop, dictation, files Ã¢â‚¬â€ is served by this APK itself.
 */
public final class MainActivity extends Activity {

    private static final int REQ_FILE_PICKER = 1001;
    private static final int REQ_ALERTS = 1002;
    private static final int REQ_WEB_MIC = 1003;
    private final AtomicReference<String> notification = new AtomicReference<>();
    private PermissionRequest micRequest;
    private java.util.function.Consumer<Boolean> notificationResult;

    private WebView webView;
    private SlashNativeBridge bridge;
    private ValueCallback<Uri[]> fileCallback;
    private String pendingOAuthJson;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        webView = findViewById(R.id.webview);

        WebView.setWebContentsDebuggingEnabled(
                (getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0);
        webView.getSettings().setJavaScriptEnabled(true);
        // Bundled assets are local: never serve a stale WebView cache after an
        // upgrade (a cached old bundle once masked new UI after -r installs).
        webView.getSettings().setCacheMode(android.webkit.WebSettings.LOAD_NO_CACHE);
        webView.getSettings().setDomStorageEnabled(true);
        webView.getSettings().setAllowFileAccess(false);
        webView.getSettings().setAllowContentAccess(false);
        webView.getSettings().setMediaPlaybackRequiresUserGesture(false);
        webView.getSettings().setSupportMultipleWindows(false);

        bridge = new SlashNativeBridge(this);
        webView.addJavascriptInterface(new JsBridgeFacade(bridge), "SlashNativeBridge");
        // Background voice prompts from the floating assistant land here.
        VoicePromptQueue.register(this, webView);

        // Serve the bundled surface over a synthetic https origin via
        // shouldInterceptRequest (framework-only WebViewAssetLoader pattern).
        // file:///android_asset has an opaque origin: module scripts are
        // CORS-blocked there, which intermittently blanked the whole UI.
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri url = request.getUrl();
                if (trusted(url)) return false;
                if (request.isForMainFrame() && "https".equals(url.getScheme())) {
                    try { startActivity(new Intent(Intent.ACTION_VIEW, url)); } catch (Exception ignored) { }
                }
                return true;
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                Uri target = request.getUrl();
                if (request.isForMainFrame() && !trusted(target)) return notFound();
                return serveAsset(view.getContext().getAssets(), target.toString());
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                if (!trusted(Uri.parse(url))) return;
                deliverOAuth();
                VoicePromptQueue.tryDeliver();
            }
        });
        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onPermissionRequest(PermissionRequest request) {
                if (!trusted(request.getOrigin()) || micRequest != null ||
                        !java.util.Arrays.asList(request.getResources()).contains(PermissionRequest.RESOURCE_AUDIO_CAPTURE)) {
                    request.deny();
                } else if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                    request.grant(new String[]{PermissionRequest.RESOURCE_AUDIO_CAPTURE});
                } else {
                    micRequest = request;
                    requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_WEB_MIC);
                }
            }

            @Override public void onPermissionRequestCanceled(PermissionRequest request) {
                if (micRequest == request) micRequest = null;
            }

            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                             FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = callback;
                launchFilePicker();
                return true;
            }
        });

        handleOAuthIntent(getIntent());
        handleNotification(getIntent(), false);
        webView.loadUrl("https://appassets.androidplatform.net/assets/slash-assistant/index.html");
    }

    @Override
    protected void onResume() {
        super.onResume();
        TaskAlerts.foreground(this, true);
        TaskAlerts.configure(this);
        if (new SupabaseSession(this).isSignedIn()) requestNotifications(false, null);
        VoicePromptQueue.tryDeliver();
        // Returning from the browser (OAuth connect) refreshes connections at once.
        evaluateInWebView("window.dispatchEvent(new Event('openslash:resume'));"
                + "window.dispatchEvent(new Event('focus'));");
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleOAuthIntent(intent);
        handleNotification(intent, true);
        deliverOAuth();
        VoicePromptQueue.tryDeliver();
        evaluateInWebView("window.dispatchEvent(new Event('openslash:resume'));"
                + "window.dispatchEvent(new Event('focus'));");
    }

    @Override protected void onPause() {
        TaskAlerts.foreground(this, false);
        super.onPause();
    }

    private static boolean trusted(Uri uri) {
        return uri != null && "https".equals(uri.getScheme()) && ASSET_HOST.equals(uri.getAuthority());
    }

    private void handleNotification(Intent intent, boolean notify) {
        if (intent == null || !TaskAlerts.OPEN_TASK.equals(intent.getAction())) return;
        String id = intent.getStringExtra("taskId");
        intent.removeExtra("taskId");
        if (id == null || !id.matches("[A-Za-z0-9:_-]{0,160}")) return;
        notification.set(id);
        if (notify) evaluateInWebView("window.dispatchEvent(new CustomEvent('openslash:notification',{detail:{taskId:"
                + JSONObject.quote(id) + "}}))");
    }

    String consumeNotification() { return notification.getAndSet(null); }

    void requestNotifications(boolean explicit, java.util.function.Consumer<Boolean> result) {
        android.content.SharedPreferences prefs = getSharedPreferences("slash_install", MODE_PRIVATE);
        if (Build.VERSION.SDK_INT < 33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED || notificationResult != null
                || (!explicit && prefs.getBoolean("asked", false))) {
            if (result != null) result.accept(TaskAlerts.enabled(this));
            return;
        }
        prefs.edit().putBoolean("asked", true).apply();
        notificationResult = result == null ? granted -> {} : result;
        requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_ALERTS);
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(code, permissions, grants);
        boolean granted = grants.length > 0 && grants[0] == PackageManager.PERMISSION_GRANTED;
        if (code == REQ_WEB_MIC && micRequest != null) {
            if (granted) micRequest.grant(new String[]{PermissionRequest.RESOURCE_AUDIO_CAPTURE});
            else micRequest.deny();
            micRequest = null;
        } else if (code == REQ_ALERTS) {
            if (notificationResult != null) notificationResult.accept(granted);
            notificationResult = null;
            TaskAlerts.configure(this);
        } else if (code == SlashNativeBridge.REQ_DICTATION) bridge.onMicPermission(granted);
    }

    /** Parse an openslash://auth return: tokens arrive in the fragment (implicit flow). */
    private void handleOAuthIntent(Intent intent) {
        try {
            if (intent == null || intent.getData() == null) return;
            Uri data = intent.getData();
            if (!"openslash".equals(data.getScheme()) || !"auth".equals(data.getHost())) return;
            intent.setData(null); // never replay a consumed login after activity recreation
            JSONObject payload = new JSONObject();
            String fragment = data.getEncodedFragment();
            if (fragment != null && !fragment.isEmpty()) {
                for (String pair : fragment.split("&")) {
                    String[] kv = pair.split("=", 2);
                    if (kv.length == 2) {
                        payload.put(Uri.decode(kv[0]), Uri.decode(kv[1]));
                    }
                }
            }
            for (String key : data.getQueryParameterNames()) {
                String v = data.getQueryParameter(key);
                if (v != null && !v.isEmpty()) payload.put(key, v);
            }
            if (payload.has("access_token") || payload.has("code") || payload.has("error")
                    || payload.has("connectionId") || payload.has("provider")) {
                pendingOAuthJson = payload.toString();
            }
        } catch (Exception ignored) { }
    }

    /** Hand OAuth tokens to the bundle once its callback exists (retry briefly). */
    private void deliverOAuth() {
        if (webView == null || pendingOAuthJson == null) return;
        final String json = pendingOAuthJson;
        final int[] attempts = {0};
        final Runnable[] self = new Runnable[1];
        self[0] = () -> {
            if (webView == null || !json.equals(pendingOAuthJson)) return;
            webView.evaluateJavascript(
                    "(window.__slashOAuthCallback ? (window.__slashOAuthCallback(" + json + "), 'true') : 'false')",
                    value -> {
                        if (webView == null || !json.equals(pendingOAuthJson)) return;
                        if ("\"true\"".equals(value)) {
                            pendingOAuthJson = null;
                        } else if (attempts[0]++ < 24) {
                            webView.postDelayed(self[0], 500);
                        }
                    });
        };
        webView.postDelayed(self[0], 300);
    }



    // Supabase cloud account (publishable key â€” desktop uses the same project).
    // Values come from local.properties via BuildConfig (see build.gradle.kts);
    // defaults match the shared OpenSlash Supabase project.
    private static final String BACKEND_URL = BuildConfig.BACKEND_URL;
    private static final String SUPABASE_URL = BuildConfig.SUPABASE_URL;
    private static final String SUPABASE_ANON_KEY = BuildConfig.SUPABASE_ANON_KEY;
    private static final String ASSET_HOST = "appassets.androidplatform.net";

    /** Map https://appassets.androidplatform.net/assets/<path> Ã¢â€ â€™ APK assets.
     *  Misses on our own host return an explicit 404 (never null): null lets
     *  WebView fall through to a real network DNS lookup for
     *  appassets.androidplatform.net (ERR_NAME_NOT_RESOLVED console spam). */
    static WebResourceResponse serveAsset(AssetManager assets, String url) {
        try {
            Uri uri = Uri.parse(url);
            if (!trusted(uri)) return null;
            String path = uri.getPath();
            String prefix = "/assets/";
            if (path == null || !path.startsWith(prefix)) return notFound();
            String assetPath = path.substring(prefix.length());
            if (assetPath.isEmpty() || assetPath.contains("..")) return notFound();
            // Configure auth before the first React render, including a cold OAuth return.
            if ("slash-assistant/native-config.js".equals(assetPath)) {
                String js = "window.__SLASH_SUPABASE__={url:" + JSONObject.quote(SUPABASE_URL)
                        + ",anonKey:" + JSONObject.quote(SUPABASE_ANON_KEY) + "};"
                        + "window.__SLASH_BACKEND_URL__=" + JSONObject.quote(BACKEND_URL) + ";";
                return new WebResourceResponse("application/javascript", "UTF-8",
                        new java.io.ByteArrayInputStream(js.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            }
            if (assetPath.equals("favicon.ico")) {
                WebResourceResponse ok = new WebResourceResponse("image/x-icon", "UTF-8",
                        new java.io.ByteArrayInputStream(new byte[0]));
                try { ok.setStatusCodeAndReasonPhrase(200, "OK"); } catch (Exception ignored) { }
                return ok;
            }
            InputStream stream;
            try {
                stream = assets.open(assetPath);
            } catch (Exception miss) {
                return notFound();
            }
            String ext = "";
            int dot = assetPath.lastIndexOf('.');
            if (dot >= 0) ext = assetPath.substring(dot + 1).toLowerCase(java.util.Locale.ROOT);
            String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
            if (mime == null) mime = "application/octet-stream";
            String encoding = (mime.startsWith("text/") || mime.contains("javascript") || mime.contains("json"))
                    ? "UTF-8" : null;
            if ("slash-assistant/index.html".equals(assetPath)) {
                java.io.ByteArrayOutputStream html = new java.io.ByteArrayOutputStream();
                try (InputStream source = stream) {
                    byte[] chunk = new byte[4096];
                    int n;
                    while ((n = source.read(chunk)) != -1) html.write(chunk, 0, n);
                }
                String page = html.toString("UTF-8").replace("<head>",
                        "<head><script src=\"./native-config.js\"></script>");
                stream = new java.io.ByteArrayInputStream(page.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            WebResourceResponse response = new WebResourceResponse(mime, encoding, stream);
            if ("text/html".equals(mime)) {
                // Android exposes JavascriptInterface to *all frames*. Don't host
                // an external iframe in the same WebView as account and phone tools.
                response.setResponseHeaders(java.util.Collections.singletonMap("Content-Security-Policy",
                        "frame-src 'none'; object-src 'none'; form-action 'none'; base-uri 'self'; script-src 'self' 'wasm-unsafe-eval'"));
            }
            return response;
        } catch (Exception e) {
            return notFound();
        }
    }

    private static WebResourceResponse notFound() {
        WebResourceResponse r = new WebResourceResponse("text/plain", "UTF-8",
                new java.io.ByteArrayInputStream(new byte[0]));
        try { r.setStatusCodeAndReasonPhrase(404, "Not Found"); } catch (Exception ignored) { }
        return r;
    }

    /** Evaluate a script in the WebView (main thread). */
    public void evaluateInWebView(String script) {
        if (webView != null) webView.evaluateJavascript(script, null);
    }

    /** Settings Ã¢â€ â€™ Data: drop the WebView HTTP cache + history (local assets). */
    public void clearWebCache() {
        if (webView != null) {
            webView.clearCache(true);
            webView.clearHistory();
        }
        try {
            java.io.File attachments = new java.io.File(getCacheDir(), "attachments");
            if (attachments.isDirectory()) {
                java.io.File[] files = attachments.listFiles();
                if (files != null) {
                    for (java.io.File f : files) {
                        //noinspection ResultOfMethodCallIgnored
                        f.delete();
                    }
                }
            }
        } catch (Exception ignored) { }
    }

    /** SAF picker used by both the WebView file chooser and bridge pickFiles. */
    public void launchFilePicker() {
        Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try {
            startActivityForResult(Intent.createChooser(intent, "Choose files"), REQ_FILE_PICKER);
        } catch (Exception ignored) {
            if (fileCallback != null) { fileCallback.onReceiveValue(null); fileCallback = null; }
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_FILE_PICKER) return;
        if (fileCallback != null) {
            Uri[] results = null;
            if (resultCode == RESULT_OK && data != null) {
                if (data.getClipData() != null) {
                    results = new Uri[data.getClipData().getItemCount()];
                    for (int i = 0; i < results.length; i++) results[i] = data.getClipData().getItemAt(i).getUri();
                } else if (data.getData() != null) {
                    results = new Uri[]{data.getData()};
                }
            }
            fileCallback.onReceiveValue(results);
            fileCallback = null;
        }
        if (bridge != null) bridge.onFilesPicked(resultCode, data);
    }

    @Override
    public void onBackPressed() {
        // Let the bundled surface route back first (its stack lives in JS);
        // only fall through to activity/WebView back when it declines.
        if (webView != null) {
            webView.evaluateJavascript(
                    "(window.__slashBack ? !!window.__slashBack() : false)",
                    result -> {
                        if (!"true".equals(result)) {
                            if (webView.canGoBack()) webView.goBack();
                            else MainActivity.super.onBackPressed();
                        }
                    });
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        VoicePromptQueue.unregister(webView);
        if (bridge != null) bridge.destroy();
        if (webView != null) {
            webView.removeJavascriptInterface("SlashNativeBridge");
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }

    /**
     * JavascriptInterface methods must be public on a class the WebView can
     * see; keep a thin facade so bridge internals stay package-private.
     */
    public static final class JsBridgeFacade {
        private final SlashNativeBridge bridge;

        JsBridgeFacade(SlashNativeBridge bridge) {
            this.bridge = bridge;
        }

        @JavascriptInterface
        public void call(String method, String payloadJson) {
            bridge.call(method, payloadJson);
        }

        @JavascriptInterface
        public String saveFile(String name, String mime, String base64) {
            return bridge.saveFile(name, mime, base64);
        }

        @JavascriptInterface
        public String platformVersion() {
            return android.os.Build.VERSION.RELEASE;
        }

        @JavascriptInterface
        public String isAvailable() {
            return "true";
        }
    }

    @SuppressWarnings("unused")
    private final Class<?> jsonRef = JSONObject.class;
}


