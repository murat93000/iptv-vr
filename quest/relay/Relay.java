package fr.kinovra.quest;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/** Relais HTTP natif : l'appareil contacte lui-même le serveur (son IP, pas de CORS, pas de contenu mixte). */
final class Relay {
    static final String UA = "VLC/3.0.20 LibVLC/3.0.20";

    static final class Result {
        int code = 502; String reason = "Bad Gateway"; String mime = "text/plain"; String enc = "utf-8";
        Map<String, String> headers = new HashMap<>(); InputStream body; long length = -1;
    }

    static Map<String, String> cors() {
        Map<String, String> c = new HashMap<>();
        c.put("Access-Control-Allow-Origin", "*");
        c.put("Access-Control-Allow-Private-Network", "true");
        c.put("Access-Control-Allow-Headers", "*");
        c.put("Access-Control-Allow-Methods", "GET,HEAD,OPTIONS");
        c.put("Access-Control-Expose-Headers", "Content-Length,Content-Range,Content-Type");
        return c;
    }

    static Result text(int code, String reason, String mime, String msg) {
        Result r = new Result(); r.code = code; r.reason = reason; r.mime = mime; r.headers = cors();
        byte[] b = msg.getBytes(StandardCharsets.UTF_8); r.body = new ByteArrayInputStream(b); r.length = b.length; return r;
    }

    /** prefix = adresse de ce relais suivie de "?t=1&url=" (sert à réécrire les playlists HLS). */
    static Result fetch(OkHttpClient http, String method, String target, Map<String, String> in, String prefix) {
        if (target == null || !target.matches("(?i)^https?://.*")) return text(400, "Bad Request", "text/plain", "parametre url manquant");
        try {
            Request.Builder rb = new Request.Builder().url(target).header("User-Agent", UA);
            for (String k : new String[]{"Range", "If-Range", "Accept"})
                for (Map.Entry<String, String> e : in.entrySet()) if (e.getKey().equalsIgnoreCase(k)) rb.header(k, e.getValue());
            if ("HEAD".equals(method)) rb.head(); else rb.get();
            Response resp = http.newCall(rb.build()).execute();
            String ct = resp.header("Content-Type", "");
            Result r = new Result(); r.headers = cors();
            for (String k : new String[]{"Content-Length", "Content-Range", "Accept-Ranges"}) {
                String v = resp.header(k); if (v != null) r.headers.put(k, v);
            }
            int code = resp.code();
            if (code < 200 || code > 599 || (code >= 300 && code < 400)) code = 502;
            r.code = code; r.reason = resp.message() == null || resp.message().isEmpty() ? "OK" : resp.message();
            boolean m3u8 = (ct != null && ct.toLowerCase().contains("mpegurl")) || target.toLowerCase().matches(".*\\.m3u8?(\\?.*)?$");
            if (resp.isSuccessful() && m3u8 && resp.body() != null && !"HEAD".equals(method)) {
                String txt = new String(resp.body().bytes(), StandardCharsets.UTF_8);
                r.headers.remove("Content-Length");
                if (txt.contains("#EXT-X-")) txt = rewrite(txt, prefix, resp.request().url().toString());
                byte[] b = txt.getBytes(StandardCharsets.UTF_8);
                r.mime = "application/vnd.apple.mpegurl"; r.enc = "utf-8"; r.body = new ByteArrayInputStream(b); r.length = b.length;
                return r;
            }
            r.mime = "application/octet-stream"; r.enc = null;
            if (ct != null && !ct.isEmpty()) {
                MediaType mt = MediaType.parse(ct);
                if (mt != null) { r.mime = mt.type() + "/" + mt.subtype(); if (mt.charset() != null) r.enc = mt.charset().name(); }
            }
            String cl = r.headers.get("Content-Length"); if (cl != null) try { r.length = Long.parseLong(cl); } catch (Exception ignore) {}
            r.body = (resp.body() == null || "HEAD".equals(method)) ? new ByteArrayInputStream(new byte[0]) : resp.body().byteStream();
            return r;
        } catch (Exception e) {
            return text(502, "Bad Gateway", "text/plain", "origine injoignable : " + e.getMessage());
        }
    }

    private static String rewrite(String txt, String prefix, String base) {
        StringBuilder sb = new StringBuilder();
        Pattern uri = Pattern.compile("URI=\"([^\"]+)\"");
        for (String line : txt.split("\\r?\\n", -1)) {
            String t = line.trim();
            if (t.isEmpty()) sb.append(line);
            else if (t.startsWith("#")) {
                Matcher mm = uri.matcher(line); StringBuffer lb = new StringBuffer();
                while (mm.find()) mm.appendReplacement(lb, Matcher.quoteReplacement("URI=\"" + abs(prefix, base, mm.group(1)) + "\""));
                mm.appendTail(lb); sb.append(lb);
            } else sb.append(abs(prefix, base, t));
            sb.append('\n');
        }
        return sb.toString();
    }

    private static String abs(String prefix, String base, String x) {
        try { return prefix + URLEncoder.encode(URI.create(base).resolve(x).toString(), "UTF-8"); }
        catch (Exception e) { return x; }
    }
}
