// Minimal service worker: makes the app installable. No offline caching yet (deliberate, M1).
self.addEventListener("install", () => self.skipWaiting());
self.addEventListener("activate", (e) => e.waitUntil(self.clients.claim()));
self.addEventListener("fetch", () => {});
