// Service Worker for GDriveStream Phone Player PWA
// Proxies ./gdrive-stream/<fileId> range requests directly to Google Drive API v3
// with OAuth Bearer tokens (and automatic token refresh) so <audio> streams smoothly
// on mobile browsers without downloading the full audiobook to phone storage.

const CACHE_SHELL = 'gds-shell-v4';
const CACHE_AUTH = 'gds-auth-v1';
const CACHE_OFFLINE = 'gds-offline-audio-v1';
const CREDS_KEY = '/_gds_creds';
const OFFLINE_PREFIX = '/_gds_offline/';
const SHELL_URLS = ['./', './index.html', './manifest.json', './privacy.html', './icons/icon-192.png', './icons/icon-512.png'];

let memCreds = null;

self.addEventListener('install', (event) => {
  self.skipWaiting();
  event.waitUntil(
    caches.open(CACHE_SHELL).then((cache) => cache.addAll(SHELL_URLS).catch(() => {}))
  );
});

self.addEventListener('activate', (event) => {
  event.waitUntil(
    caches.keys().then((names) =>
      Promise.all(
        names
          .filter((n) => n !== CACHE_SHELL && n !== CACHE_AUTH && n !== CACHE_OFFLINE)
          .map((n) => caches.delete(n).catch(() => {}))
      )
    ).then(() => self.clients.claim())
  );
});

function offlineCacheKey(fileId) {
  return OFFLINE_PREFIX + encodeURIComponent(String(fileId || ''));
}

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

function replyPort(event, payload) {
  try {
    if (event.ports && event.ports[0]) event.ports[0].postMessage(payload);
  } catch (_) {}
}

async function listOfflineTracks() {
  const cache = await caches.open(CACHE_OFFLINE);
  const reqs = await cache.keys();
  const ids = [];
  const items = [];
  let totalBytes = 0;
  for (const req of reqs) {
    const u = new URL(req.url);
    const idx = u.pathname.indexOf(OFFLINE_PREFIX);
    if (idx === -1) continue;
    const id = decodeURIComponent(u.pathname.slice(idx + OFFLINE_PREFIX.length));
    const resp = await cache.match(req);
    const bytes = Number((resp && resp.headers.get('Content-Length')) || 0) || 0;
    totalBytes += bytes;
    ids.push(id);
    items.push({ id, bytes });
  }
  return { ok: true, ids, items, totalBytes };
}

self.addEventListener('message', (event) => {
  const data = event.data || {};
  if (data.type === 'SET_CREDS') {
    event.waitUntil(saveCreds(data.creds));
    return;
  }
  if (data.type === 'CACHE_OFFLINE_TRACK') {
    event.waitUntil((async () => {
      try {
        const res = await cacheOfflineTrack(data);
        replyPort(event, Object.assign({ ok: true }, res));
      } catch (err) {
        replyPort(event, { ok: false, fileId: data.fileId, error: String((err && err.message) || err) });
      }
    })());
    return;
  }
  if (data.type === 'REMOVE_OFFLINE_TRACK') {
    event.waitUntil((async () => {
      try {
        const cache = await caches.open(CACHE_OFFLINE);
        await cache.delete(offlineCacheKey(data.fileId));
        replyPort(event, { ok: true, fileId: data.fileId });
      } catch (err) {
        replyPort(event, { ok: false, error: String((err && err.message) || err) });
      }
    })());
    return;
  }
  if (data.type === 'LIST_OFFLINE_TRACKS') {
    event.waitUntil((async () => {
      try {
        replyPort(event, await listOfflineTracks());
      } catch (err) {
        replyPort(event, { ok: false, ids: [], items: [], totalBytes: 0, error: String((err && err.message) || err) });
      }
    })());
    return;
  }
  if (data.type === 'CLEAR_OFFLINE_AUDIO') {
    event.waitUntil((async () => {
      try {
        await caches.delete(CACHE_OFFLINE);
        replyPort(event, { ok: true });
      } catch (err) {
        replyPort(event, { ok: false, error: String((err && err.message) || err) });
      }
    })());
  }
});

function normalizeProvider(p) {
  const s = String(p || 'gdrive').trim().toLowerCase();
  if (s === 'dropbox' || s === 'dbx') return 'dropbox';
  if (s === 'onedrive' || s === 'msgraph' || s === 'microsoft') return 'onedrive';
  if (s === 'webdav' || s === 'nextcloud' || s === 'dav') return 'webdav';
  return 'gdrive';
}

function tokenEndpoint(provider) {
  if (provider === 'dropbox') return 'https://api.dropboxapi.com/oauth2/token';
  if (provider === 'onedrive') return 'https://login.microsoftonline.com/common/oauth2/v2.0/token';
  return 'https://oauth2.googleapis.com/token';
}

function webdavFileUrl(baseUrl, relPath) {
  const base = String(baseUrl || '').trim().replace(/\/+$/, '');
  const u = new URL(base);
  const basePath = (u.pathname || '').replace(/\/+$/, '');
  const rel = (!relPath || relPath === '/' || relPath === 'root') ? '' : (relPath.startsWith('/') ? relPath : '/' + relPath);
  const full = (basePath + rel) || '/';
  const encoded = full.split('/').map((seg, i) => (i === 0 ? '' : encodeURIComponent(seg))).join('/');
  return u.origin + (encoded || '/');
}

async function getValidAccessToken(creds, forceRefresh) {
  const provider = normalizeProvider(creds.provider);
  if (provider === 'webdav' || creds.auth_mode === 'webdav' || creds.auth_mode === 'api_key') {
    return null;
  }
  const now = Math.floor(Date.now() / 1000);
  if (!forceRefresh && creds.access_token && (!creds.token_expires_at || now < creds.token_expires_at - 30)) {
    return creds.access_token;
  }
  if (!creds.client_id || !creds.refresh_token) {
    return creds.access_token || null;
  }
  let resp;
  if (provider === 'gdrive' && creds.token_proxy_url) {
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
    if (creds.client_secret && provider !== 'onedrive') params.set('client_secret', creds.client_secret);
    resp = await fetch(tokenEndpoint(provider), {
      method: 'POST',
      headers: { 'Content-Type': 'application/x-www-form-urlencoded', Accept: 'application/json' },
      body: params.toString(),
    });
  }
  if (!resp.ok) {
    throw new Error('OAuth refresh failed (' + resp.status + ')');
  }
  const tok = await resp.json();
  creds.access_token = tok.access_token;
  if (tok.refresh_token) creds.refresh_token = tok.refresh_token;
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

async function fetchUpstreamTrack(fileId, rangeHdr, overrideCreds) {
  const creds = overrideCreds || (await loadCreds());
  if (!creds) {
    return new Response('Phone player not paired yet.', { status: 401 });
  }
  const provider = normalizeProvider(creds.provider);

  if (provider === 'webdav' || creds.auth_mode === 'webdav') {
    const url = webdavFileUrl(creds.webdav_url, fileId);
    const hdrs = new Headers();
    if (creds.webdav_username) {
      hdrs.set('Authorization', 'Basic ' + btoa(unescape(encodeURIComponent((creds.webdav_username || '') + ':' + (creds.webdav_password || '')))));
    }
    if (rangeHdr) hdrs.set('Range', rangeHdr);
    return fetch(url, { headers: hdrs, mode: 'cors' });
  }

  if (provider === 'gdrive' && creds.auth_mode === 'api_key') {
    const url = 'https://www.googleapis.com/drive/v3/files/' + encodeURIComponent(fileId)
      + '?alt=media&supportsAllDrives=true&key=' + encodeURIComponent(creds.api_key || '');
    const hdrs = new Headers();
    if (rangeHdr) hdrs.set('Range', rangeHdr);
    return fetch(url, { headers: hdrs, mode: 'cors' });
  }

  const doFetch = async (forceRefresh) => {
    const token = await getValidAccessToken(creds, forceRefresh);
    if (!token) throw new Error('Missing OAuth access token');
    if (provider === 'dropbox') {
      const linkResp = await fetch('https://api.dropboxapi.com/2/files/get_temporary_link', {
        method: 'POST',
        headers: { Authorization: 'Bearer ' + token, 'Content-Type': 'application/json' },
        body: JSON.stringify({ path: fileId }),
      });
      if (linkResp.status === 401) return linkResp;
      const linkJson = await linkResp.json();
      if (!linkResp.ok || !linkJson.link) {
        return new Response('Dropbox link error', { status: linkResp.status || 502 });
      }
      const hdrs = new Headers();
      if (rangeHdr) hdrs.set('Range', rangeHdr);
      return fetch(linkJson.link, { headers: hdrs, mode: 'cors' });
    }
    if (provider === 'onedrive') {
      const metaResp = await fetch('https://graph.microsoft.com/v1.0/me/drive/items/' + encodeURIComponent(fileId) + '?$select=@microsoft.graph.downloadUrl,file', {
        headers: { Authorization: 'Bearer ' + token, Accept: 'application/json' },
      });
      if (metaResp.status === 401) return metaResp;
      const metaJson = await metaResp.json();
      const dlUrl = metaJson && metaJson['@microsoft.graph.downloadUrl'];
      if (dlUrl) {
        const hdrs = new Headers();
        if (rangeHdr) hdrs.set('Range', rangeHdr);
        return fetch(dlUrl, { headers: hdrs, mode: 'cors' });
      }
      const hdrs = new Headers({ Authorization: 'Bearer ' + token });
      if (rangeHdr) hdrs.set('Range', rangeHdr);
      return fetch('https://graph.microsoft.com/v1.0/me/drive/items/' + encodeURIComponent(fileId) + '/content', { headers: hdrs, mode: 'cors' });
    }
    const hdrs = new Headers({ Authorization: 'Bearer ' + token });
    if (rangeHdr) hdrs.set('Range', rangeHdr);
    const url = 'https://www.googleapis.com/drive/v3/files/' + encodeURIComponent(fileId) + '?alt=media&supportsAllDrives=true';
    return fetch(url, { headers: hdrs, mode: 'cors' });
  };

  let upstream = await doFetch(false);
  if (upstream.status === 401 && creds.refresh_token) {
    upstream = await doFetch(true);
  }
  return upstream;
}

async function cacheOfflineTrack(data) {
  const fileId = data && data.fileId;
  if (!fileId) throw new Error('Missing fileId');
  const upstream = data.directUrl
    ? await fetch(data.directUrl)
    : await fetchUpstreamTrack(fileId, null, data.creds || null);
  if (!upstream || !upstream.ok) {
    throw new Error('HTTP ' + (upstream ? upstream.status : 'error') + ' downloading track');
  }
  const blob = await upstream.blob();
  const contentType = data.mimeType || upstream.headers.get('Content-Type') || 'audio/mpeg';
  const cache = await caches.open(CACHE_OFFLINE);
  await cache.put(offlineCacheKey(fileId), new Response(blob, {
    status: 200,
    headers: {
      'Content-Type': contentType,
      'Content-Length': String(blob.size),
      'Accept-Ranges': 'bytes',
    },
  }));
  return { fileId, bytes: blob.size };
}

async function serveOfflineSlice(cached, rangeHdr) {
  const blob = await cached.blob();
  const total = blob.size;
  const contentType = cached.headers.get('Content-Type') || 'audio/mpeg';
  if (!rangeHdr) {
    return new Response(blob, {
      status: 200,
      statusText: 'OK',
      headers: {
        'Content-Type': contentType,
        'Content-Length': String(total),
        'Accept-Ranges': 'bytes',
        'X-Gds-Offline': '1',
      },
    });
  }
  const m = String(rangeHdr).match(/^bytes=(\d*)-(\d*)$/i);
  if (!m) {
    return new Response('Invalid Range', { status: 416, headers: { 'Content-Range': 'bytes */' + total } });
  }
  let start = 0;
  let end = total - 1;
  if (m[1] === '' && m[2] !== '') {
    const suffix = Number(m[2]) || 0;
    start = Math.max(0, total - suffix);
  } else {
    start = Number(m[1]) || 0;
    if (m[2] !== '') end = Math.min(total - 1, Number(m[2]));
  }
  if (total === 0 || start >= total || start > end || start < 0) {
    return new Response('Range Not Satisfiable', {
      status: 416,
      headers: { 'Content-Range': 'bytes */' + total },
    });
  }
  const chunk = blob.slice(start, end + 1, contentType);
  return new Response(chunk, {
    status: 206,
    statusText: 'Partial Content',
    headers: {
      'Content-Type': contentType,
      'Content-Length': String(end - start + 1),
      'Content-Range': 'bytes ' + start + '-' + end + '/' + total,
      'Accept-Ranges': 'bytes',
      'X-Gds-Offline': '1',
    },
  });
}

async function handleDriveStream(request, fileId) {
  const rangeHdr = request.headers.get('Range');
  try {
    const offCache = await caches.open(CACHE_OFFLINE);
    const cached = await offCache.match(offlineCacheKey(fileId));
    if (cached) {
      return serveOfflineSlice(cached, rangeHdr);
    }
  } catch (_) {}

  const upstream = await fetchUpstreamTrack(fileId, rangeHdr, null);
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
