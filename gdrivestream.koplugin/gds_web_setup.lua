-- Ephemeral Wi-Fi Setup Portal for Google Drive Stream (gdrivestream.koplugin).
-- Lets the user configure OAuth (including browser-based Google sign-in with NO Python
-- needed), API Key, or a Google Drive Folder URL from a phone or PC browser on the same
-- Wi-Fi — zero typing on the Kindle e-ink keyboard.
-- Automatically shuts down as soon as credentials are saved or the dialog is closed.

local ButtonDialog = require("ui/widget/buttondialog")
local InfoMessage = require("ui/widget/infomessage")
local UIManager = require("ui/uimanager")
local logger = require("logger")
local _ = require("gettext")

local ok_socket, socket = pcall(require, "socket")
local ok_qr, QRMessage = pcall(require, "ui/widget/qrmessage")
local ok_json, json = pcall(require, "rapidjson")
if not ok_json then
    ok_json, json = pcall(require, "json")
end

local Config = require("gds_config")
local DriveAPI = require("gds_api")

local WebSetup = {}

local PORT_START = 8765
local PORT_END = 8775

local function urlDecode(s)
    if type(s) ~= "string" then
        return ""
    end
    s = s:gsub("+", " ")
    s = s:gsub("%%(%x%x)", function(hex)
        return string.char(tonumber(hex, 16))
    end)
    return s
end

local function parseFormUrlEncoded(body)
    local out = {}
    if type(body) ~= "string" then
        return out
    end
    for pair in body:gmatch("[^&]+") do
        local k, v = pair:match("^([^=]+)=?(.*)$")
        if k then
            out[urlDecode(k)] = urlDecode(v or "")
        end
    end
    return out
end

local function htmlEscape(s)
    return tostring(s or "")
        :gsub("&", "&amp;")
        :gsub("<", "&lt;")
        :gsub(">", "&gt;")
        :gsub('"', "&quot;")
end

local function isUsableLanIp(ip)
    return type(ip) == "string"
        and ip:match("^%d+%.%d+%.%d+%.%d+$") ~= nil
        and ip ~= "0.0.0.0"
        and not ip:match("^127%.")
        and not ip:match("^169%.254%.")
end

function WebSetup.detectLanIp()
    if ok_socket and socket and (socket.udp4 or socket.udp) then
        for _, host in ipairs({ "1.1.1.1", "8.8.8.8" }) do
            local ok, ip = pcall(function()
                local udp = socket.udp4 and socket.udp4() or socket.udp()
                udp:settimeout(0)
                udp:setpeername(host, 80)
                local local_ip = udp:getsockname()
                udp:close()
                return local_ip
            end)
            if ok and isUsableLanIp(ip) then
                return ip
            end
        end
    end

    local p = io.popen("PATH=\"$PATH:/sbin:/usr/sbin\"; ip route get 1.1.1.1 2>/dev/null; ip -4 addr show 2>/dev/null; ifconfig -a 2>/dev/null || ifconfig 2>/dev/null", "r")
    if p then
        local out = p:read("*a") or ""
        p:close()
        local src = out:match("src%s+(%d+%.%d+%.%d+%.%d+)")
        if isUsableLanIp(src) then
            return src
        end
        for ip in out:gmatch("inet%s+addr:(%d+%.%d+%.%d+%.%d+)") do
            if isUsableLanIp(ip) then
                return ip
            end
        end
        for ip in out:gmatch("inet%s+(%d+%.%d+%.%d+%.%d+)") do
            if isUsableLanIp(ip) then
                return ip
            end
        end
    end
    return "127.0.0.1"
end

function WebSetup.openKindleFirewall(port, exec_fn)
    local p = math.floor(tonumber(port) or 0)
    if p <= 0 then
        return false
    end
    local ok_dev, Device = pcall(require, "device")
    if not (ok_dev and Device and Device.isKindle and Device:isKindle()) then
        return false
    end
    exec_fn = exec_fn or os.execute
    -- Kindle firmware defaults iptables INPUT policy to DROP, blocking incoming LAN TCP.
    -- Delete first so repeated opens never leave duplicate rules, then insert at top of INPUT.
    exec_fn(string.format(
        "PATH=\"$PATH:/sbin:/usr/sbin\" sh -c 'iptables -D INPUT -p tcp --dport %d -j ACCEPT 2>/dev/null; iptables -I INPUT 1 -p tcp --dport %d -j ACCEPT 2>/dev/null'",
        p, p
    ))
    return true
end

function WebSetup.closeKindleFirewall(port, exec_fn)
    local p = math.floor(tonumber(port) or 0)
    if p <= 0 then
        return false
    end
    local ok_dev, Device = pcall(require, "device")
    if not (ok_dev and Device and Device.isKindle and Device:isKindle()) then
        return false
    end
    exec_fn = exec_fn or os.execute
    exec_fn(string.format(
        "PATH=\"$PATH:/sbin:/usr/sbin\" iptables -D INPUT -p tcp --dport %d -j ACCEPT 2>/dev/null",
        p
    ))
    return true
end

function WebSetup.generatePin()
    math.randomseed(os.time() + math.floor((os.clock() or 0) * 10000))
    return string.format("%06d", math.random(100000, 999999))
end

function WebSetup:new(config, on_saved, opts)
    opts = opts or {}
    local o = {
        config = config,
        api = opts.api,
        on_saved = on_saved,
        server = nil,
        port = nil,
        pin = WebSetup.generatePin(),
        dialog = nil,
        qr_dialog = nil,
        running = false,
        poll_fn = nil,
    }
    setmetatable(o, self)
    self.__index = self
    return o
end

function WebSetup:_getApi()
    if not self.api then
        self.api = DriveAPI:new(self.config)
    end
    return self.api
end

function WebSetup:_renderHtml(status_msg, is_error)
    local provider = self.config.getProvider and self.config:getProvider() or Config.PROVIDERS.GDRIVE
    local mode = self.config:get("auth_mode") or "oauth"
    local root_id = self.config:get("root_folder_id") or ""
    local cid = self.config:get("client_id") or ""
    local api_key = self.config:get("api_key") or ""
    local wd_url = self.config:get("webdav_url") or ""
    local wd_user = self.config:get("webdav_username") or ""
    local max_ram = self.config:get("max_ram_mb") or 24
    local pin_esc = htmlEscape(self.pin)

    local banner = ""
    if status_msg and status_msg ~= "" then
        local cls = is_error and "err" or "ok"
        banner = '<div class="banner ' .. cls .. '">' .. htmlEscape(status_msg) .. "</div>"
    end

    return [[<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>Google Drive Stream for KOReader · Cloud Setup</title>
<style>
body{font-family:-apple-system,BlinkMacSystemFont,Segoe UI,Roboto,sans-serif;max-width:600px;margin:24px auto;padding:0 16px;background:#f8f8f6;color:#1a1a1a;line-height:1.45}
h1{font-size:1.35rem;margin:0 0 6px}
.sub{color:#555;font-size:.9rem;margin-bottom:18px}
.card{background:#fff;border:1px solid #ddd;border-radius:10px;padding:16px;margin-bottom:16px}
.oauth-box{background:#f3f6fb;border:1px solid #c9d8f0;border-radius:8px;padding:12px;margin-top:14px}
label{display:block;font-weight:600;font-size:.88rem;margin:12px 0 4px}
input,select,textarea{width:100%;box-sizing:border-box;padding:10px;border:1px solid #ccc;border-radius:6px;font-size:.95rem;font-family:inherit}
textarea{min-height:84px;font-family:monospace;font-size:.82rem}
button{width:100%;padding:12px;background:#111;color:#fff;border:none;border-radius:8px;font-size:1rem;font-weight:600;margin-top:12px;cursor:pointer}
button.secondary{background:#1a56db}
button:hover{opacity:.9}
.hint{color:#555;font-size:.82rem;margin-top:4px}
.banner{padding:12px;border-radius:8px;margin-bottom:16px;font-weight:500;white-space:pre-wrap}
.banner.ok{background:#e7f6ec;border:1px solid #34a853;color:#135d29}
.banner.err{background:#fdeceb;border:1px solid #d93025;color:#8c1d18}
.hidden{display:none}
code{background:#eee;padding:1px 4px;border-radius:4px}
</style>
</head>
<body>
<h1>Cloud Stream for KOReader</h1>
<div class="sub">Zero-storage RAM streaming setup for Google Drive, Dropbox, OneDrive, &amp; WebDAV. Books &amp; audiobooks stream straight to RAM.</div>
]] .. banner .. [[
<div id="js_banner" class="banner hidden"></div>
<form method="POST" action="/save?pin=]] .. pin_esc .. [[" class="card" id="setup_form">
  <label for="provider">Cloud Storage Provider</label>
  <select id="provider" name="provider" onchange="onProviderChange()">
    <option value="gdrive"]] .. (provider == "gdrive" and " selected" or "") .. [[>Google Drive</option>
    <option value="dropbox"]] .. (provider == "dropbox" and " selected" or "") .. [[>Dropbox</option>
    <option value="onedrive"]] .. (provider == "onedrive" and " selected" or "") .. [[>Microsoft OneDrive</option>
    <option value="webdav"]] .. (provider == "webdav" and " selected" or "") .. [[>WebDAV / Nextcloud / NAS</option>
  </select>

  <div id="gdrive_mode_wrap">
    <label for="auth_mode">Connection Mode</label>
    <select id="auth_mode" name="auth_mode" onchange="toggleMode()">
      <option value="oauth"]] .. (mode == "oauth" and " selected" or "") .. [[>Private Account (OAuth 2.0)</option>
      <option value="api_key"]] .. (mode == "api_key" and " selected" or "") .. [[>Link-Shared Folder (API Key — no OAuth)</option>
    </select>
  </div>

  <label for="folder_url" id="folder_lbl">Root Folder URL / ID / Path</label>
  <input id="folder_url" name="folder_url" value="]] .. htmlEscape(root_id) .. [[" placeholder="root (or /Books for Dropbox/WebDAV)">
  <div class="hint" id="folder_hint">Leave as <code>root</code> (Google Drive / OneDrive) or <code>/</code> (Dropbox / WebDAV), or paste a folder link/path.</div>

  <div id="oauth_fields">
    <div id="json_import_box">
      <label for="json_file">Load JSON File (<code>client_secret_*.json</code> OR <code>gdrivestream_auth.json</code>)</label>
      <input id="json_file" type="file" accept=".json,application/json" onchange="handleFilePick(this)">
      <div class="hint">Pick JSON to prefill OAuth credentials or sign in right below.</div>

      <label for="raw_json">Or Paste JSON Contents</label>
      <textarea id="raw_json" name="raw_json" oninput="handleJsonPaste()" placeholder='Paste client_secret_*.json or gdrivestream_auth.json here'></textarea>
    </div>

    <label for="client_id" id="cid_lbl">OAuth Client ID / App Key</label>
    <input id="client_id" name="client_id" value="]] .. htmlEscape(cid) .. [[" placeholder="Client ID or Dropbox App Key">

    <div id="secret_row">
      <label for="client_secret">OAuth Client Secret (optional for PKCE)</label>
      <input id="client_secret" name="client_secret" type="password" placeholder="Optional for Dropbox/OneDrive PKCE">
    </div>

    <div class="oauth-box" id="browser_oauth_box">
      <strong id="oauth_box_title">Sign in directly in browser (PKCE — no Python needed)</strong>
      <div class="hint" id="oauth_box_hint">Click Step 1 to authorize access, then paste the redirected callback URL below:</div>
      <button type="button" class="secondary" id="btn_oauth_start" onclick="startProviderOAuth()">1. Open Cloud Sign-In</button>
      <div class="hint" id="oauth_step2_hint">After approving access, your browser redirects to <code>http://127.0.0.1:1/callback?code=...</code> (an error page — that's expected!). Copy the <b>entire URL</b> from that tab's address bar and paste it below:</div>
      <label for="callback_url">2. Redirected URL (or <code>code=...</code>)</label>
      <input id="callback_url" placeholder="http://127.0.0.1:1/callback?code=...">
      <button type="button" onclick="finishProviderOAuth()">Complete Sign-In &amp; Save to Kindle</button>
    </div>

    <label for="refresh_token">OAuth Refresh Token (if already generated)</label>
    <input id="refresh_token" name="refresh_token" type="password" placeholder="Refresh token">
  </div>

  <div id="apikey_fields">
    <label for="api_key">Google Drive API Key</label>
    <input id="api_key" name="api_key" value="]] .. htmlEscape(api_key) .. [[" placeholder="AIzaSy...">
    <div class="hint">Requires a link-shared folder ("Anyone with the link: Viewer") pasted above.</div>
  </div>

  <div id="webdav_fields">
    <label for="webdav_preset">Quick Server Preset</label>
    <select id="webdav_preset" onchange="applyWebDavPreset()">
      <option value="">Choose a preset (optional)…</option>
      <option value="nextcloud">Nextcloud / ownCloud</option>
      <option value="synology">Synology NAS (HTTPS :5006)</option>
      <option value="koofr">Koofr (App Password)</option>
      <option value="pcloud">pCloud WebDAV</option>
      <option value="custom">Custom WebDAV / rclone bridge</option>
    </select>
    <div class="hint" id="webdav_preset_hint">Works with Nextcloud, ownCloud, Synology NAS, Koofr, pCloud, or rclone WebDAV. (Apple iCloud Drive has no third-party REST API; use our PWA/Android local Files picker or an rclone WebDAV bridge.)</div>

    <label for="webdav_url">WebDAV Server URL</label>
    <input id="webdav_url" name="webdav_url" type="url" value="]] .. htmlEscape(wd_url) .. [[" placeholder="https://cloud.example.com/remote.php/dav/files/username">

    <label for="webdav_username">Username (optional for public LAN servers)</label>
    <input id="webdav_username" name="webdav_username" value="]] .. htmlEscape(wd_user) .. [[" placeholder="username">

    <label for="webdav_password">Password / App Password</label>
    <input id="webdav_password" name="webdav_password" type="password" placeholder="Leave blank to keep existing password">
  </div>

  <label for="max_ram_mb">Max RAM Stream Buffer (MB)</label>
  <input id="max_ram_mb" name="max_ram_mb" type="number" min="4" max="256" value="]] .. htmlEscape(max_ram) .. [[">

  <button type="submit">Save to Kindle</button>
</form>
<script>
var PIN = "]] .. pin_esc .. [[";
var _verifier = "";
var _redirectUri = "http://127.0.0.1:1/callback";
var WEBDAV_PRESETS = {
  nextcloud: { url: "https://cloud.example.com/remote.php/dav/files/USERNAME", hint: "Nextcloud / ownCloud: replace USERNAME and use an App Password if 2FA is enabled." },
  synology: { url: "https://nas.local:5006", hint: "Synology NAS: enable WebDAV Server package on port 5006 (HTTPS) or 5005 (HTTP)." },
  koofr: { url: "https://app.koofr.net/dav/Koofr", hint: "Koofr: generate an App Password under Koofr Preferences -> Password." },
  pcloud: { url: "https://webdav.pcloud.com", hint: "pCloud: use https://ewebdav.pcloud.com for EU accounts (requires WebDAV enabled)." },
  custom: { url: "https://host.example.com/dav", hint: "Custom WebDAV or local rclone serve webdav server." }
};

function applyWebDavPreset() {
  var id = document.getElementById('webdav_preset').value;
  var p = WEBDAV_PRESETS[id];
  if (!p) return;
  var u = document.getElementById('webdav_url');
  u.placeholder = p.url;
  if (!u.value || /example\.com|nas\.local|koofr\.net|pcloud\.com/.test(u.value)) {
    u.value = p.url;
  }
  document.getElementById('webdav_preset_hint').textContent = p.hint;
}

function showBanner(msg, isErr) {
  var b = document.getElementById('js_banner');
  b.textContent = msg;
  b.className = 'banner ' + (isErr ? 'err' : 'ok');
}
function onProviderChange() {
  var p = document.getElementById('provider').value;
  var am = document.getElementById('auth_mode');
  if (p === 'webdav') {
    document.getElementById('gdrive_mode_wrap').className = 'hidden';
    am.value = 'oauth';
  } else if (p === 'gdrive') {
    document.getElementById('gdrive_mode_wrap').className = '';
  } else {
    document.getElementById('gdrive_mode_wrap').className = 'hidden';
    am.value = 'oauth';
  }
  var fl = document.getElementById('folder_url');
  if (p === 'dropbox' && fl.value === 'root') fl.value = '';
  else if (p === 'webdav' && fl.value === 'root') fl.value = '/';
  else if ((p === 'gdrive' || p === 'onedrive') && (fl.value === '' || fl.value === '/')) fl.value = 'root';

  var cidLbl = document.getElementById('cid_lbl');
  var btnStart = document.getElementById('btn_oauth_start');
  var boxTitle = document.getElementById('oauth_box_title');
  if (p === 'dropbox') {
    cidLbl.textContent = 'Dropbox App Key';
    btnStart.textContent = '1. Open Dropbox Sign-In';
    boxTitle.textContent = 'Sign in with Dropbox (PKCE — no App Secret needed)';
    document.getElementById('json_import_box').className = 'hidden';
    document.getElementById('secret_row').className = '';
  } else if (p === 'onedrive') {
    cidLbl.textContent = 'Microsoft Entra Application (Client) ID';
    btnStart.textContent = '1. Open OneDrive / Microsoft Sign-In';
    boxTitle.textContent = 'Sign in with Microsoft OneDrive (PKCE — no secret needed)';
    document.getElementById('json_import_box').className = 'hidden';
    document.getElementById('secret_row').className = 'hidden';
  } else if (p === 'webdav') {
    document.getElementById('json_import_box').className = 'hidden';
  } else {
    cidLbl.textContent = 'Google OAuth Client ID';
    btnStart.textContent = '1. Open Google Sign-In';
    boxTitle.textContent = 'Sign in with Google directly (no Python needed)';
    document.getElementById('json_import_box').className = '';
    document.getElementById('secret_row').className = '';
  }
  toggleMode();
}
function toggleMode() {
  var p = document.getElementById('provider').value;
  var m = document.getElementById('auth_mode').value;
  document.getElementById('oauth_fields').className = (p !== 'webdav' && (p !== 'gdrive' || m === 'oauth')) ? '' : 'hidden';
  document.getElementById('apikey_fields').className = (p === 'gdrive' && m === 'api_key') ? '' : 'hidden';
  document.getElementById('webdav_fields').className = (p === 'webdav') ? '' : 'hidden';
}
function applyJsonText(txt) {
  try {
    var d = JSON.parse(txt);
    var sec = d.installed || d.web || d;
    if (d.provider) document.getElementById('provider').value = d.provider;
    if (sec.client_id) document.getElementById('client_id').value = sec.client_id;
    if (sec.client_secret) document.getElementById('client_secret').value = sec.client_secret;
    if (d.webdav_url) document.getElementById('webdav_url').value = d.webdav_url;
    if (d.webdav_username) document.getElementById('webdav_username').value = d.webdav_username;
    if (d.webdav_password) document.getElementById('webdav_password').value = d.webdav_password;
    onProviderChange();
    if (d.refresh_token) {
      document.getElementById('refresh_token').value = d.refresh_token;
      if (d.root_folder_id !== undefined) document.getElementById('folder_url').value = d.root_folder_id;
      showBanner('Loaded credentials JSON — click "Save to Kindle" below!', false);
    } else if (sec.client_id) {
      showBanner('Loaded OAuth Client ID! Now click Step 1 below to authorize.', false);
    }
  } catch (e) {
    showBanner('Invalid JSON: ' + e.message, true);
  }
}
function handleFilePick(inp) {
  if (!inp.files || !inp.files[0]) return;
  var r = new FileReader();
  r.onload = function() {
    document.getElementById('raw_json').value = r.result;
    applyJsonText(r.result);
  };
  r.readAsText(inp.files[0]);
}
function handleJsonPaste() {
  var v = (document.getElementById('raw_json').value || '').trim();
  if (v.charAt(0) === '{') applyJsonText(v);
}

// Pure-JS SHA-256 so PKCE S256 works over plain http://192.168.x.x LAN URLs
function sha256Bytes(ascii) {
  function rr(v, a) { return (v >>> a) | (v << (32 - a)); }
  var pow = Math.pow, maxWord = pow(2, 32), i, j, res = [], words = [], bitLen = ascii.length * 8;
  var hash = sha256Bytes.h = sha256Bytes.h || [], k = sha256Bytes.k = sha256Bytes.k || [], pc = k.length, isC = {};
  for (var cand = 2; pc < 64; cand++) {
    if (!isC[cand]) {
      for (i = 0; i < 313; i += cand) isC[i] = cand;
      hash[pc] = (pow(cand, .5) * maxWord) | 0;
      k[pc++] = (pow(cand, 1/3) * maxWord) | 0;
    }
  }
  ascii += '\x80';
  while (ascii.length % 64 - 56) ascii += '\x00';
  for (i = 0; i < ascii.length; i++) {
    j = ascii.charCodeAt(i);
    if (j >> 8) return [];
    words[i >> 2] |= j << ((3 - i) % 4) * 8;
  }
  words[words.length] = ((bitLen / maxWord) | 0);
  words[words.length] = (bitLen);
  for (j = 0; j < words.length;) {
    var w = words.slice(j, j += 16), oh = hash;
    hash = hash.slice(0, 8);
    for (i = 0; i < 64; i++) {
      var w15 = w[i - 15], w2 = w[i - 2];
      var a = hash[0], e = hash[4];
      var t1 = hash[7] + (rr(e, 6) ^ rr(e, 11) ^ rr(e, 25)) + ((e & hash[5]) ^ ((~e) & hash[6])) + k[i]
        + (w[i] = (i < 16) ? w[i] : (w[i - 16] + (rr(w15, 7) ^ rr(w15, 18) ^ (w15 >>> 3)) + w[i - 7] + (rr(w2, 17) ^ rr(w2, 19) ^ (w2 >>> 10))) | 0);
      var t2 = (rr(a, 2) ^ rr(a, 13) ^ rr(a, 22)) + ((a & hash[1]) ^ (a & hash[2]) ^ (hash[1] & hash[2]));
      hash = [(t1 + t2) | 0].concat(hash);
      hash[4] = (hash[4] + t1) | 0;
    }
    for (i = 0; i < 8; i++) hash[i] = (hash[i] + oh[i]) | 0;
  }
  for (i = 0; i < 8; i++) for (j = 3; j + 1; j--) res.push((hash[i] >> (j * 8)) & 255);
  return res;
}
function b64url(bytes) {
  var s = '';
  for (var i = 0; i < bytes.length; i++) s += String.fromCharCode(bytes[i]);
  return btoa(s).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}
function startProviderOAuth() {
  var p = document.getElementById('provider').value;
  var cid = (document.getElementById('client_id').value || '').trim();
  if (!cid) { showBanner('Enter your OAuth Client ID / App Key first.', true); return; }
  var chars = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~';
  _verifier = '';
  for (var i = 0; i < 64; i++) _verifier += chars.charAt(Math.floor(Math.random() * chars.length));
  var challenge = b64url(sha256Bytes(_verifier));
  var url = '';
  if (p === 'dropbox') {
    url = 'https://www.dropbox.com/oauth2/authorize?' + new URLSearchParams({
      client_id: cid,
      redirect_uri: _redirectUri,
      response_type: 'code',
      token_access_type: 'offline',
      code_challenge: challenge,
      code_challenge_method: 'S256'
    }).toString();
  } else if (p === 'onedrive') {
    url = 'https://login.microsoftonline.com/common/oauth2/v2.0/authorize?' + new URLSearchParams({
      client_id: cid,
      redirect_uri: _redirectUri,
      response_type: 'code',
      scope: 'Files.Read Files.ReadWrite.AppFolder offline_access',
      response_mode: 'query',
      code_challenge: challenge,
      code_challenge_method: 'S256'
    }).toString();
  } else {
    url = 'https://accounts.google.com/o/oauth2/v2/auth?' + new URLSearchParams({
      client_id: cid,
      redirect_uri: _redirectUri,
      response_type: 'code',
      scope: 'https://www.googleapis.com/auth/drive.readonly https://www.googleapis.com/auth/drive.appdata',
      access_type: 'offline',
      prompt: 'consent',
      code_challenge: challenge,
      code_challenge_method: 'S256'
    }).toString();
  }
  window.open(url, '_blank');
  showBanner('Sign-in opened in a new tab. After approving, copy the redirected URL (http://127.0.0.1:1/callback?code=...) into Step 2.', false);
}
function extractCode(raw) {
  raw = (raw || '').trim();
  var m = raw.match(/[?&]code=([^&]+)/);
  if (m) return decodeURIComponent(m[1]);
  return raw;
}
function finishProviderOAuth() {
  var p = document.getElementById('provider').value;
  var cid = (document.getElementById('client_id').value || '').trim();
  var csec = (document.getElementById('client_secret').value || '').trim();
  var code = extractCode(document.getElementById('callback_url').value);
  if (!cid || !code) { showBanner('Paste the redirected URL (containing code=...) into Step 2 first.', true); return; }
  showBanner('Sending code to Kindle to exchange for refresh token…', false);
  fetch('/api/oauth_exchange?pin=' + encodeURIComponent(PIN), {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({
      provider: p,
      client_id: cid,
      client_secret: csec,
      code: code,
      code_verifier: _verifier,
      redirect_uri: _redirectUri,
      folder_url: document.getElementById('folder_url').value,
      max_ram_mb: parseInt(document.getElementById('max_ram_mb').value, 10) || 24,
      sync_progress_to_drive: true
    })
  }).then(function(r) { return r.json(); }).then(function(res) {
    if (res && res.ok) {
      showBanner('Connected! Your cloud library is opening on the Kindle now.', false);
    } else {
      showBanner('Sign-in failed: ' + ((res && res.error) || 'Unknown error'), true);
    }
  }).catch(function(err) {
    showBanner('Request to Kindle failed: ' + err, true);
  });
}
onProviderChange();
</script>
</body>
</html>]]
end

function WebSetup:_sendResponse(client, status_line, content_type, body)
    body = body or ""
    local resp = "HTTP/1.1 " .. status_line .. "\r\n"
        .. "Content-Type: " .. content_type .. "\r\n"
        .. "Content-Length: " .. tostring(#body) .. "\r\n"
        .. "Connection: close\r\n\r\n"
        .. body
    client:send(resp)
end

function WebSetup:_handleRequest(method, path, headers, body)
    local route, qs = path:match("^([^%?]+)%??(.*)$")
    local qparams = parseFormUrlEncoded(qs)

    if method == "OPTIONS" then
        return "204 No Content", "text/plain; charset=utf-8", ""
    end

    if method == "GET" and route == "/favicon.ico" then
        return "204 No Content", "image/x-icon", ""
    end

    if qparams.pin ~= self.pin and (headers["x-gds-pin"] or "") ~= self.pin then
        return "403 Forbidden", "text/plain; charset=utf-8", "Invalid or missing setup PIN. Open the exact URL shown on your Kindle."
    end

    if method == "GET" and (route == "/" or route == "") then
        return "200 OK", "text/html; charset=utf-8", self:_renderHtml()
    end

    if method == "GET" and route == "/api/setup_info" then
        if not ok_json or not json then
            return "500 Internal Server Error", "application/json", '{"error":"JSON unavailable"}'
        end
        return "200 OK", "application/json", json.encode({
            ok = true,
            role = "setup",
            configured = self.config:isConfigured(),
            provider = self.config.getProvider and self.config:getProvider() or Config.PROVIDERS.GDRIVE,
            auth_mode = self.config:get("auth_mode"),
            root_folder_id = self.config:get("root_folder_id"),
        })
    end

    if method == "POST" and route == "/api/config" then
        if not ok_json or not json then
            return "500 Internal Server Error", "application/json", '{"error":"JSON unavailable"}'
        end
        local ok, payload = pcall(json.decode, body or "")
        if not ok or type(payload) ~= "table" then
            return "400 Bad Request", "application/json", '{"error":"Invalid JSON body"}'
        end
        local applied, err = self.config:applyCredentialsTable(payload)
        if not applied then
            return "400 Bad Request", "application/json", json.encode({ error = err })
        end
        if payload.audio_folder_id and Config.trim(tostring(payload.audio_folder_id)) ~= "" and self.config.setLibraryFolder then
            pcall(function()
                self.config:setLibraryFolder("audiobooks", tostring(payload.audio_folder_id), tostring(payload.audio_folder_name or "Audiobooks"))
            end)
        end
        UIManager:nextTick(function()
            self:stop()
            if self.on_saved then
                self.on_saved()
            end
        end)
        return "200 OK", "application/json", '{"ok":true,"message":"Saved to Kindle"}'
    end

    if method == "POST" and route == "/api/oauth_exchange" then
        if not ok_json or not json then
            return "500 Internal Server Error", "application/json", '{"error":"JSON unavailable"}'
        end
        local ok, payload = pcall(json.decode, body or "")
        if not ok or type(payload) ~= "table" then
            return "400 Bad Request", "application/json", '{"error":"Invalid JSON body"}'
        end
        local provider = Config.normalizeProvider(payload.provider or (self.config.getProvider and self.config:getProvider()))
        local tokens, terr = self:_getApi():exchangeAuthCode({
            provider = provider,
            client_id = payload.client_id,
            client_secret = payload.client_secret,
            code = payload.code,
            code_verifier = payload.code_verifier,
            redirect_uri = payload.redirect_uri,
        })
        if not tokens then
            return "400 Bad Request", "application/json", json.encode({ error = terr })
        end
        tokens.provider = provider
        tokens.auth_mode = Config.AUTH_MODES.OAUTH
        tokens.folder_url = payload.folder_url
        tokens.max_ram_mb = payload.max_ram_mb
        if payload.sync_progress_to_drive ~= nil then
            tokens.sync_progress_to_drive = payload.sync_progress_to_drive ~= false
        else
            tokens.sync_progress_to_drive = true
        end
        local applied, aerr = self.config:applyCredentialsTable(tokens)
        if not applied then
            return "400 Bad Request", "application/json", json.encode({ error = aerr })
        end
        UIManager:nextTick(function()
            self:stop()
            if self.on_saved then
                self.on_saved()
            end
        end)
        return "200 OK", "application/json", json.encode({
            ok = true,
            message = Config.getProviderDisplayName(provider) .. " connected!",
        })
    end

    if method == "POST" and route == "/save" then
        local form = parseFormUrlEncoded(body or "")
        local payload = {}
        local raw_json = Config.trim(form.raw_json or "")
        if raw_json ~= "" and ok_json and json then
            local ok, decoded = pcall(json.decode, raw_json)
            if not ok or type(decoded) ~= "table" then
                return "400 Bad Request", "text/html; charset=utf-8", self:_renderHtml("Invalid JSON pasted in JSON box.", true)
            end
            for k, v in pairs(decoded) do
                payload[k] = v
            end
        end

        if Config.trim(form.provider or "") ~= "" then
            payload.provider = form.provider
        end
        if Config.trim(form.auth_mode or "") ~= "" then
            payload.auth_mode = form.auth_mode
        end
        if payload.provider == Config.PROVIDERS.WEBDAV or Config.trim(form.webdav_url or "") ~= "" then
            payload.provider = Config.PROVIDERS.WEBDAV
            payload.auth_mode = Config.AUTH_MODES.WEBDAV
        end
        if form.folder_url ~= nil and Config.trim(form.folder_url) ~= "" then
            payload.folder_url = form.folder_url
        elseif form.provider == Config.PROVIDERS.DROPBOX and form.folder_url == "" then
            payload.folder_url = ""
        elseif not payload.root_folder_id and not payload.folder_id and not payload.folder_url then
            payload.folder_url = Config.defaultRootForProvider(payload.provider)
        end
        if Config.trim(form.client_id or "") ~= "" then
            payload.client_id = form.client_id
        end
        if Config.trim(form.client_secret or "") ~= "" then
            payload.client_secret = form.client_secret
        end
        if Config.trim(form.refresh_token or "") ~= "" then
            payload.refresh_token = form.refresh_token
        end
        if Config.trim(form.api_key or "") ~= "" then
            payload.api_key = form.api_key
        end
        if Config.trim(form.webdav_url or "") ~= "" then
            payload.webdav_url = form.webdav_url
        end
        if form.webdav_username ~= nil then
            payload.webdav_username = form.webdav_username
        end
        if Config.trim(form.webdav_password or "") ~= "" then
            payload.webdav_password = form.webdav_password
        end
        if tonumber(form.max_ram_mb) then
            payload.max_ram_mb = tonumber(form.max_ram_mb)
        end

        local applied, err = self.config:applyCredentialsTable(payload)
        if not applied then
            return "400 Bad Request", "text/html; charset=utf-8", self:_renderHtml(err, true)
        end

        UIManager:nextTick(function()
            self:stop()
            if self.on_saved then
                self.on_saved()
            end
        end)
        return "200 OK", "text/html; charset=utf-8", self:_renderHtml("Saved! You can close this page and return to your Kindle.", false)
    end

    return "404 Not Found", "text/plain; charset=utf-8", "Not found"
end

function WebSetup:_acceptOnce()
    if not self.running or not self.server then
        return
    end
    for _ = 1, 8 do
        if not self.running or not self.server then
            break
        end
        local client = self.server:accept()
        if not client then
            break
        end
        client:settimeout(3)
        local req_line = client:receive("*l")
        if req_line then
            local method, path = req_line:match("^(%u+)%s+(%S+)%s+HTTP/")
            local headers = {}
            while true do
                local line = client:receive("*l")
                if not line or line == "" then
                    break
                end
                local k, v = line:match("^([^:]+):%s*(.*)$")
                if k then
                    headers[k:lower()] = v
                end
            end
            local body = ""
            local clen = tonumber(headers["content-length"]) or 0
            if clen > 0 and clen <= 131072 then
                body = client:receive(clen) or ""
            end
            if method and path then
                local status, ctype, resp_body = self:_handleRequest(method, path, headers, body)
                self:_sendResponse(client, status, ctype, resp_body)
            end
        end
        client:close()
    end
end

local function bindIpv4Port(p)
    local ctor = socket.tcp4 or socket.tcp
    if ctor then
        local s = ctor()
        if s then
            pcall(function() s:setoption("reuseaddr", true) end)
            if s:bind("0.0.0.0", p) and s:listen(16) then
                return s
            end
            pcall(function() s:close() end)
        end
    end
    if socket.bind then
        return socket.bind("0.0.0.0", p) or socket.bind("*", p)
    end
    return nil
end

function WebSetup:start(start_opts)
    start_opts = start_opts or {}
    if not ok_socket or not socket then
        UIManager:show(InfoMessage:new{
            text = _("LuaSocket is unavailable on this device."),
        })
        return false
    end

    local server, bound_port
    for p = PORT_START, PORT_END do
        local s = bindIpv4Port(p)
        if s then
            server = s
            bound_port = p
            break
        end
    end

    if not server then
        UIManager:show(InfoMessage:new{
            text = _("Could not bind a local Wi-Fi setup port (8765-8775)."),
        })
        return false
    end

    server:settimeout(0)
    self.server = server
    self.port = bound_port
    self.running = true
    if WebSetup.openKindleFirewall(bound_port) then
        self.firewall_port = bound_port
    end

    local ip = WebSetup.detectLanIp()
    local url = string.format("http://%s:%d/?pin=%s", ip, bound_port, self.pin)

    local function poll()
        if not self.running then
            return
        end
        pcall(function()
            self:_acceptOnce()
        end)
        if self.running then
            UIManager:scheduleIn(0.25, poll)
        end
    end
    self.poll_fn = poll
    UIManager:scheduleIn(0.25, poll)

    local ws = self
    local function showQr()
        if not (ok_qr and QRMessage) then
            return
        end
        if ws.qr_dialog then
            pcall(UIManager.close, UIManager, ws.qr_dialog)
            ws.qr_dialog = nil
        end
        local ok_dev, Device = pcall(require, "device")
        local w = ok_dev and Device and Device.screen and Device.screen:getWidth() or nil
        local h = ok_dev and Device and Device.screen and Device.screen:getHeight() or nil
        ws.qr_dialog = QRMessage:new{
            text = url,
            width = w,
            height = h,
        }
        UIManager:show(ws.qr_dialog)
    end

    local buttons = {}
    if ok_qr and QRMessage then
        table.insert(buttons, {
            {
                text = _("Show Setup QR (Phone App or Camera)"),
                callback = showQr,
            },
        })
    end
    table.insert(buttons, {
        {
            text = _("Stop Setup Server"),
            callback = function()
                ws:stop()
            end,
        },
    })

    local extra = (ip == "127.0.0.1")
        and _("\n\nWarning: Could not detect Kindle Wi-Fi IP (got 127.0.0.1). Connect Wi-Fi first and reopen this dialog.")
        or _("\n\nPhone App: Open GDriveStream Audio on your phone and scan this QR code (sign in with Google if prompted — Kindle links automatically).\nBrowser / PC: Open this URL in any browser.")

    self.dialog = ButtonDialog:new{
        title = _("Kindle Drive Link Portal running!\n\n")
            .. url .. extra,
        buttons = buttons,
    }

    UIManager:show(self.dialog)
    if start_opts.auto_show_qr == true and ip ~= "127.0.0.1" and ok_qr and QRMessage then
        showQr()
    end
    logger.info("GDriveStream: Wi-Fi Setup Portal started at", url)
    return true, url
end

function WebSetup:stop()
    if not self.running and not self.server then
        return
    end
    self.running = false
    if self.poll_fn then
        pcall(UIManager.unschedule, UIManager, self.poll_fn)
        self.poll_fn = nil
    end
    if self.firewall_port then
        WebSetup.closeKindleFirewall(self.firewall_port)
        self.firewall_port = nil
    end
    if self.server then
        pcall(self.server.close, self.server)
        self.server = nil
    end
    if self.qr_dialog then
        local qd = self.qr_dialog
        self.qr_dialog = nil
        pcall(UIManager.close, UIManager, qd)
    end
    if self.dialog then
        local d = self.dialog
        self.dialog = nil
        pcall(UIManager.close, UIManager, d)
    end
    logger.info("GDriveStream: Wi-Fi Setup Portal stopped")
end

return WebSetup
