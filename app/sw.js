const C = 'iptvvr-v102';
const SHELL = ['./', 'index.html', 'manifest.webmanifest', 'manifest-meta.webmanifest', 'icon-192.png', 'icon-512.png', 'icon-maskable-512.png', 'logo.webp', 'logo-vr.webp', 'lib/hls.min.js', 'lib/three.min.js', 'lib/mpegts.js', 'lib/qrcode.js', 'lib/jsqr.js'];

self.addEventListener('install', e => {
  e.waitUntil(caches.open(C).then(c => c.addAll(SHELL)));
  self.skipWaiting();
});

self.addEventListener('activate', e => {
  e.waitUntil(
    caches.keys().then(keys => Promise.all(keys.filter(k => k !== C).map(k => caches.delete(k))))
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
  if (same) {
    e.respondWith(fetch(req).then(store).catch(() => caches.match(req)));
  } else {
    e.respondWith(caches.match(req).then(hit => hit || fetch(req).then(store)));
  }
});
