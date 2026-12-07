// Proxy CORS maison pour IPTV VR Player (Node 18+, aucune dependance).
// Lancement : TOKEN=ton_mot_de_passe node proxy.js   (port 8787 par defaut, PORT=... pour changer)
const http = require('http');
const { Readable } = require('stream');
const TOKEN = process.env.TOKEN || process.argv[2] || '';
const PORT = +(process.env.PORT || 8787);
if (!TOKEN) { console.error('Il faut un mot de passe : TOKEN=xxx node proxy.js'); process.exit(1); }

http.createServer(async (req, res) => {
  const proto = (req.headers['x-forwarded-proto'] || 'http').split(',')[0];
  const u = new URL(req.url, proto + '://' + (req.headers['x-forwarded-host'] || req.headers.host));
  const cors = {
    'Access-Control-Allow-Origin': process.env.ALLOW_ORIGIN || '*',
    'Access-Control-Allow-Headers': '*',
    'Access-Control-Allow-Methods': 'GET,HEAD,OPTIONS',
    'Access-Control-Expose-Headers': 'Content-Length,Content-Range,Content-Type'
  };
  const send = (code, txt) => { res.writeHead(code, { ...cors, 'content-type': 'text/plain; charset=utf-8' }); res.end(txt); };
  if (req.method === 'OPTIONS') { res.writeHead(204, cors); return res.end(); }
  if (req.method !== 'GET' && req.method !== 'HEAD') return send(405, 'methode refusee');
  if (u.searchParams.get('token') !== TOKEN) return send(403, 'interdit');
  const target = u.searchParams.get('url') || '';
  if (!/^https?:\/\//i.test(target)) return send(400, 'parametre url manquant');

  const h = { 'user-agent': 'Mozilla/5.0 (compatible; IPTVPlayer)' };
  for (const k of ['range', 'if-range', 'accept']) if (req.headers[k]) h[k] = req.headers[k];
  const ac = new AbortController();
  res.on('close', () => ac.abort());
  let r;
  try { r = await fetch(target, { headers: h, redirect: 'follow', signal: ac.signal, method: req.method }); }
  catch (e) { return send(502, 'origine injoignable : ' + e.message); }

  const out = { ...cors };
  for (const k of ['content-type', 'content-length', 'content-range', 'accept-ranges']) if (r.headers.get(k)) out[k] = r.headers.get(k);
  const ct = r.headers.get('content-type') || '';
  if (r.ok && (/mpegurl/i.test(ct) || /\.m3u8?(\?|$)/i.test(target))) {
    const txt = await r.text();
    delete out['content-length'];
    if (txt.includes('#EXT-X-')) {
      const prefix = u.origin + u.pathname + '?token=' + encodeURIComponent(TOKEN) + '&url=';
      const abs = x => prefix + encodeURIComponent(new URL(x, r.url).href);
      const body = txt.split(/\r?\n/).map(l => {
        if (!l.trim()) return l;
        if (l.startsWith('#')) return l.replace(/URI="([^"]+)"/g, (_, x) => 'URI="' + abs(x) + '"');
        return abs(l.trim());
      }).join('\n');
      out['content-type'] = 'application/vnd.apple.mpegurl';
      res.writeHead(r.status, out); return res.end(body);
    }
    res.writeHead(r.status, out); return res.end(txt);
  }
  res.writeHead(r.status, out);
  if (!r.body || req.method === 'HEAD') return res.end();
  Readable.fromWeb(r.body).on('error', () => res.destroy()).pipe(res);
}).listen(PORT, () => console.log('Proxy pret sur le port ' + PORT));
