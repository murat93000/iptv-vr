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

import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;

/** IPTV VR : l'appli web (GitHub Pages) dans une WebView, avec un relais natif intégré.
 *  Les requêtes vers /__p?url=… sont faites par l'appareil lui-même (IP de ton téléphone),
 *  donc ni CORS, ni contenu mixte, ni serveur. */
public class MainActivity extends Activity {
    static final String HOME = "https://kinovra.fr/app/";
    static final String UA = "VLC/3.0.20 LibVLC/3.0.20";
    private WebView web;
    private View customView;
    private WebChromeClient.CustomViewCallback customCb;
    private FrameLayout root;
    private WebChromeClient chrome;
    private android.webkit.ValueCallback<Uri[]> fileCb;
    private final OkHttpClient http = new OkHttpClient.Builder()
            .followRedirects(true).followSslRedirects(true)
            .connectTimeout(20, TimeUnit.SECONDS).readTimeout(40, TimeUnit.SECONDS).build();

    public class Bridge {
        @JavascriptInterface public String version() { return "1.2"; }
        @JavascriptInterface public void openVR(final String data) {
            runOnUiThread(() -> {
                startProxy();
                new android.os.Handler().postDelayed(() -> {
                    try { startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse("http://127.0.0.1:" + LocalServer.PORT + "/" + (data != null && !data.isEmpty() ? "#imp=" + data : ""))).addCategory(android.content.Intent.CATEGORY_BROWSABLE)); }
                    catch (Exception e) { }
                }, 400);
            });
        }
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
        s.setTextZoom(100); // la mise en page est calibrée pour 100 % : on ignore la taille de police système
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
                return h != null && !(h.equals("kinovra.fr") || h.equals("www.kinovra.fr") || h.equals("murat93000.github.io"));
            }
        });
        chrome = new WebChromeClient() {
            @Override public boolean onShowFileChooser(WebView w, android.webkit.ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (fileCb != null) fileCb.onReceiveValue(null);
                fileCb = cb;
                android.content.Intent i = new android.content.Intent(android.content.Intent.ACTION_GET_CONTENT);
                i.addCategory(android.content.Intent.CATEGORY_OPENABLE);
                java.util.ArrayList<String> types = new java.util.ArrayList<>();
                for (String ty : p.getAcceptTypes()) { if (ty != null && ty.contains("/")) types.add(ty); }
                if (types.isEmpty()) { types.add("image/*"); types.add("video/*"); }
                i.setType(types.size() == 1 ? types.get(0) : "*/*");
                if (types.size() > 1) i.putExtra(android.content.Intent.EXTRA_MIME_TYPES, types.toArray(new String[0]));
                i.putExtra(android.content.Intent.EXTRA_ALLOW_MULTIPLE, true);
                try { startActivityForResult(i, 77); } catch (Exception e) { fileCb = null; return false; }
                return true;
            }
            @Override public void onPermissionRequest(final android.webkit.PermissionRequest req) {
                boolean cam = false;
                for (String r : req.getResources()) if (android.webkit.PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(r)) cam = true;
                if (!cam) { req.deny(); return; }
                if (android.os.Build.VERSION.SDK_INT >= 23 && checkSelfPermission(android.Manifest.permission.CAMERA) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    camReq = req;
                    requestPermissions(new String[]{android.Manifest.permission.CAMERA}, 78);
                } else req.grant(new String[]{android.webkit.PermissionRequest.RESOURCE_VIDEO_CAPTURE});
            }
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
        startProxy();
        if (isQuest() && b == null) { // casque : une seule appli — on ouvre directement le lecteur dans le navigateur (VR), cet écran se ferme
            LocalServer.ensureStarted();
            new android.os.Handler().postDelayed(() -> {
                try {
                    startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse("http://127.0.0.1:" + LocalServer.PORT + "/")).addCategory(android.content.Intent.CATEGORY_BROWSABLE));
                    finish();
                } catch (Exception e) { web.loadUrl(HOME); }
            }, 500);
            return;
        }
        if (b != null) web.restoreState(b); else web.loadUrl(linkUrl(getIntent()));
    }

    // lien de jumelage scanné avec l'appareil photo : on l'ouvre dans l'appli au lieu de Chrome
    private static String linkUrl(android.content.Intent in) {
        try {
            Uri d = in == null ? null : in.getData();
            if (d != null && "kinovra.fr".equals(d.getHost()) && d.getPath() != null && d.getPath().startsWith("/lien")) return d.toString();
        } catch (Exception e) { }
        return HOME;
    }

    @Override protected void onNewIntent(android.content.Intent in) {
        super.onNewIntent(in);
        setIntent(in);
        String u = linkUrl(in);
        if (!u.equals(HOME)) web.loadUrl(u);
    }

    private android.webkit.PermissionRequest camReq;
    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        if (code == 78 && camReq != null) {
            if (res.length > 0 && res[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) camReq.grant(new String[]{android.webkit.PermissionRequest.RESOURCE_VIDEO_CAPTURE});
            else camReq.deny();
            camReq = null;
        }
    }

    private static boolean isQuest() {
        String m = (android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL).toLowerCase();
        return m.contains("oculus") || m.contains("quest") || m.contains("meta");
    }

    private void startProxy() {
        try {
            android.content.Intent i = new android.content.Intent(this, ProxyService.class);
            if (android.os.Build.VERSION.SDK_INT >= 26) startForegroundService(i); else startService(i);
        } catch (Exception e) { LocalServer.ensureStarted(); }
    }

    private void hideBars(boolean on) {
        View d = getWindow().getDecorView();
        d.setSystemUiVisibility(on ? (View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION) : View.SYSTEM_UI_FLAG_VISIBLE);
    }

    @Override protected void onSaveInstanceState(Bundle o) { super.onSaveInstanceState(o); web.saveState(o); }
    @Override protected void onPause() { super.onPause(); }
    @Override protected void onActivityResult(int rc, int res, android.content.Intent d) {
        if (rc == 77) {
            Uri[] r = null;
            if (res == RESULT_OK && d != null) {
                if (d.getClipData() != null) { int n = d.getClipData().getItemCount(); r = new Uri[n]; for (int k = 0; k < n; k++) r[k] = d.getClipData().getItemAt(k).getUri(); }
                else if (d.getData() != null) r = new Uri[]{d.getData()};
            }
            if (fileCb != null) { fileCb.onReceiveValue(r); fileCb = null; }
        } else super.onActivityResult(rc, res, d);
    }
    @Override protected void onDestroy() { web.destroy(); super.onDestroy(); }

    @Override public void onBackPressed() {
        if (customView != null) { chrome.onHideCustomView(); return; }
        if (web.canGoBack()) web.goBack(); else super.onBackPressed();
    }

    private WebResourceResponse relay(WebResourceRequest r, Uri u) {
        String m = r.getMethod();
        Relay.Result x;
        if ("OPTIONS".equals(m)) x = Relay.text(204, "No Content", "text/plain", "");
        else x = Relay.fetch(http, m, u.getQueryParameter("url"), r.getRequestHeaders(), u.getScheme() + "://" + u.getAuthority() + u.getPath() + "?t=1&url=");
        return new WebResourceResponse(x.mime, x.enc, x.code, x.reason, x.headers, x.body);
    }
}
