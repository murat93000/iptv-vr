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
import android.view.Gravity;
import android.view.SurfaceView;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.extractor.DefaultExtractorsFactory;
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory;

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

    // ---- lecteur vidéo natif (ExoPlayer) : la vidéo est dessinée DERRIÈRE la WebView transparente ----
    private FrameLayout npHolder;
    private SurfaceView npSurface;
    private ExoPlayer npPlayer;
    private int npToken, npVW, npVH, rx, ry, rw, rh;
    private boolean npFullscreen;
    private String npUrl = "", npMime = "";
    private long npLastPos = -1, npLastMove = 0, npBufSince = 0;
    private int npRetries = 0;
    /** Relance le flux (coupure réseau, image figée, fin inattendue d'un direct) sans repasser par la page. */
    private void npReload() {
        if (npPlayer == null || npUrl.isEmpty()) return;
        try {
            long d = npPlayer.getDuration(), pos = npPlayer.getCurrentPosition();
            boolean live = npPlayer.isCurrentMediaItemLive() || d == androidx.media3.common.C.TIME_UNSET || d <= 0;
            MediaItem.Builder mb = new MediaItem.Builder().setUri(npUrl);
            if ("hls".equals(npMime)) mb.setMimeType(MimeTypes.APPLICATION_M3U8); else if ("ts".equals(npMime)) mb.setMimeType(MimeTypes.VIDEO_MP2T);
            if (!live && pos > 2000) npPlayer.setMediaItem(mb.build(), pos - 1500); else npPlayer.setMediaItem(mb.build());
            npPlayer.prepare(); npPlayer.setPlayWhenReady(true);
        } catch (Exception e) { }
        npLastPos = -1; npLastMove = android.os.SystemClock.uptimeMillis(); npBufSince = 0;
        npJs("buf", "");
    }
    private android.widget.ImageView splash;
    private void hideSplash() { runOnUiThread(() -> { if (splash != null) { root.removeView(splash); splash = null; } }); }
    private float npVolume = 1f;
    private final android.os.Handler npH = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable npPoll = new Runnable() {
        @Override public void run() {
            if (npPlayer != null) {
                try {
                    long d = npPlayer.getDuration();
                    boolean live = npPlayer.isCurrentMediaItemLive() || d == androidx.media3.common.C.TIME_UNSET || d <= 0;
                    boolean playing = npPlayer.getPlayWhenReady() && npPlayer.getPlaybackState() == Player.STATE_READY;
                    long now = android.os.SystemClock.uptimeMillis(), cp = npPlayer.getCurrentPosition();
                    int st = npPlayer.getPlaybackState();
                    if (st == Player.STATE_BUFFERING && npPlayer.getPlayWhenReady()) { if (npBufSince == 0) npBufSince = now; else if (now - npBufSince > 20000) { npReload(); return; } } else npBufSince = 0;
                    if (playing) { if (cp != npLastPos) { npLastPos = cp; npLastMove = now; } else if (now - npLastMove > 8000) { npReload(); return; } } else npLastMove = now;
                    npJs("pos", (npPlayer.getCurrentPosition() / 1000.0) + "|" + (live ? 0 : d / 1000.0) + "|" + (playing ? 1 : 0));
                } catch (Exception e) { }
                npH.postDelayed(this, 500);
            }
        }
    };

    private void npJs(String ev, String arg) {
        final String a = arg == null ? "" : arg.replace("\\", " ").replace("'", " ").replace("\n", " ");
        final String js = "window.__np&&window.__np('" + ev + "'," + npToken + ",'" + a + "')";
        runOnUiThread(() -> { if (web != null) web.evaluateJavascript(js, null); });
    }

    private void npStart(String url, String mime, int token, long startMs) {
        if (npPlayer == null) {
            DefaultHttpDataSource.Factory df = new DefaultHttpDataSource.Factory()
                    .setUserAgent(UA).setAllowCrossProtocolRedirects(true)
                    .setConnectTimeoutMs(15000).setReadTimeoutMs(20000);
            DefaultExtractorsFactory ef = new DefaultExtractorsFactory().setTsExtractorFlags(
                    DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES | DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS);
            npPlayer = new ExoPlayer.Builder(this, new DefaultRenderersFactory(this).setEnableDecoderFallback(true))
                    .setMediaSourceFactory(new DefaultMediaSourceFactory(df, ef))
                    .setLoadControl(new DefaultLoadControl.Builder().setBufferDurationsMs(20000, 60000, 4000, 8000).build())
                    .build();
            npPlayer.setVideoSurfaceView(npSurface);
            npPlayer.addListener(new Player.Listener() {
                @Override public void onPlaybackStateChanged(int st) {
                    if (st == Player.STATE_BUFFERING) npJs("buf", "");
                    else if (st == Player.STATE_READY) { npRetries = 0; npJs("play", ""); }
                    else if (st == Player.STATE_ENDED) {
                        long d = npPlayer.getDuration();
                        if (npPlayer.isCurrentMediaItemLive() || d == androidx.media3.common.C.TIME_UNSET || d <= 0) npReload(); else npJs("end", "");
                    }
                }
                @Override public void onPlayerError(PlaybackException e) {
                    boolean net = e.errorCode >= PlaybackException.ERROR_CODE_IO_UNSPECIFIED && e.errorCode < PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED;
                    if ((net || e.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) && npRetries < 3) { npRetries++; npReload(); return; }
                    npJs("err", e.getErrorCodeName());
                }
                @Override public void onVideoSizeChanged(VideoSize v) {
                    npVW = Math.round(v.width * (v.pixelWidthHeightRatio > 0 ? v.pixelWidthHeightRatio : 1f)); npVH = v.height;
                    npLayout();
                    String c = "";
                    try { if (npPlayer.getVideoFormat() != null) c += " · " + npPlayer.getVideoFormat().sampleMimeType + (npPlayer.getVideoFormat().codecs != null ? " " + npPlayer.getVideoFormat().codecs : ""); } catch (Exception x) { }
                    try { if (npPlayer.getAudioFormat() != null) c += " · audio " + npPlayer.getAudioFormat().sampleMimeType; } catch (Exception x) { }
                    npJs("size", v.width + "×" + v.height + c);
                }
            });
        }
        npToken = token; npVW = 0; npVH = 0; npUrl = url; npMime = mime == null ? "" : mime; npRetries = 0; npLastPos = -1; npLastMove = android.os.SystemClock.uptimeMillis(); npBufSince = 0;
        MediaItem.Builder mb = new MediaItem.Builder().setUri(url);
        if ("hls".equals(mime)) mb.setMimeType(MimeTypes.APPLICATION_M3U8);
        else if ("ts".equals(mime)) mb.setMimeType(MimeTypes.VIDEO_MP2T);
        if (startMs > 0) npPlayer.setMediaItem(mb.build(), startMs); else npPlayer.setMediaItem(mb.build());
        npPlayer.setVolume(npVolume);
        npPlayer.prepare();
        npPlayer.setPlayWhenReady(true);
        npH.removeCallbacks(npPoll); npH.postDelayed(npPoll, 500);
        npLayout();
    }

    private void npRelease() {
        npH.removeCallbacks(npPoll);
        if (npPlayer != null) { try { npPlayer.stop(); npPlayer.release(); } catch (Exception e) { } npPlayer = null; }
        npFullscreen = false; npVW = 0; npVH = 0;
        if (npHolder != null) npHolder.setVisibility(View.GONE);
    }

    private void npLayout() {
        if (npHolder == null) return;
        if (rw <= 0 || rh <= 0 || npPlayer == null) { npHolder.setVisibility(View.GONE); return; }
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(rw, rh);
        lp.leftMargin = rx; lp.topMargin = ry;
        npHolder.setLayoutParams(lp);
        int sw = rw, sh = rh;
        if (npVW > 0 && npVH > 0) {
            float a = (float) npVW / npVH;
            if (rw / (float) rh > a) sw = Math.round(rh * a); else sh = Math.round(rw / a);
        }
        npSurface.setLayoutParams(new FrameLayout.LayoutParams(sw, sh, Gravity.CENTER));
        npHolder.setVisibility(View.VISIBLE);
    }

    public class Bridge {
        @JavascriptInterface public String version() { return "1.3"; }
        @JavascriptInterface public String npAvail() { return "1"; }
        @JavascriptInterface public void ready() { hideSplash(); }
        @JavascriptInterface public void npPlay(final String url, final String mime, final int token) { runOnUiThread(() -> npStart(url, mime, token, 0)); }
        @JavascriptInterface public void npPlayAt(final String url, final String mime, final int token, final int startMs) { runOnUiThread(() -> npStart(url, mime, token, startMs)); }
        @JavascriptInterface public void npSeek(final int ms) { runOnUiThread(() -> { if (npPlayer != null) npPlayer.seekTo(ms); }); }
        @JavascriptInterface public void npVol(final double v) { runOnUiThread(() -> { npVolume = (float) Math.max(0, Math.min(1, v)); if (npPlayer != null) npPlayer.setVolume(npVolume); }); }
        @JavascriptInterface public void npStop() { runOnUiThread(() -> npRelease()); }
        @JavascriptInterface public void npRect(final int x, final int y, final int w, final int h) { runOnUiThread(() -> { rx = x; ry = y; rw = w; rh = h; npLayout(); }); }
        @JavascriptInterface public void npPause(final boolean p) { runOnUiThread(() -> { if (npPlayer != null) { if (p) npPlayer.pause(); else { if (npPlayer.isCurrentMediaItemDynamic()) npPlayer.seekToDefaultPosition(); npPlayer.play(); } } }); }
        @JavascriptInterface public void npMute(final boolean m) { runOnUiThread(() -> { if (npPlayer != null) npPlayer.setVolume(m ? 0f : npVolume); }); }
        @JavascriptInterface public void npFs(final boolean f) { npFullscreen = f; }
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
        npHolder = new FrameLayout(this);
        npHolder.setBackgroundColor(Color.BLACK);
        npHolder.setVisibility(View.GONE);
        npSurface = new SurfaceView(this);
        npHolder.addView(npSurface, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        root.addView(npHolder, new FrameLayout.LayoutParams(1, 1));
        web = new WebView(this);
        web.setBackgroundColor(Color.TRANSPARENT);
        root.addView(web, new FrameLayout.LayoutParams(-1, -1));
        splash = new android.widget.ImageView(this);
        splash.setBackgroundColor(Color.parseColor("#0a0b0f"));
        splash.setImageResource(R.drawable.tv_banner);
        splash.setScaleType(android.widget.ImageView.ScaleType.CENTER_INSIDE);
        splash.setPadding(80, 80, 80, 80);
        root.addView(splash, new FrameLayout.LayoutParams(-1, -1));
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(this::hideSplash, 25000);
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
    @Override protected void onPause() { super.onPause(); if (npPlayer != null) npPlayer.pause(); }
    @Override protected void onResume() { super.onResume(); immersive(); if (npPlayer != null) { if (npPlayer.isCurrentMediaItemDynamic()) npPlayer.seekToDefaultPosition(); npPlayer.play(); } }
    @Override public void onWindowFocusChanged(boolean f) { super.onWindowFocusChanged(f); if (f) immersive(); }
    private void immersive() {
        try {
            if (android.os.Build.VERSION.SDK_INT >= 28) getWindow().getAttributes().layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        } catch (Exception e) { }
    }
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
    @Override protected void onDestroy() { npRelease(); web.destroy(); super.onDestroy(); }

    @Override public void onBackPressed() {
        if (customView != null) { chrome.onHideCustomView(); return; }
        if (npFullscreen) { web.evaluateJavascript("window.__npBack&&window.__npBack()", null); return; }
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
