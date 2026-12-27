self.addEventListener('install', () => self.skipWaiting());
self.addEventListener('activate', (e) => e.waitUntil(self.clients.claim()));
self.addEventListener('fetch', (e) => {
  if (new URL(e.request.url).pathname === '/sw-test') e.respondWith(new Response('do-service-worker', { headers: { 'content-type': 'text/plain' } }));
});
