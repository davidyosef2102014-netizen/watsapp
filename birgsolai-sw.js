/* BIRGSOL AI service worker — network-first, cache fallback (עובד גם בלי אינטרנט) */

const CACHE = 'birgsol-ai-v290';

const ASSETS = ['./birgsolai.html', './birgsol-icon-192.png', './birgsol-icon-512.png'];

self.addEventListener('install', e => {
    e.waitUntil(caches.open(CACHE).then(c => c.addAll(ASSETS)).then(() => self.skipWaiting()));
});

self.addEventListener('activate', e => {
    e.waitUntil(
        caches.keys()
            .then(keys => Promise.all(keys.filter(k => k !== CACHE).map(k => caches.delete(k))))
            .then(() => self.clients.claim())
    );
});

self.addEventListener('fetch', e => {
    const url = new URL(e.request.url);
    // רק קבצים מהאתר שלנו — קריאות API עוברות ישירות לרשת
    if (e.request.method !== 'GET' || url.origin !== self.location.origin) return;
    // ה-HTML הראשי — תמיד טרי (עוקף את מטמון ה-HTTP של GitHub Pages בן 10 הדקות), כדי שעדכונים יעלו מיד
    const _isDoc = e.request.mode === 'navigate' || /birgsolai\.html$|\/$/.test(url.pathname);
    e.respondWith(
        fetch(e.request, _isDoc ? { cache: 'no-store' } : {}).then(res => {
            if (res.status === 200) {
                const copy = res.clone();
                caches.open(CACHE).then(c => c.put(e.request, copy));
            }
            return res;
        }).catch(() => caches.match(e.request, { ignoreSearch: true }))
    );
});

// 🐶 Opes — התראות דחיפה גם כשהאפליקציה סגורה
self.addEventListener('push', e => {
    let d = {}; try { d = e.data.json(); } catch (x) {}
    e.waitUntil(Promise.all([
        self.registration.showNotification(d.title || 'Opis', { body: d.body || '', icon: './opes-idle.jpg', badge: './birgsol-icon-192.png' }),
        self.clients.matchAll({ type: 'window', includeUncontrolled: true }).then(cs => cs.forEach(c => c.postMessage('opes-push')))
    ]));
});
self.addEventListener('notificationclick', e => {
    e.notification.close();
    e.waitUntil(self.clients.matchAll({ type: 'window', includeUncontrolled: true }).then(cs => {
        const c = cs.find(x => /birgsolai\.html/.test(x.url));
        return c ? c.focus().then(() => c.postMessage('opes-open')) : self.clients.openWindow('./birgsolai.html#opes');
    }));
});
