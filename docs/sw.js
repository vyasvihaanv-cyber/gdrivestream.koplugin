// Service Worker for GDriveStream Phone Player PWA
// Proxies ./gdrive-stream/<fileId> range requests directly to Google Drive API v3
// with OAuth Bearer tokens (and automatic token refresh) so <audio> streams smoothly
// on mobile browsers without downloading the full audiobook to phone storage.

const CACHE_SHELL = 'gds-shell-v1';
const CACHE_AUTH = 'gds-auth-v1';
const CREDS_KEY = '/_gds_creds';
const SHELL_URLS = ['./', './index.html', './manifest.json'];

let memCreds = null;

self.addEventListener('install', (event) => {
  self.skipWaiting();
  event.waitUntil(
    caches.open(CACHE_SHELL).then((cache) => cache.addAll(SHELL_URLS).catch(() => {}))
  );
});

self.addEventListener('activate', (event) => {
  event.waitUntil(self.clients.claim());
});

async function loadCreds() {
  if (memCreds) return memCreds;
  try {
    const cache = await caches.open(CACHE_AUTH);
    const res = await cache.match(CREDS_KEY);
    if (res) {
      memCreds = await res.json();
      return memCreds;
    }
  } catch (_) {}
  return null;
}

async function saveCreds(creds) {
  memCreds = creds || null;
  try {
    const cache = await caches.open(CACHE_AUTH);
    if (creds) {
      await cache.put(CREDS_KEY, new Response(JSON.stringify(creds), {
        headers: { 'Content-Type': 'application/json' },
      }));
    } else {
      await cache.delete(CREDS_KEY);
    }
  } catch (_) {}
}

self.addEventListener('message', (event) => {
  const data = event.data || {};
  if (data.type === 'SET_CREDS') {
    event.waitUntil(saveCreds(data.creds));
  }
});

async function getValidAccessToken(creds, forceRefresh) {
  const now = Math.floor(Date.now() / 1000);
  if (!forceRefresh && creds.access_token && (!creds.token_expires_at || now < creds.token_expires_at - 30)) {
    return creds.access_token;
  }
  if (!creds.client_id || !creds.refresh_token) {
    return creds.access_token || null;
  }
  let resp;
  if (creds.token_proxy_url) {
    resp = await fetch(creds.token_proxy_url, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ action: 'refresh', refresh_token: creds.refresh_token, client_id: creds.client_id }),
    });
  } else {
    const params = new URLSearchParams({
      client_id: creds.client_id,
      refresh_token: creds.refresh_token,
      grant_type: 'refresh_token',
    });
    if (creds.client_secret) params.set('client_secret', creds.client_secret);
    resp = await fetch('https://oauth2.googleapis.com/token', {
      method: 'POST',
      headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
      body: params.toString(),
    });
  }
  if (!resp.ok) {
    throw new Error('OAuth refresh failed (' + resp.status + ')');
  }
  const tok = await resp.json();
  creds.access_token = tok.access_token;
  creds.token_expires_at = now + Math.max(60, (Number(tok.expires_in) || 3600) - 60);
  await saveCreds(creds);
  try {
    const clients = await self.clients.matchAll({ includeUncontrolled: true });
    for (const c of clients) {
      c.postMessage({ type: 'TOKEN_REFRESHED', access_token: creds.access_token, token_expires_at: creds.token_expires_at });
    }
  } catch (_) {}
  return creds.access_token;
}

async function handleDriveStream(request, fileId) {
  const creds = await loadCreds();
  if (!creds) {
    return new Response('Phone player not paired yet.', { status: 401 });
  }
  const rangeHdr = request.headers.get('Range');

  if (creds.auth_mode === 'api_key') {
    const url = 'https://www.googleapis.com/drive/v3/files/' + encodeURIComponent(fileId)
      + '?alt=media&supportsAllDrives=true&key=' + encodeURIComponent(creds.api_key || '');
    const hdrs = new Headers();
    if (rangeHdr) hdrs.set('Range', rangeHdr);
    return fetch(url, { headers: hdrs, mode: 'cors' });
  }

  const doFetch = async (forceRefresh) => {
    const token = await getValidAccessToken(creds, forceRefresh);
    if (!token) throw new Error('Missing OAuth access token');
    const hdrs = new Headers({ Authorization: 'Bearer ' + token });
    if (rangeHdr) hdrs.set('Range', rangeHdr);
    const url = 'https://www.googleapis.com/drive/v3/files/' + encodeURIComponent(fileId) + '?alt=media&supportsAllDrives=true';
    return fetch(url, { headers: hdrs, mode: 'cors' });
  };

  let upstream = await doFetch(false);
  if (upstream.status === 401 && creds.refresh_token) {
    upstream = await doFetch(true);
  }

  const respHeaders = new Headers();
  for (const h of ['Content-Type', 'Content-Length', 'Content-Range', 'Accept-Ranges', 'ETag']) {
    const val = upstream.headers.get(h);
    if (val) respHeaders.set(h, val);
  }
  if (!respHeaders.has('Accept-Ranges')) respHeaders.set('Accept-Ranges', 'bytes');
  respHeaders.set('Cache-Control', 'no-store');

  return new Response(upstream.body, {
    status: upstream.status,
    statusText: upstream.statusText,
    headers: respHeaders,
  });
}

self.addEventListener('fetch', (event) => {
  const url = new URL(event.request.url);
  if (url.origin !== self.location.origin) return;

  const streamMatch = url.pathname.match(/\/gdrive-stream\/([^/]+)/);
  if (streamMatch) {
    event.respondWith(handleDriveStream(event.request, decodeURIComponent(streamMatch[1])));
    return;
  }

  if (url.pathname.endsWith('/_gds_creds')) return;

  if (event.request.method === 'GET') {
    event.respondWith(
      fetch(event.request)
        .then((res) => {
          if (res && res.ok && (url.pathname.endsWith('/') || url.pathname.endsWith('.html') || url.pathname.endsWith('.json'))) {
            const clone = res.clone();
            caches.open(CACHE_SHELL).then((c) => c.put(event.request, clone)).catch(() => {});
          }
          return res;
        })
        .catch(() => caches.match(event.request))
    );
  }
});
