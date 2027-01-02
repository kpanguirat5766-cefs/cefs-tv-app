// Application installée : la page est toujours prise en ligne si possible (dernière version),
// sinon la dernière copie enregistrée est affichée.
const CACHE = "apotre-v1";
self.addEventListener("install", e => {
  e.waitUntil(caches.open(CACHE).then(c => c.addAll(["./", "index.html", "apotre.jpg", "icone.png", "icone-192.png"])).then(() => self.skipWaiting()));
});
self.addEventListener("activate", e => {
  e.waitUntil(caches.keys().then(k => Promise.all(k.filter(x => x !== CACHE).map(x => caches.delete(x)))).then(() => self.clients.claim()));
});
self.addEventListener("fetch", e => {
  const r = e.request;
  if (r.method !== "GET" || new URL(r.url).origin !== location.origin) return;
  if (new URL(r.url).pathname.endsWith(".apk")) return; // toujours la dernière version
  if (r.mode === "navigate" || r.destination === "document") {
    e.respondWith(fetch(r, { cache: "no-store" }).then(res => {
      if (!r.url.includes("confidentialite")) { const copy = res.clone(); caches.open(CACHE).then(c => c.put("./", copy)); } return res;
    }).catch(() => caches.match("./")));
    return;
  }
  e.respondWith(caches.match(r).then(hit => hit || fetch(r).then(res => {
    if (res.ok) { const copy = res.clone(); caches.open(CACHE).then(c => c.put(r, copy)); }
    return res;
  })));
});
