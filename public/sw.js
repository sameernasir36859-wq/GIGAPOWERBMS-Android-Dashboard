// GIGAPOWERBMS static-shell & Web Push service worker.
// Never caches Firebase RTDB, Firestore, Auth, or API endpoints so battery telemetry stays live.
const CACHE_NAME = 'gigapowerbms-static-v2';
const STATIC_ASSETS = [
  '/manifest.webmanifest',
  '/icon.svg',
  '/favicon.ico',
  '/favicon-16x16.png',
  '/favicon-32x32.png',
  '/apple-touch-icon.png',
  '/pwa-192x192.png',
  '/pwa-512x512.png',
];

self.addEventListener('install', (event) => {
  event.waitUntil(
    caches.open(CACHE_NAME).then((cache) => cache.addAll(STATIC_ASSETS)).catch(() => undefined)
  );
  self.skipWaiting();
});

self.addEventListener('activate', (event) => {
  event.waitUntil(
    caches
      .keys()
      .then((keys) =>
        Promise.all(keys.filter((k) => k !== CACHE_NAME).map((k) => caches.delete(k)))
      )
  );
  self.clients.claim();
});

self.addEventListener('fetch', (event) => {
  const req = event.request;
  if (req.method !== 'GET') return;

  const url = new URL(req.url);
  if (url.origin !== self.location.origin) return;
  if (url.pathname.startsWith('/api/')) return;

  if (STATIC_ASSETS.includes(url.pathname)) {
    event.respondWith(
      caches.match(req).then(
        (cached) =>
          cached ||
          fetch(req).then((res) => {
            if (res.ok) {
              const copy = res.clone();
              caches.open(CACHE_NAME).then((cache) => cache.put(req, copy));
            }
            return res;
          })
      )
    );
    return;
  }

  if (req.mode === 'navigate') {
    event.respondWith(
      fetch(req).catch(() => caches.match('/') || new Response('Offline', { status: 503 }))
    );
  }
});

// Handle background FCM / Web Push notifications even when dashboard tabs are closed and phone is locked.
self.addEventListener('push', (event) => {
  let payload = {};
  if (event.data) {
    try {
      payload = event.data.json();
    } catch {
      payload = { notification: { title: 'GIGAPOWERBMS — Low Battery Alert', body: event.data.text() } };
    }
  }

  const notification = payload.notification || {};
  const data = payload.data || {};
  const deviceId = typeof data.deviceId === 'string' && data.deviceId ? data.deviceId : 'battery';
  const soundEnabled = data.soundEnabled !== 'false';
  const vibrationEnabled = data.vibrationEnabled !== 'false';

  const title = notification.title || data.title || 'GIGAPOWERBMS — Low Battery Alert';
  const body =
    notification.body ||
    data.body ||
    (data.socPercent
      ? `Battery SOC dropped to ${data.socPercent}% (threshold ${data.thresholdSoc || '60'}%).`
      : 'Battery state of charge dropped to or below the configured low-battery threshold.');

  const options = {
    body,
    icon: notification.icon || '/pwa-192x192.png',
    badge: notification.badge || '/pwa-192x192.png',
    tag: notification.tag || `gigapowerbms-low-battery-${deviceId}`,
    renotify: true,
    requireInteraction: true,
    silent: !soundEnabled,
    data: {
      url: (payload.fcmOptions && payload.fcmOptions.link) || data.url || '/',
      deviceId,
      eventId: data.eventId || '',
      socPercent: data.socPercent || '',
    },
  };

  if (vibrationEnabled) {
    options.vibrate = [300, 150, 300, 150, 500];
  }

  event.waitUntil(self.registration.showNotification(title, options));
});

self.addEventListener('notificationclick', (event) => {
  event.notification.close();
  const targetUrl =
    (event.notification.data && event.notification.data.url) || '/';

  event.waitUntil(
    self.clients.matchAll({ type: 'window', includeUncontrolled: true }).then((clientList) => {
      for (const client of clientList) {
        if ('focus' in client) {
          return client.focus();
        }
      }
      if (self.clients.openWindow) {
        return self.clients.openWindow(targetUrl);
      }
      return undefined;
    })
  );
});
