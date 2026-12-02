-- Ephemeral Wi-Fi Setup Portal for Google Drive Stream (gdrivestream.koplugin).
-- Lets the user configure OAuth tokens, API Key, or a Google Drive Folder URL
-- from a phone or PC browser on the same Wi-Fi — zero typing on the Kindle e-ink keyboard.
-- Automatically shuts down as soon as credentials are saved or the dialog is closed.

local UIManager = require("ui/uimanager")
local InfoMessage = require("ui/widget/infomessage")
local logger = require("logger")
local _ = require("gettext")

local ok_socket, socket = pcall(require, "socket")
local ok_qr, QRMessage = pcall(require, "ui/widget/qrmessage")
local ok_json, json = pcall(require, "rapidjson")
if not ok_json then
    ok_json, json = pcall(require, "json")
end

local Config = require("gds_config")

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

function WebSetup.detectLanIp()
    -- Non-sending UDP connect trick works on Kindle/Kobo/Linux/macOS without external commands
    if ok_socket and socket and socket.udp then
        local ok, ip = pcall(function()
            local udp = socket.udp()
            udp:settimeout(1)
            udp:setpeername("8.8.8.8", 80)
            local local_ip = udp:getsockname()
            udp:close()
            return local_ip
        end)
        if ok and type(ip) == "string" and ip ~= "" and ip ~= "0.0.0.0" and ip ~= "127.0.0.1" then
            return ip
        end
    end

    -- Fallback: parse `ip` or `ifconfig`
    local p = io.popen("ip route get 1.1.1.1 2>/dev/null || ifconfig 2>/dev/null", "r")
    if p then
        local out = p:read("*a") or ""
        p:close()
        local src = out:match("src%s+(%d+%.%d+%.%d+%.%d+)")
        if src and src ~= "127.0.0.1" then
            return src
        end
        for ip in out:gmatch("inet%s+addr:(%d+%.%d+%.%d+%.%d+)") do
            if ip ~= "127.0.0.1" then
                return ip
            end
        end
        for ip in out:gmatch("inet%s+(%d+%.%d+%.%d+%.%d+)") do
            if ip ~= "127.0.0.1" then
                return ip
            end
        end
    end
    return "127.0.0.1"
end

function WebSetup.generatePin()
    math.randomseed(os.time() + math.floor((os.clock() or 0) * 10000))
    return string.format("%06d", math.random(100000, 999999))
end

function WebSetup:new(config, on_saved)
    local o = {
        config = config,
        on_saved = on_saved,
        server = nil,
        port = nil,
        pin = WebSetup.generatePin(),
        dialog = nil,
        running = false,
        poll_fn = nil,
    }
    setmetatable(o, self)
    self.__index = self
    return o
end

function WebSetup:_renderHtml(status_msg, is_error)
    local mode = self.config:get("auth_mode")
    local root_id = self.config:get("root_folder_id")
    local cid = self.config:get("client_id")
    local api_key = self.config:get("api_key")
    local max_ram = self.config:get("max_ram_mb")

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
<title>KOReader Google Drive Stream Setup</title>
<style>
body{font-family:-apple-system,BlinkMacSystemFont,Segoe UI,Roboto,sans-serif;max-width:560px;margin:24px auto;padding:0 16px;background:#f8f8f6;color:#1a1a1a;line-height:1.45}
h1{font-size:1.35rem;margin:0 0 6px}
.sub{color:#555;font-size:.9rem;margin-bottom:18px}
.card{background:#fff;border:1px solid #ddd;border-radius:10px;padding:16px;margin-bottom:16px}
label{display:block;font-weight:600;font-size:.88rem;margin:12px 0 4px}
input,select,textarea{width:100%;box-sizing:border-box;padding:10px;border:1px solid #ccc;border-radius:6px;font-size:.95rem;font-family:inherit}
textarea{min-height:84px;font-family:monospace;font-size:.82rem}
button{width:100%;padding:12px;background:#111;color:#fff;border:none;border-radius:8px;font-size:1rem;font-weight:600;margin-top:16px;cursor:pointer}
button:hover{background:#333}
.hint{color:#666;font-size:.8rem;margin-top:4px}
.banner{padding:12px;border-radius:8px;margin-bottom:16px;font-weight:500}
.banner.ok{background:#e7f6ec;border:1px solid #34a853;color:#135d29}
.banner.err{background:#fdeceb;border:1px solid #d93025;color:#8c1d18}
.hidden{display:none}
</style>
</head>
<body>
<h1>Google Drive Stream for KOReader</h1>
<div class="sub">Zero-storage RAM streaming setup. Books never download to your Kindle flash storage.</div>
]] .. banner .. [[
<form method="POST" action="/save?pin=]] .. htmlEscape(self.pin) .. [[" class="card">
  <label for="auth_mode">Connection Mode</label>
  <select id="auth_mode" name="auth_mode" onchange="toggleMode()">
    <option value="oauth"]] .. (mode == "oauth" and " selected" or "") .. [[>Private Google Drive (OAuth 2.0)</option>
    <option value="api_key"]] .. (mode == "api_key" and " selected" or "") .. [[>Link-Shared Folder (API Key — no OAuth)</option>
  </select>

  <label for="folder_url">Google Drive Folder URL or ID (optional for OAuth)</label>
  <input id="folder_url" name="folder_url" value="]] .. htmlEscape(root_id) .. [[" placeholder="root (entire Drive) or https://drive.google.com/drive/folders/...">
  <div class="hint">Leave as <code>root</code> for your entire My Drive, or paste any Google Drive folder link.</div>

  <div id="oauth_fields">
    <label for="raw_json">Quick Paste: gdrivestream_auth.json (optional)</label>
    <textarea id="raw_json" name="raw_json" placeholder='Paste output from tools/gdrive_auth.py here, OR fill individual fields below'></textarea>

    <label for="client_id">OAuth Client ID</label>
    <input id="client_id" name="client_id" value="]] .. htmlEscape(cid) .. [[" placeholder="xxxx.apps.googleusercontent.com">

    <label for="client_secret">OAuth Client Secret</label>
    <input id="client_secret" name="client_secret" type="password" placeholder="Leave blank to keep existing">

    <label for="refresh_token">OAuth Refresh Token</label>
    <input id="refresh_token" name="refresh_token" type="password" placeholder="1//0g...">
  </div>

  <div id="apikey_fields">
    <label for="api_key">Google Drive API Key</label>
    <input id="api_key" name="api_key" value="]] .. htmlEscape(api_key) .. [[" placeholder="AIzaSy...">
    <div class="hint">Requires a link-shared folder ("Anyone with the link: Viewer") pasted above.</div>
  </div>

  <label for="max_ram_mb">Max RAM Stream Buffer (MB)</label>
  <input id="max_ram_mb" name="max_ram_mb" type="number" min="4" max="256" value="]] .. htmlEscape(max_ram) .. [[">

  <button type="submit">Save to Kindle</button>
</form>
<script>
function toggleMode(){
  var m=document.getElementById('auth_mode').value;
  document.getElementById('oauth_fields').className=(m==='oauth')?'':'hidden';
  document.getElementById('apikey_fields').className=(m==='api_key')?'':'hidden';
}
toggleMode();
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

    -- Verify one-time PIN for security on shared Wi-Fi networks
    if qparams.pin ~= self.pin and (headers["x-gds-pin"] or "") ~= self.pin then
        return "403 Forbidden", "text/plain; charset=utf-8", "Invalid or missing setup PIN. Open the exact URL shown on your Kindle."
    end

    if method == "GET" and (route == "/" or route == "") then
        return "200 OK", "text/html; charset=utf-8", self:_renderHtml()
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
        UIManager:nextTick(function()
            self:stop()
            if self.on_saved then
                self.on_saved()
            end
        end)
        return "200 OK", "application/json", '{"ok":true,"message":"Saved to Kindle"}'
    end

    if method == "POST" and route == "/save" then
        local form = parseFormUrlEncoded(body or "")
        local payload = {}
        local raw_json = Config.trim(form.raw_json or "")
        if raw_json ~= "" and ok_json and json then
            local ok, decoded = pcall(json.decode, raw_json)
            if not ok or type(decoded) ~= "table" then
                return "400 Bad Request", "text/html; charset=utf-8", self:_renderHtml("Invalid JSON pasted in Quick Paste box.", true)
            end
            for k, v in pairs(decoded) do
                payload[k] = v
            end
        end

        if Config.trim(form.auth_mode or "") ~= "" then
            payload.auth_mode = form.auth_mode
        end
        if Config.trim(form.folder_url or "") ~= "" then
            payload.folder_url = form.folder_url
        elseif not payload.root_folder_id and not payload.folder_id and not payload.folder_url then
            payload.folder_url = "root"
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
    local client = self.server:accept()
    if client then
        client:settimeout(2)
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
            if clen > 0 and clen <= 65536 then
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

function WebSetup:start()
    if not ok_socket or not socket then
        UIManager:show(InfoMessage:new{
            text = _("LuaSocket is unavailable on this device."),
        })
        return false
    end

    local server, bound_port
    for p = PORT_START, PORT_END do
        local s = socket.bind("*", p)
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

    local close_cb = function()
        self:stop()
    end

    if ok_qr and QRMessage then
        local ok_dev, Device = pcall(require, "device")
        local w = ok_dev and Device and Device.screen and Device.screen:getWidth() or nil
        local h = ok_dev and Device and Device.screen and Device.screen:getHeight() or nil
        self.dialog = QRMessage:new{
            text = url,
            width = w,
            height = h,
            dismiss_callback = close_cb,
        }
    else
        self.dialog = InfoMessage:new{
            text = _("Open this URL on your phone or PC (same Wi-Fi) to configure Google Drive:\n\n") .. url .. _("\n\nTap to stop the setup server."),
            dismiss_callback = close_cb,
        }
    end

    UIManager:show(self.dialog)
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
    if self.server then
        pcall(self.server.close, self.server)
        self.server = nil
    end
    if self.dialog then
        local d = self.dialog
        self.dialog = nil
        pcall(UIManager.close, UIManager, d)
    end
    logger.info("GDriveStream: Wi-Fi Setup Portal stopped")
end

return WebSetup
