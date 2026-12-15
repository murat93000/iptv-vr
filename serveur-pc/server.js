// Kinovra — serveur PC PC : sert l'app, fait proxy vers ton fournisseur (depuis TON adresse), et ouvre un lien HTTPS pour le casque.
'use strict';
const http = require('http'), fs = require('fs'), path = require('path'), os = require('os'), cp = require('child_process'), crypto = require('crypto');
const { Readable } = require('stream');
const QR = require('qrcode-generator');
let isSea = false; try { isSea = require('node:sea').isSea(); } catch (e) {}
const BASE = isSea ? path.dirname(process.execPath) : __dirname;
const APP = path.join(BASE, 'app'), CFG = path.join(BASE, 'config.json');
const VERSION = '1.2.0', HIDDEN = process.argv.includes('--hidden');
const PAGES = 'https://kinovra.fr/app/';
const APP_FILES = ['index.html', 'sw.js', 'manifest.webmanifest', 'manifest-meta.webmanifest', 'icon-192.png', 'icon-512.png', 'icon-maskable-512.png', 'logo.webp', 'logo-vr.webp', 'lib/hls.min.js', 'lib/three.min.js', 'lib/mpegts.js'];

let cfg = {}; try { cfg = JSON.parse(fs.readFileSync(CFG, 'utf8')); } catch (e) {}
const firstRun = !cfg.token;
if (!cfg.token) cfg.token = crypto.randomBytes(9).toString('hex');
cfg.port = cfg.port || 8080; cfg.tunnel = cfg.tunnel !== false;
cfg.ua = cfg.ua || 'VLC/3.0.20 LibVLC/3.0.20';
const save = () => { try { fs.writeFileSync(CFG, JSON.stringify(cfg, null, 2)); } catch (e) {} };
save();

const state = { seen: new Set(), port: 0, tunnel: '', tunnelMsg: 'démarrage…', log: [] };
const mask = u => { try { const x = new URL(u); return x.host + x.pathname.replace(/^\/(live|movie|series)\/[^/]+\/[^/]+\//, '/$1/***/***/').replace(/[?&](username|password)=[^&]*/g, '').slice(0, 70) + (x.search ? '?…' : ''); } catch (e) { return '?'; } };
const log = m => { const l = new Date().toLocaleTimeString('fr-FR') + '  ' + m; state.log.push(l); if (state.log.length > 60) state.log.shift(); console.log(l); };

const MIME = { '.html': 'text/html; charset=utf-8', '.js': 'text/javascript; charset=utf-8', '.svg': 'image/svg+xml', '.png': 'image/png', '.webmanifest': 'application/manifest+json', '.json': 'application/json', '.ico': 'image/x-icon', '.webp': 'image/webp' };
const isLocal = req => {
  const a = req.socket.remoteAddress || '';
  return /^(::1|127\.|::ffff:127\.)/.test(a) && !req.headers['cf-ray'] && !req.headers['x-forwarded-for'] && !req.headers['cf-connecting-ip'];
};
const originOf = req => (req.headers['x-forwarded-proto'] || 'http').split(',')[0] + '://' + (req.headers['x-forwarded-host'] || req.headers.host);
const lanIPs = () => { const o = []; for (const l of Object.values(os.networkInterfaces())) for (const i of l || []) if (i.family === 'IPv4' && !i.internal) o.push(i.address); return o; };
const startupFile = () => process.env.APPDATA ? path.join(process.env.APPDATA, 'Microsoft', 'Windows', 'Start Menu', 'Programs', 'Startup', 'IPTV-VR.vbs') : '';
const startupOn = () => { const f = startupFile(); return !!f && fs.existsSync(f); };
function setStartup(on) {
  const f = startupFile(); if (!f) return false;
  if (on) { const exe = process.execPath; fs.writeFileSync(f, 'CreateObject("WScript.Shell").Run Chr(34) & "' + exe + '" & Chr(34) & " --hidden", 0, False\r\n'); }
  else try { fs.unlinkSync(f); } catch (e) {}
  return startupOn();
}

/* ---------- proxy ---------- */
async function proxy(req, res, u) {
  const cors = { 'Access-Control-Allow-Origin': '*', 'Access-Control-Allow-Headers': '*', 'Access-Control-Allow-Methods': 'GET,HEAD,OPTIONS', 'Access-Control-Expose-Headers': 'Content-Length,Content-Range,Content-Type' };
  const send = (c, t) => { res.writeHead(c, { ...cors, 'content-type': 'text/plain; charset=utf-8' }); res.end(t); };
  if (req.method === 'OPTIONS') { res.writeHead(204, cors); return res.end(); }
  if (req.method !== 'GET' && req.method !== 'HEAD') return send(405, 'méthode refusée');
  if (u.searchParams.get('token') !== cfg.token) return send(403, 'interdit');
  const target = u.searchParams.get('url') || '';
  if (!/^https?:\/\//i.test(target)) return send(400, 'paramètre url manquant');
  const h = { 'user-agent': cfg.ua };
  for (const k of ['range', 'if-range', 'accept']) if (req.headers[k]) h[k] = req.headers[k];
  const ac = new AbortController(); res.on('close', () => ac.abort());
  let r;
  try { r = await fetch(target, { headers: h, redirect: 'follow', signal: ac.signal, method: req.method }); }
  catch (e) { if (e.name !== 'AbortError') log('✖ ' + mask(target) + ' → injoignable (' + e.message + (e.cause && e.cause.code ? ' / ' + e.cause.code : '') + ')'); return send(502, 'origine injoignable : ' + e.message); }
  if (!r.ok || !/^video|^audio|mpegurl|octet-stream|mp2t|json|xml|text/i.test(r.headers.get('content-type') || '')) log((r.ok ? '⚠ ' : '✖ ') + r.status + ' ' + mask(target) + ' [' + (r.headers.get('content-type') || 'sans type') + ']');
  else if (!state.seen.has(new URL(target).host + r.status)) { state.seen.add(new URL(target).host + r.status); log('✔ ' + r.status + ' ' + mask(target) + ' [' + (r.headers.get('content-type') || '') + ']'); }
  const out = { ...cors };
  for (const k of ['content-type', 'content-length', 'content-range', 'accept-ranges']) if (r.headers.get(k)) out[k] = r.headers.get(k);
  const ct = r.headers.get('content-type') || '';
  if (r.ok && (/mpegurl/i.test(ct) || /\.m3u8?(\?|$)/i.test(target))) {
    const txt = await r.text(); delete out['content-length'];
    if (txt.includes('#EXT-X-')) {
      const prefix = originOf(req) + '/?token=' + encodeURIComponent(cfg.token) + '&url=';
      const abs = x => prefix + encodeURIComponent(new URL(x, r.url).href);
      const body = txt.split(/\r?\n/).map(l => !l.trim() ? l : l.startsWith('#') ? l.replace(/URI="([^"]+)"/g, (_, x) => 'URI="' + abs(x) + '"') : abs(l.trim())).join('\n');
      out['content-type'] = 'application/vnd.apple.mpegurl'; res.writeHead(r.status, out); return res.end(body);
    }
    res.writeHead(r.status, out); return res.end(txt);
  }
  res.writeHead(r.status, out);
  if (!r.body || req.method === 'HEAD') return res.end();
  Readable.fromWeb(r.body).on('error', () => res.destroy()).pipe(res);
}

/* ---------- statique ---------- */
async function serveStatic(req, res, u) {
  let p = decodeURIComponent(u.pathname); if (p === '/') p = '/index.html';
  const f = path.normalize(path.join(APP, p));
  if (!f.startsWith(APP)) { res.writeHead(404); return res.end('introuvable'); }
  if (!fs.existsSync(f) || !fs.statSync(f).isFile()) { // fichier absent (ex. modèle IA) : on le télécharge une fois depuis kinovra.fr
    if (!/\.(js|css|png|webp|jpg|svg|json|onnx|wasm|webmanifest|html)$/i.test(p) || p.includes('..')) { res.writeHead(404); return res.end('introuvable'); }
    try {
      const r = await fetch(PAGES + p.replace(/^\//, ''), { signal: AbortSignal.timeout(120000) });
      if (!r.ok) { res.writeHead(404); return res.end('introuvable'); }
      fs.mkdirSync(path.dirname(f), { recursive: true }); fs.writeFileSync(f, Buffer.from(await r.arrayBuffer()));
    } catch (e) { res.writeHead(404); return res.end('introuvable'); }
  }
  const ext = path.extname(f).toLowerCase();
  res.writeHead(200, { 'content-type': MIME[ext] || 'application/octet-stream', 'cache-control': /index\.html|sw\.js/.test(f) ? 'no-cache' : 'public, max-age=3600' });
  fs.createReadStream(f).pipe(res);
}

/* ---------- page d'état (locale) ---------- */
const STATUS_HTML = `<!doctype html><html lang="fr"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>Kinovra — serveur PC</title>
<style>body{font:16px system-ui,sans-serif;background:#0b0e16;color:#e8ecf7;margin:0;padding:24px;max-width:860px;margin:auto}h1{margin:0 0 4px}small,.m{color:#8a93ab}
.c{background:#131826;border-radius:16px;padding:18px 20px;margin:14px 0}a{color:#7aa2ff}code{background:#0b0e16;padding:3px 7px;border-radius:6px;word-break:break-all}
button{background:#3b6cff;color:#fff;border:0;border-radius:10px;padding:9px 16px;font-size:15px;cursor:pointer;margin:4px 6px 4px 0}button.g{background:#222a40}button.r{background:#7d1d24}
.ok{color:#5ee08a}.wa{color:#ffb454}.row{display:flex;gap:18px;align-items:center;flex-wrap:wrap}#qr svg{width:150px;height:150px;background:#fff;padding:8px;border-radius:12px}pre{white-space:pre-wrap;color:#8a93ab;font-size:12px;max-height:160px;overflow:auto}</style>
<h1>📺 Kinovra — serveur PC sur ce PC</h1><small>Le serveur tourne tant que cette fenêtre (ou le programme) est ouvert.</small>
<div class="c"><b>Sur ce PC</b><p><a id="l1" href="/" target="_blank"></a></p><button onclick="location.href='/'">Ouvrir le lecteur</button></div>
<div class="c"><b>Casque Quest / téléphone / TV — lien HTTPS <span id="ts" class="wa"></span></b>
<div class="row"><div id="qr"></div><div><p><a id="l2" target="_blank"></a></p><button id="cp2" class="g">Copier le lien</button><button id="rt" class="g">Nouveau lien</button><p class="m">Le lien change à chaque démarrage du serveur. La VR demande ce lien en HTTPS.</p></div></div></div>
<div class="c"><b>Même Wi-Fi (TV, téléphone) — sans HTTPS (pas de VR)</b><p id="lan"></p></div>
<div class="c"><label><input type="checkbox" id="su"> Démarrer automatiquement avec Windows (en arrière-plan)</label><br><button class="r" id="q">Arrêter le serveur</button></div>
<div class="c m"><b>Journal</b><pre id="lg"></pre></div>
<script>
const $=s=>document.querySelector(s);let S;
async function load(){S=await (await fetch('/__api/state')).json();
$('#l1').textContent=S.local;
$('#l2').textContent=S.tunnel?S.tunnelLink:'(en cours…)';$('#l2').href=S.tunnelLink||'#';
$('#ts').textContent=S.tunnel?'✔ prêt':S.tunnelMsg;$('#ts').className=S.tunnel?'ok':'wa';
$('#lan').innerHTML=S.lan.map(x=>'<a href="'+x+'">'+x+'</a>').join('<br>')||'—';
$('#su').checked=S.startup;$('#lg').textContent=S.log.join('\\n');
if(S.tunnel&&$('#qr').dataset.u!==S.tunnelLink){$('#qr').dataset.u=S.tunnelLink;$('#qr').innerHTML=await (await fetch('/__api/qr?t='+encodeURIComponent(S.tunnelLink))).text();}}
$('#cp2').onclick=()=>navigator.clipboard.writeText(S.tunnelLink);
$('#rt').onclick=()=>fetch('/__api/tunnel',{method:'POST'});
$('#su').onchange=e=>fetch('/__api/startup',{method:'POST',body:JSON.stringify({on:e.target.checked})}).then(load);
$('#q').onclick=()=>{if(confirm('Arrêter le serveur ?'))fetch('/__api/quit',{method:'POST'}).then(()=>document.body.innerHTML='<h1>Serveur arrêté</h1>')};
load();setInterval(load,2500);
</script></html>`;

function api(req, res, u) {
  const json = o => { res.writeHead(200, { 'content-type': 'application/json' }); res.end(JSON.stringify(o)); };
  if (u.pathname === '/__api/state') {
    const local = 'http://127.0.0.1:' + state.port + '/';
    return json({ local, lan: lanIPs().map(i => 'http://' + i + ':' + state.port + '/?k=' + cfg.token), tunnel: state.tunnel, tunnelLink: state.tunnel ? state.tunnel + '/?k=' + cfg.token : '', tunnelMsg: state.tunnelMsg, startup: startupOn(), log: state.log, version: VERSION });
  }
  if (u.pathname === '/__api/qr') { const q = QR(0, 'M'); q.addData(u.searchParams.get('t') || ''); q.make(); res.writeHead(200, { 'content-type': 'image/svg+xml' }); return res.end(q.createSvgTag(4)); }
  if (u.pathname === '/__api/startup' && req.method === 'POST') { let b = ''; req.on('data', d => b += d); req.on('end', () => { try { setStartup(!!JSON.parse(b || '{}').on); } catch (e) {} json({ startup: startupOn() }); }); return; }
  if (u.pathname === '/__api/tunnel' && req.method === 'POST') { startTunnel(true); return json({ ok: 1 }); }
  if (u.pathname === '/__api/quit' && req.method === 'POST') { json({ ok: 1 }); setTimeout(() => process.exit(0), 200); return; }
  res.writeHead(404); res.end();
}

/* ---------- serveur ---------- */
const server = http.createServer((req, res) => {
  const u = new URL(req.url, 'http://x');
  try {
    if (u.searchParams.has('url') && u.searchParams.has('token')) return proxy(req, res, u);
    if (req.method === 'OPTIONS') return proxy(req, res, u);
    if (u.pathname === '/__iptvvr.json') {
      const ok = isLocal(req) || u.searchParams.get('k') === cfg.token;
      res.writeHead(ok ? 200 : 403, { 'content-type': 'application/json', 'cache-control': 'no-store' });
      return res.end(ok ? JSON.stringify({ proxy: originOf(req) + '/?token=' + cfg.token + '&url=', v: VERSION }) : '{}');
    }
    if (u.pathname === '/__status' || u.pathname.startsWith('/__api/')) {
      if (!isLocal(req)) { res.writeHead(403); return res.end('local seulement'); }
      if (u.pathname === '/__status') { res.writeHead(200, { 'content-type': 'text/html; charset=utf-8' }); return res.end(STATUS_HTML); }
      return api(req, res, u);
    }
    serveStatic(req, res, u).catch(() => { try { res.writeHead(500); res.end("erreur"); } catch (e2) {} });
  } catch (e) { try { res.writeHead(500); res.end('erreur'); } catch (e2) {} }
});

/* ---------- tunnel HTTPS (cloudflared) ---------- */
let tun = null;
function findCloudflared() { for (const f of [path.join(BASE, 'cloudflared.exe'), path.join(BASE, 'cloudflared')]) if (fs.existsSync(f)) return f; return ''; }
function startTunnel(force) {
  if (!cfg.tunnel) { state.tunnelMsg = 'désactivé'; return; }
  const bin = findCloudflared(); if (!bin) { state.tunnelMsg = 'cloudflared introuvable'; return; }
  if (tun) { try { tun.kill(); } catch (e) {} tun = null; }
  state.tunnel = ''; state.tunnelMsg = 'ouverture du lien…';
  try {
    tun = cp.spawn(bin, ['tunnel', '--url', 'http://localhost:' + state.port, '--no-autoupdate'], { windowsHide: true });
  } catch (e) { state.tunnelMsg = 'échec : ' + e.message; return; }
  const me = tun;
  const on = d => { const m = /https:\/\/[a-z0-9-]+\.trycloudflare\.com/.exec(String(d)); if (m && me === tun && !state.tunnel) { state.tunnel = m[0]; log('Lien HTTPS prêt : ' + m[0]); } };
  me.stdout.on('data', on); me.stderr.on('data', on);
  me.on('exit', c => { if (me !== tun) return; tun = null; state.tunnel = ''; state.tunnelMsg = 'interrompu, nouvelle tentative…'; log('Tunnel arrêté (' + c + ')'); setTimeout(() => startTunnel(), 5000); });
  me.on('error', e => { state.tunnelMsg = 'échec : ' + e.message; });
}

/* ---------- mise à jour de l'app depuis GitHub Pages ---------- */
async function updateApp() {
  fs.mkdirSync(APP, { recursive: true });
  let n = 0;
  for (const f of APP_FILES) {
    try {
      const r = await fetch(PAGES + f + '?t=' + Date.now(), { signal: AbortSignal.timeout(8000) });
      if (!r.ok) continue; const b = Buffer.from(await r.arrayBuffer()); if (!b.length) continue;
      fs.mkdirSync(path.dirname(path.join(APP, f)), { recursive: true }); fs.writeFileSync(path.join(APP, f), b); n++;
    } catch (e) {}
  }
  log(n ? 'Application mise à jour (' + n + ' fichiers)' : 'Application : version locale utilisée (pas de connexion à GitHub)');
}

function listen(p, tries, host) {
  host = host || '::'; // double pile IPv4+IPv6 : « localhost » et 127.0.0.1 tombent sur le même serveur, et un autre programme sur le port est détecté
  server.once('error', e => {
    if ((e.code === 'EAFNOSUPPORT' || e.code === 'EADDRNOTAVAIL') && host === '::') listen(p, tries, '0.0.0.0');
    else if (e.code === 'EADDRINUSE' && tries > 0) { log('Port ' + p + ' déjà utilisé par un autre programme, essai du ' + (p + 1)); listen(p + 1, tries - 1, host); }
    else { log('Impossible de démarrer : ' + e.message); process.exit(1); }
  });
  server.listen(p, host, () => {
    if (state.port) return; // une seule fois (relances sur un autre port/adresse)
    state.port = p; if (p !== cfg.port) { cfg.port = p; save(); }
    log('Serveur prêt : http://127.0.0.1:' + p + '/');
    startTunnel();
    if (!HIDDEN && process.platform === 'win32') cp.exec('start "" "http://127.0.0.1:' + p + (firstRun ? '/__status' : '/') + '"');
  });
}
(async () => {
  // Windows : pas de fenêtre noire. Le programme se relance en arrière-plan (caché) et la première instance se ferme.
  if (process.platform === 'win32' && !HIDDEN && !process.env.KINOVRA_CHILD) {
    try {
      const r = await fetch('http://127.0.0.1:' + cfg.port + '/__iptvvr.json', { signal: AbortSignal.timeout(1500) });
      if (r.ok) { cp.exec('start "" "http://127.0.0.1:' + cfg.port + '/__status"'); return setTimeout(() => process.exit(0), 500); }
    } catch (e) {}
    try {
      cp.spawn(process.execPath, [], { detached: true, stdio: 'ignore', windowsHide: true, env: Object.assign({}, process.env, { KINOVRA_CHILD: '1' }) }).unref();
      return setTimeout(() => process.exit(0), 300);
    } catch (e) {}
  }
  try { await updateApp(); } catch (e) {} listen(cfg.port, 10);
})();
