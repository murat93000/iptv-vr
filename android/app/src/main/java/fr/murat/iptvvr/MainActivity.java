package fr.murat.iptvvr;

import android.app.Activity;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/** IPTV VR : l'appli web (GitHub Pages) dans une WebView, avec un relais natif intégré.
 *  Les requêtes vers /__p?url=… sont faites par l'appareil lui-même (IP de ton téléphone),
 *  donc ni CORS, ni contenu mixte, ni serveur. */
public class MainActivity extends Activity {
    static final String HOME = "https://murat93000.github.io/iptv-vr/";
    static final String UA = "VLC/3.0.20 LibVLC/3.0.20";
    private WebView web;
    private View customView;
    private WebChromeClient.CustomViewCallback customCb;
    private FrameLayout root;
    private WebChromeClient chrome;
    private final OkHttpClient http = new OkHttpClient.Builder()
            .followRedirects(true).followSslRedirects(true)
            .connectTimeout(20, TimeUnit.SECONDS).readTimeout(40, TimeUnit.SECONDS).build();

    public class Bridge {
        @JavascriptInterface public String version() { return "1.0"; }
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.parseColor("#0a0b0f"));
        web = new WebView(this);
        root.addView(web, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        s.setUserAgentString(s.getUserAgentString() + " IPTVVRApp/1.0");
        web.addJavascriptInterface(new Bridge(), "IPTVAndroid");
        web.setWebViewClient(new WebViewClient() {
            @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                String p = u.getPath();
                if (p != null && p.endsWith("/__p")) return relay(r, u);
                return null;
            }
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                String h = r.getUrl().getHost();
                return h != null && !h.equals("murat93000.github.io");
            }
        });
        chrome = new WebChromeClient() {
            @Override public void onShowCustomView(View v, CustomViewCallback cb) {
                if (customView != null) { cb.onCustomViewHidden(); return; }
                customView = v; customCb = cb;
                root.addView(v, new FrameLayout.LayoutParams(-1, -1));
                web.setVisibility(View.GONE);
                hideBars(true);
            }
            @Override public void onHideCustomView() {
                if (customView == null) return;
                root.removeView(customView); customView = null;
                if (customCb != null) customCb.onCustomViewHidden();
                web.setVisibility(View.VISIBLE);
                hideBars(false);
            }
        };
        web.setWebChromeClient(chrome);
        if (b != null) web.restoreState(b); else web.loadUrl(HOME);
    }

    private void hideBars(boolean on) {
        View d = getWindow().getDecorView();
        d.setSystemUiVisibility(on ? (View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION) : View.SYSTEM_UI_FLAG_VISIBLE);
    }

    @Override protected void onSaveInstanceState(Bundle o) { super.onSaveInstanceState(o); web.saveState(o); }
    @Override protected void onPause() { super.onPause(); }
    @Override protected void onDestroy() { web.destroy(); super.onDestroy(); }

    @Override public void onBackPressed() {
        if (customView != null) { chrome.onHideCustomView(); return; }
        if (web.canGoBack()) web.goBack(); else super.onBackPressed();
    }

    private static WebResourceResponse err(int code, String msg, Map<String, String> cors) {
        return new WebResourceResponse("text/plain", "utf-8", code, msg.isEmpty() ? "Erreur" : "Erreur",
                cors, new ByteArrayInputStream(msg.getBytes(StandardCharsets.UTF_8)));
    }

    private WebResourceResponse relay(WebResourceRequest r, Uri u) {
        Map<String, String> cors = new HashMap<>();
        cors.put("Access-Control-Allow-Origin", "*");
        cors.put("Access-Control-Allow-Headers", "*");
        cors.put("Access-Control-Allow-Methods", "GET,HEAD,OPTIONS");
        cors.put("Access-Control-Expose-Headers", "Content-Length,Content-Range,Content-Type");
        String target = u.getQueryParameter("url");
        String m = r.getMethod();
        if ("OPTIONS".equals(m)) return new WebResourceResponse("text/plain", "utf-8", 204, "No Content", cors, new ByteArrayInputStream(new byte[0]));
        if (target == null || !target.matches("(?i)^https?://.*")) return err(400, "parametre url manquant", cors);
        try {
            Request.Builder rb = new Request.Builder().url(target).header("User-Agent", UA);
            Map<String, String> in = r.getRequestHeaders();
            for (String k : new String[]{"Range", "If-Range", "Accept"}) {
                for (Map.Entry<String, String> e : in.entrySet()) if (e.getKey().equalsIgnoreCase(k)) rb.header(k, e.getValue());
            }
            if ("HEAD".equals(m)) rb.head(); else rb.get();
            Response resp = http.newCall(rb.build()).execute();
            String ct = resp.header("Content-Type", "");
            Map<String, String> out = new HashMap<>(cors);
            for (String k : new String[]{"Content-Length", "Content-Range", "Accept-Ranges"}) {
                String v = resp.header(k); if (v != null) out.put(k, v);
            }
            int code = resp.code();
            if (code < 200 || code > 599 || (code >= 300 && code < 400)) code = 502;
            String reason = resp.message() == null || resp.message().isEmpty() ? "OK" : resp.message();
            boolean m3u8 = ct != null && ct.toLowerCase().contains("mpegurl") || target.toLowerCase().matches(".*\\.m3u8?(\\?.*)?$");
            if (resp.isSuccessful() && m3u8 && resp.body() != null) {
                String txt = new String(resp.body().bytes(), StandardCharsets.UTF_8);
                out.remove("Content-Length");
                if (txt.contains("#EXT-X-")) {
                    String prefix = u.getScheme() + "://" + u.getAuthority() + u.getPath() + "?t=1&url=";
                    String base = resp.request().url().toString();
                    StringBuilder sb = new StringBuilder();
                    for (String line : txt.split("\\r?\\n", -1)) {
                        String t = line.trim();
                        if (t.isEmpty()) sb.append(line);
                        else if (t.startsWith("#")) {
                            java.util.regex.Matcher mm = java.util.regex.Pattern.compile("URI=\"([^\"]+)\"").matcher(line);
                            StringBuffer lb = new StringBuffer();
                            while (mm.find()) mm.appendReplacement(lb, java.util.regex.Matcher.quoteReplacement("URI=\"" + abs(prefix, base, mm.group(1)) + "\""));
                            mm.appendTail(lb); sb.append(lb);
                        } else sb.append(abs(prefix, base, t));
                        sb.append('\n');
                    }
                    txt = sb.toString();
                }
                return new WebResourceResponse("application/vnd.apple.mpegurl", "utf-8", code, reason, out,
                        new ByteArrayInputStream(txt.getBytes(StandardCharsets.UTF_8)));
            }
            String mime = "application/octet-stream", enc = null;
            if (ct != null && !ct.isEmpty()) {
                MediaType mt = MediaType.parse(ct);
                if (mt != null) { mime = mt.type() + "/" + mt.subtype(); if (mt.charset() != null) enc = mt.charset().name(); }
            }
            if (resp.body() == null || "HEAD".equals(m)) return new WebResourceResponse(mime, enc, code, reason, out, new ByteArrayInputStream(new byte[0]));
            return new WebResourceResponse(mime, enc, code, reason, out, resp.body().byteStream());
        } catch (Exception e) {
            return err(502, "origine injoignable : " + e.getMessage(), cors);
        }
    }

    private static String abs(String prefix, String base, String x) {
        try { return prefix + URLEncoder.encode(URI.create(base).resolve(x).toString(), "UTF-8"); }
        catch (Exception e) { return x; }
    }
}
