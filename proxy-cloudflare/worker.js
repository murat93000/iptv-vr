// Proxy CORS pour IPTV VR Player — à déployer sur Cloudflare Workers.
//
// Utilisation côté app (champ « Proxy CORS ») :
//   https://TON-WORKER.workers.dev/?token=TON_JETON&url=
//
// Variables du Worker (Settings > Variables) :
//   TOKEN        (recommandé) jeton exigé dans ?token=… — sans lui, ton proxy est ouvert à tout le monde
//   ALLOW_ORIGIN (optionnel)  ex. https://ton-app.web.app — sinon « * »

export default {
  async fetch(req, env) {
    const u = new URL(req.url);
    const cors = {
      'Access-Control-Allow-Origin': env.ALLOW_ORIGIN || '*',
      'Access-Control-Allow-Headers': '*',
      'Access-Control-Allow-Methods': 'GET,HEAD,OPTIONS',
      'Access-Control-Expose-Headers': 'Content-Length,Content-Range,Content-Type'
    };
    if (req.method === 'OPTIONS') return new Response(null, { status: 204, headers: cors });
    if (req.method !== 'GET' && req.method !== 'HEAD') return new Response('méthode refusée', { status: 405, headers: cors });
    if (env.TOKEN && u.searchParams.get('token') !== env.TOKEN) return new Response('interdit', { status: 403, headers: cors });

    const target = u.searchParams.get('url') || '';
    if (!/^https?:\/\//i.test(target)) return new Response('paramètre url manquant', { status: 400, headers: cors });

    const h = new Headers();
    for (const k of ['range', 'if-range', 'accept']) if (req.headers.get(k)) h.set(k, req.headers.get(k));
    h.set('user-agent', 'Mozilla/5.0 (compatible; IPTVPlayer)');

    let r;
    try { r = await fetch(target, { headers: h, redirect: 'follow' }); }
    catch (e) { return new Response('origine injoignable : ' + e.message, { status: 502, headers: cors }); }

    const out = new Headers(cors);
    for (const k of ['content-type', 'content-length', 'content-range', 'accept-ranges'])
      if (r.headers.get(k)) out.set(k, r.headers.get(k));

    const ct = r.headers.get('content-type') || '';
    const looksM3u = /mpegurl/i.test(ct) || /\.m3u8?(\?|$)/i.test(target);
    if (looksM3u && r.ok) {
      const txt = await r.text();
      // Réécrit seulement les playlists HLS (segments / sous-playlists), pas les listes de chaînes M3U.
      if (txt.includes('#EXT-X-')) {
        const prefix = u.origin + u.pathname + '?' + (env.TOKEN ? 'token=' + encodeURIComponent(env.TOKEN) + '&' : '') + 'url=';
        const abs = x => prefix + encodeURIComponent(new URL(x, r.url).href);
        const body = txt.split(/\r?\n/).map(l => {
          if (!l.trim()) return l;
          if (l.startsWith('#')) return l.replace(/URI="([^"]+)"/g, (_, x) => 'URI="' + abs(x) + '"');
          return abs(l.trim());
        }).join('\n');
        out.delete('content-length');
        out.set('content-type', 'application/vnd.apple.mpegurl');
        return new Response(body, { status: r.status, headers: out });
      }
      out.delete('content-length');
      return new Response(txt, { status: r.status, headers: out });
    }
    return new Response(r.body, { status: r.status, headers: out });
  }
};
