package fr.murat.iptvvr;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;

/** Mini serveur HTTP sur 127.0.0.1 : sert l'appli (depuis GitHub Pages) et le relais /__p.
 *  Le navigateur du casque ouvre http://127.0.0.1:PORT/ (contexte sûr → WebXR possible). */
final class LocalServer extends Thread {
    static final int PORT = 8123;
    static final String SITE = "https://murat93000.github.io/iptv-vr";
    private static volatile LocalServer instance;
    private final OkHttpClient http = new OkHttpClient.Builder().followRedirects(true).followSslRedirects(true)
            .connectTimeout(20, TimeUnit.SECONDS).readTimeout(40, TimeUnit.SECONDS).build();
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private ServerSocket ss;

    static synchronized void ensureStarted() {
        if (instance != null && instance.isAlive()) return;
        instance = new LocalServer(); instance.setDaemon(true); instance.start();
    }

    @Override public void run() {
        try {
            ss = new ServerSocket(); ss.setReuseAddress(true);
            ss.bind(new java.net.InetSocketAddress(InetAddress.getByName("127.0.0.1"), PORT), 64);
            while (true) { final Socket s = ss.accept(); pool.execute(() -> handle(s)); }
        } catch (IOException e) { /* port déjà pris ou arrêt */ }
    }

    private static String readLine(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder(); int c;
        while ((c = in.read()) != -1) { if (c == '\n') break; if (c != '\r') sb.append((char) c); if (sb.length() > 16384) break; }
        return c == -1 && sb.length() == 0 ? null : sb.toString();
    }

    private void handle(Socket s) {
        try (Socket sock = s) {
            sock.setSoTimeout(60000);
            InputStream in = new BufferedInputStream(sock.getInputStream());
            String first = readLine(in); if (first == null) return;
            String[] p = first.split(" ");
            if (p.length < 2) return;
            String method = p[0], target = p[1];
            Map<String, String> hd = new HashMap<>();
            String l; while ((l = readLine(in)) != null && !l.isEmpty()) { int i = l.indexOf(':'); if (i > 0) hd.put(l.substring(0, i).trim(), l.substring(i + 1).trim()); }
            String path = target, query = ""; int q = target.indexOf('?'); if (q >= 0) { path = target.substring(0, q); query = target.substring(q + 1); }
            Relay.Result r;
            if ("OPTIONS".equals(method)) { r = Relay.text(204, "No Content", "text/plain", ""); }
            else if (!"GET".equals(method) && !"HEAD".equals(method)) { r = Relay.text(405, "Method Not Allowed", "text/plain", "methode refusee"); }
            else if (path.equals("/__iptvvr.json")) { r = Relay.text(200, "OK", "application/json", "{\"proxy\":\"http://127.0.0.1:" + PORT + "/__p?t=1&url=\",\"v\":\"android\"}"); }
            else if (path.equals("/__p")) {
                String url = null;
                for (String kv : query.split("&")) if (kv.startsWith("url=")) url = URLDecoder.decode(kv.substring(4), "UTF-8");
                r = Relay.fetch(http, method, url, hd, "http://127.0.0.1:" + PORT + "/__p?t=1&url=");
            } else {
                r = Relay.fetch(http, method, SITE + (path.equals("/") ? "/" : path), new HashMap<>(), "");
                r.headers.put("Cache-Control", "no-cache");
            }
            OutputStream out = sock.getOutputStream();
            StringBuilder h = new StringBuilder("HTTP/1.1 " + r.code + " " + r.reason + "\r\n");
            h.append("Content-Type: ").append(r.mime).append(r.enc != null ? "; charset=" + r.enc : "").append("\r\n");
            for (Map.Entry<String, String> e : r.headers.entrySet()) if (!e.getKey().equalsIgnoreCase("Content-Type")) h.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
            if (r.length >= 0 && !r.headers.containsKey("Content-Length")) h.append("Content-Length: ").append(r.length).append("\r\n");
            h.append("Connection: close\r\n\r\n");
            out.write(h.toString().getBytes(StandardCharsets.ISO_8859_1));
            if (!"HEAD".equals(method) && r.body != null) {
                byte[] buf = new byte[16384]; int n;
                try { while ((n = r.body.read(buf)) > 0) { out.write(buf, 0, n); out.flush(); } } finally { try { r.body.close(); } catch (Exception ignore) {} }
            }
            out.flush();
        } catch (Exception ignore) { }
    }
}
