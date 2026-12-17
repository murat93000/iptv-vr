const C = 'iptvvr-v128', LIB = 'iptvvr-lib';
const SHELL = ['./', 'index.html', 'manifest.webmanifest', 'manifest-meta.webmanifest', 'icon-192.png', 'icon-512.png', 'icon-maskable-512.png', 'logo.webp', 'logo-vr.webp', 'lib/hls.min.js', 'lib/three.min.js', 'lib/mpegts.js', 'lib/qrcode.js', 'lib/jsqr.js'];

self.addEventListener('install', e => {
  e.waitUntil(caches.open(C).then(c => c.addAll(SHELL)));
  self.skipWaiting();
});

self.addEventListener('activate', e => {
  e.waitUntil(
    caches.keys().then(keys => Promise.all(keys.filter(k => k !== C && k !== LIB).map(k => caches.delete(k))))
  );
  self.clients.claim();
});

// L'app (même origine) : réseau d'abord, cache en secours hors ligne -> toujours la dernière version.
// Bibliothèques cdnjs : cache d'abord. Les flux vidéo ne passent jamais par ici.
self.addEventListener('fetch', e => {
  const req = e.request;
  if (req.method !== 'GET') return;
  const u = new URL(req.url);
  if (u.pathname.endsWith('/__p')) return;
  if (u.pathname.includes('/models/')) return; // gros modèles : cache HTTP du navigateur, pas ce cache
  const same = u.origin === location.origin;
  if (!(same || (u.hostname === 'cdnjs.cloudflare.com' || u.hostname === 'cdn.jsdelivr.net'))) return;
  const store = res => { if (res && res.ok) { const copy = res.clone(); caches.open(C).then(c => c.put(req, copy)); } return res; };
  if (same && /\/lib\//.test(u.pathname)) {
    // bibliothèques lourdes (three, hls, jsqr…) : servies depuis le cache tout de suite, mises à jour en arrière-plan
    e.respondWith(caches.open(LIB).then(c => c.match(req).then(hit => {
      const net = fetch(req).then(res => { if (res && res.ok) c.put(req, res.clone()); return res; }).catch(() => hit);
      if (hit) { e.waitUntil(net); return hit; }
      return net;
    })));
  } else if (same) {
    // page et fichiers de l'appli : réseau d'abord, mais pas plus de 4 s d'attente si une copie existe (démarrage rapide)
    e.respondWith(caches.match(req).then(hit => {
      const net = fetch(req).then(store).catch(() => hit);
      if (!hit) return net;
      e.waitUntil(net);
      return Promise.race([net, new Promise(r => setTimeout(() => r(hit), 4000))]);
    }));
  } else {
    e.respondWith(caches.match(req).then(hit => hit || fetch(req).then(store)));
  }
});
