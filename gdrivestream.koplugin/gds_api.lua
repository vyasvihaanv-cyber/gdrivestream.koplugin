-- Google Drive API v3 client for Google Drive Stream (gdrivestream.koplugin).
-- Supports:
--   * OAuth 2.0 (private Google Drive / any folder) with automatic token refresh
--   * API Key (link-shared public Google Drive folders, zero OAuth)
--   * Folder listing, pagination, search, shortcut resolution
--   * Streaming binary ebooks (alt=media) and Google Docs (export as EPUB)
--     directly into a byte-capped RAM tmpfs sink with manual redirect safety.

local ltn12 = require("ltn12")
local logger = require("logger")

local ok_https, https = pcall(require, "ssl.https")
local ok_http, http = pcall(require, "socket.http")
local ok_socketutil, socketutil = pcall(require, "socketutil")
local ok_json, json = pcall(require, "rapidjson")
if not ok_json then
    ok_json, json = pcall(require, "json")
end

local Config = require("gds_config")
local RamBuffer = require("gds_ram_buffer")
local Providers = require("gds_providers")

local DriveAPI = {}

DriveAPI.DEFAULT_API_BASE = "https://www.googleapis.com/drive/v3"
DriveAPI.DEFAULT_UPLOAD_BASE = "https://www.googleapis.com/upload/drive/v3"
DriveAPI.DEFAULT_TOKEN_URL = "https://oauth2.googleapis.com/token"
DriveAPI.FOLDER_MIME = "application/vnd.google-apps.folder"
DriveAPI.SHORTCUT_MIME = "application/vnd.google-apps.shortcut"
DriveAPI.GDOC_MIME = "application/vnd.google-apps.document"

-- Extensions natively supported by KOReader (crengine / MuPDF / DjVuLibre)
DriveAPI.SUPPORTED_EXTS = {
    epub = true,
    pdf = true,
    cbz = true,
    cbr = true,
    fb2 = true,
    mobi = true,
    azw = true,
    azw3 = true,
    prc = true,
    djvu = true,
    txt = true,
    rtf = true,
    doc = true,
    docx = true,
    html = true,
    htm = true,
    md = true,
    xps = true,
    chm = true,
    pdb = true,
    zip = true,
    -- Audiobook formats (streamed to an external player, never stored)
    mp3 = true,
    m4b = true,
    m4a = true,
    aac = true,
    ogg = true,
    oga = true,
    opus = true,
    flac = true,
    wav = true,
}

-- Audio extensions (subset of SUPPORTED_EXTS)
DriveAPI.AUDIO_EXTS = {
    mp3 = true, m4b = true, m4a = true, aac = true,
    ogg = true, oga = true, opus = true, flac = true, wav = true,
}

function DriveAPI.isAudioExt(ext)
    return DriveAPI.AUDIO_EXTS[tostring(ext or ""):lower()] == true
end

function DriveAPI.isAudioItem(item)
    if type(item) ~= "table" then
        return false
    end
    if item.is_folder or item.mimeType == DriveAPI.FOLDER_MIME then
        return false
    end
    if DriveAPI.isAudioExt(item.ext or DriveAPI.getExtension(item.name)) then
        return true
    end
    return tostring(item.mimeType or ""):sub(1, 6) == "audio/"
end

function DriveAPI.isDownloadableBook(item)
    if type(item) ~= "table" or not item.id or item.id == "" then
        return false
    end
    if item.is_folder or item.mimeType == DriveAPI.FOLDER_MIME then
        return false
    end
    if item.is_audio or DriveAPI.isAudioItem(item) then
        return false
    end
    local mime = tostring(item.mimeType or "")
    if mime:sub(1, 6) == "video/" then
        return false
    end
    return true
end

local URL_ENC_MAP = {}
for b = 0, 255 do
    URL_ENC_MAP[string.char(b)] = string.format("%%%02X", b)
end

function DriveAPI.urlEncode(str)
    if str == nil then
        return ""
    end
    local s = tostring(str)
    s = s:gsub("\n", "\r\n")
    s = s:gsub("([^%w%-_%.~])", URL_ENC_MAP)
    return s
end

function DriveAPI.buildQuery(params)
    local keys = {}
    for k in pairs(params) do
        table.insert(keys, k)
    end
    table.sort(keys)
    local parts = {}
    for _, k in ipairs(keys) do
        local v = params[k]
        if v ~= nil and v ~= "" then
            table.insert(parts, DriveAPI.urlEncode(k) .. "=" .. DriveAPI.urlEncode(v))
        end
    end
    return table.concat(parts, "&")
end

function DriveAPI.escapeDriveQueryLiteral(str)
    return tostring(str or ""):gsub("\\", "\\\\"):gsub("'", "\\'")
end

function DriveAPI.getExtension(filename)
    if type(filename) ~= "string" then
        return ""
    end
    local lower = filename:lower()
    if lower:sub(-8) == ".fb2.zip" then
        return "fb2"
    end
    return (lower:match("%.([^%.]+)$") or "")
end

function DriveAPI.isSupportedFile(item)
    if not item then
        return false
    end
    if item.mimeType == DriveAPI.FOLDER_MIME then
        return true
    end
    if item.mimeType == DriveAPI.GDOC_MIME then
        return true
    end
    if item.mimeType == DriveAPI.SHORTCUT_MIME then
        local sd = item.shortcutDetails
        if sd then
            if sd.targetMimeType == DriveAPI.FOLDER_MIME or sd.targetMimeType == DriveAPI.GDOC_MIME then
                return true
            end
        end
    end
    local ext = DriveAPI.getExtension(item.name)
    if DriveAPI.SUPPORTED_EXTS[ext] == true then
        return true
    end
    return tostring(item.mimeType or ""):sub(1, 6) == "audio/"
end

function DriveAPI.normalizeItem(raw)
    if type(raw) ~= "table" then
        return nil
    end
    local id = raw.id
    local mime = raw.mimeType or ""
    local is_shortcut = (mime == DriveAPI.SHORTCUT_MIME)
    if is_shortcut and type(raw.shortcutDetails) == "table" and raw.shortcutDetails.targetId then
        id = raw.shortcutDetails.targetId
        mime = raw.shortcutDetails.targetMimeType or mime
    end
    local is_folder = (mime == DriveAPI.FOLDER_MIME)
    local is_gdoc = (mime == DriveAPI.GDOC_MIME)
    local ext = is_gdoc and "epub" or DriveAPI.getExtension(raw.name)
    local is_audio = (not is_folder) and (DriveAPI.isAudioExt(ext) or mime:sub(1, 6) == "audio/")
    return {
        id = id,
        raw_id = raw.id,
        name = raw.name or "Untitled",
        mimeType = mime,
        size = tonumber(raw.size) or 0,
        modifiedTime = raw.modifiedTime or "",
        is_folder = is_folder,
        is_gdoc = is_gdoc,
        is_shortcut = is_shortcut,
        is_audio = is_audio or false,
        ext = ext,
    }
end

local function naturalLessLower(sa, sb)
    if sa == sb then
        return false
    end
    local ia, ib = 1, 1
    local la, lb = #sa, #sb
    while ia <= la and ib <= lb do
        local ba, bb = sa:byte(ia), sb:byte(ib)
        if ba >= 48 and ba <= 57 and bb >= 48 and bb <= 57 then
            local _, ea = sa:find("^%d+", ia)
            local _, eb = sb:find("^%d+", ib)
            local na = tonumber(sa:sub(ia, ea))
            local nb = tonumber(sb:sub(ib, eb))
            if na ~= nb then
                return na < nb
            end
            local len_a = ea - ia
            local len_b = eb - ib
            if len_a ~= len_b then
                return len_a < len_b
            end
            ia = ea + 1
            ib = eb + 1
        else
            if ba ~= bb then
                return ba < bb
            end
            ia = ia + 1
            ib = ib + 1
        end
    end
    return la < lb
end

function DriveAPI.naturalLess(a, b)
    return naturalLessLower(tostring(a or ""):lower(), tostring(b or ""):lower())
end

function DriveAPI.naturalSortItems(items)
    if #items <= 1 then
        return items
    end
    local lower_names = {}
    for i = 1, #items do
        local it = items[i]
        lower_names[it] = tostring(it.name or ""):lower()
    end
    table.sort(items, function(a, b)
        local fa = a.is_folder == true
        local fb = b.is_folder == true
        if fa ~= fb then
            return fa
        end
        return naturalLessLower(lower_names[a], lower_names[b])
    end)
    return items
end

function DriveAPI:new(config, opts)
    opts = opts or {}
    local o = {
        config = config,
        api_base = (opts.api_base or DriveAPI.DEFAULT_API_BASE):gsub("/+$", ""),
        upload_base = (opts.upload_base or DriveAPI.DEFAULT_UPLOAD_BASE):gsub("/+$", ""),
        token_url = opts.token_url,
        http_request = opts.http_request, -- optional injected requester for tests
        now_fn = opts.now_fn or os.time,
        _ka_pool = {},
        _dbx_link_cache = {},
    }
    setmetatable(o, self)
    self.__index = self
    return o
end

function DriveAPI:getProvider()
    if self.config and self.config.getProvider then
        return self.config:getProvider()
    end
    if self.config and self.config.get then
        return Config.normalizeProvider(self.config:get("provider"))
    end
    return Config.PROVIDERS.GDRIVE
end

function DriveAPI:getTokenEndpoint(provider_override)
    if self.token_url and self.token_url ~= "" then
        return self.token_url
    end
    local prov = provider_override and Config.normalizeProvider(provider_override) or self:getProvider()
    return Providers.getTokenEndpoint(prov, DriveAPI.DEFAULT_TOKEN_URL)
end

function DriveAPI:closeConnections()
    if not self._ka_pool then
        return
    end
    for k, entry in pairs(self._ka_pool) do
        self._ka_pool[k] = nil
        if entry and entry.sock then
            pcall(function() entry.sock:close() end)
        end
    end
end

local function extractHost(url)
    return (tostring(url or ""):match("^https?://([^/:]+)") or ""):lower()
end

local function isTrustedHost(provider, orig_host, next_host)
    return Providers.isTrustedRedirectHost(provider, orig_host, next_host)
end

function DriveAPI:_performHttp(req)
    local api = self
    if api.http_request then
        return api.http_request(req)
    end
    local url = req.url or ""
    local is_https = url:sub(1, 8):lower() == "https://"
    local client = is_https and https or http
    if not client then
        return nil, "HTTP/HTTPS library unavailable"
    end

    local block_timeout = req.stream and 30 or 15
    local total_timeout = req.stream and 1800 or 30
    if ok_socketutil and socketutil and socketutil.set_timeout then
        socketutil:set_timeout(block_timeout, total_timeout)
    end

    -- Force IPv4 sockets cleanly during the request (avoids EAFNOSUPPORT on Kindle kernels without IPv6).
    local sock = package.loaded["socket"]
    if sock == nil then
        local ok_sock, s = pcall(require, "socket")
        sock = ok_sock and s or nil
    end
    local orig_tcp = type(sock) == "table" and sock.tcp or nil
    local orig_tcp4 = type(sock) == "table" and sock.tcp4 or nil
    if orig_tcp and orig_tcp4 then
        sock.tcp = function(...)
            local s, cerr = orig_tcp4(...)
            if s and ok_socketutil and socketutil and socketutil.block_timeout then
                pcall(s.settimeout, s, socketutil.block_timeout, "b")
                pcall(s.settimeout, s, socketutil.total_timeout, "t")
            end
            return s, cerr
        end
    end

    -- Persistent TLS Keep-Alive pool for idempotent GET requests when LuaSec (`ssl.wrap`) is available.
    local ssl_mod = package.loaded["ssl"]
    if ssl_mod == nil then
        local ok_ssl, sm = pcall(require, "ssl")
        ssl_mod = ok_ssl and sm or false
    end
    local can_ka = (not req.source) and is_https and type(ssl_mod) == "table" and ssl_mod.wrap
        and http and http.request and type(sock) == "table" and (sock.tcp4 or sock.tcp)
        and req.keep_alive ~= false

    local function runWithKeepAlive(skip_pool)
        local state = { sock = nil, pool_key = nil, reused = false, sock_failed = false }
        local req_headers = {}
        for hk, hv in pairs(req.headers or {}) do
            req_headers[hk] = hv
        end
        if not req_headers["Connection"] and not req_headers["connection"] then
            req_headers["Connection"] = "keep-alive"
        end
        local function create_fn()
            local inner = nil
            local cur_bt, cur_tt
            local proxy = {}
            function proxy:settimeout(t, mode)
                if mode == "t" then cur_tt = t else cur_bt = t end
                if inner and inner.settimeout then
                    return inner:settimeout(t, mode)
                end
                return 1
            end
            function proxy:connect(host, port)
                local pkey = tostring(host) .. ":" .. tostring(port)
                state.pool_key = pkey
                local now = (api.now_fn and api.now_fn()) or os.time()
                local entry = (not skip_pool) and api._ka_pool and api._ka_pool[pkey] or nil
                if entry and entry.sock and (now - (entry.last_used or 0)) < 40 then
                    api._ka_pool[pkey] = nil
                    inner = entry.sock
                    state.reused = true
                    if cur_bt and inner.settimeout then pcall(inner.settimeout, inner, cur_bt, "b") end
                    if cur_tt and inner.settimeout then pcall(inner.settimeout, inner, cur_tt, "t") end
                    return 1
                elseif entry then
                    api._ka_pool[pkey] = nil
                    if entry.sock then pcall(entry.sock.close, entry.sock) end
                end
                local ctor = sock.tcp4 or sock.tcp
                local raw, cerr = ctor()
                if not raw then
                    return nil, cerr
                end
                if cur_bt and raw.settimeout then raw:settimeout(cur_bt, "b") end
                if cur_tt and raw.settimeout then raw:settimeout(cur_tt, "t") end
                local cok, cerr2 = raw:connect(host, port)
                if not cok then
                    pcall(raw.close, raw)
                    return nil, cerr2
                end
                local wrapped, werr = ssl_mod.wrap(raw, {
                    mode = "client",
                    protocol = "any",
                    options = { "all", "no_sslv2", "no_sslv3" },
                })
                if not wrapped then
                    pcall(raw.close, raw)
                    return nil, werr
                end
                if wrapped.sni then
                    pcall(wrapped.sni, wrapped, host)
                end
                local hok, herr = wrapped:dohandshake()
                if not hok then
                    pcall(wrapped.close, wrapped)
                    return nil, herr
                end
                inner = wrapped
                if cur_bt and inner.settimeout then pcall(inner.settimeout, inner, cur_bt, "b") end
                if cur_tt and inner.settimeout then pcall(inner.settimeout, inner, cur_tt, "t") end
                return 1
            end
            function proxy:send(chunk, i, j)
                if not inner then state.sock_failed = true; return nil, "closed" end
                local sres, serr, partial = inner:send(chunk, i, j)
                if not sres then state.sock_failed = true end
                return sres, serr, partial
            end
            function proxy:receive(pattern, prefix)
                if not inner then state.sock_failed = true; return nil, "closed" end
                local rres, rerr, partial = inner:receive(pattern, prefix)
                if not rres and rerr ~= "timeout" then state.sock_failed = true end
                return rres, rerr, partial
            end
            function proxy:getstats() return inner and inner.getstats and inner:getstats() or 0, 0, 0 end
            function proxy:setstats(r, s, a) return inner and inner.setstats and inner:setstats(r, s, a) or 1 end
            function proxy:dirty() return inner and inner.dirty and inner:dirty() or false end
            function proxy:getfd() return inner and inner.getfd and inner:getfd() or -1 end
            function proxy:close()
                state.sock = inner
                return 1 -- Defer actual close until status & headers are checked
            end
            return proxy
        end

        local ok, res, code, headers, status = pcall(http.request, {
            url = req.url,
            method = req.method or "GET",
            headers = req_headers,
            sink = req.sink,
            redirect = false,
            create = create_fn,
        })

        local conn_hdr = nil
        if type(headers) == "table" then
            local direct = headers["connection"] or headers["Connection"]
            if direct ~= nil then
                conn_hdr = tostring(direct):lower()
            else
                for hk, hv in pairs(headers) do
                    if tostring(hk):lower() == "connection" then
                        conn_hdr = tostring(hv):lower()
                        break
                    end
                end
            end
        end

        local healthy = ok and res and tonumber(code) ~= nil and not state.sock_failed and conn_hdr ~= "close"
        if state.sock then
            if healthy and state.pool_key and api._ka_pool then
                if api._ka_pool[state.pool_key] and api._ka_pool[state.pool_key].sock ~= state.sock then
                    pcall(api._ka_pool[state.pool_key].sock.close, api._ka_pool[state.pool_key].sock)
                end
                api._ka_pool[state.pool_key] = {
                    sock = state.sock,
                    last_used = (api.now_fn and api.now_fn()) or os.time(),
                }
            else
                pcall(state.sock.close, state.sock)
            end
        end
        return ok, res, code, headers, status, state.reused
    end

    local ok, res, code, headers, status, reused
    if can_ka then
        ok, res, code, headers, status, reused = runWithKeepAlive(false)
        if reused and (not ok or not res or tonumber(code) == nil) then
            ok, res, code, headers, status = runWithKeepAlive(true)
        end
    else
        ok, res, code, headers, status = pcall(client.request, {
            url = req.url,
            method = req.method or "GET",
            headers = req.headers,
            source = req.source,
            sink = req.sink,
            redirect = false,
            protocol = is_https and "any" or nil,
            options = is_https and { "all", "no_sslv2", "no_sslv3" } or nil,
        })
    end

    if orig_tcp then
        sock.tcp = orig_tcp
    end
    if ok_socketutil and socketutil and socketutil.reset_timeout then
        socketutil:reset_timeout()
    end

    if not ok then
        return nil, tostring(res)
    end
    return res, code, headers, status
end

local function getHeaderCaseInsensitive(headers, name)
    if type(headers) ~= "table" then
        return nil
    end
    local target = name:lower()
    local v_exact = headers[target]
    if v_exact ~= nil then
        return v_exact
    end
    if target ~= name and headers[name] ~= nil then
        return headers[name]
    end
    for k, v in pairs(headers) do
        if tostring(k):lower() == target then
            return v
        end
    end
    return nil
end

--- Refresh OAuth 2.0 access token using stored refresh_token.
function DriveAPI:refreshAccessToken()
    local provider = self:getProvider()
    local client_id = Config.trim(self.config:get("client_id"))
    local client_secret = Config.trim(self.config:get("client_secret"))
    local proxy_url = Config.trim(self.config:get("token_proxy_url"))
    local refresh_token = Config.trim(self.config:get("refresh_token"))

    if (client_id == "" and proxy_url == "") or refresh_token == "" then
        return nil, string.format("Missing OAuth client_id or refresh_token. Configure %s in Settings.", Config.getProviderDisplayName(provider))
    end

    local target_url = self:getTokenEndpoint(provider)
    local ctype = "application/x-www-form-urlencoded"
    local body
    if provider == Config.PROVIDERS.GDRIVE and proxy_url ~= "" then
        if not proxy_url:match("^https?://") then
            proxy_url = "https://" .. proxy_url
        end
        target_url = proxy_url
        ctype = "application/json; charset=UTF-8"
        body = json.encode({
            action = "refresh",
            refresh_token = refresh_token,
            client_id = client_id,
        })
    else
        local params = {
            client_id = client_id,
            refresh_token = refresh_token,
            grant_type = "refresh_token",
        }
        if client_secret ~= "" then
            params.client_secret = client_secret
        end
        body = DriveAPI.buildQuery(params)
    end

    local chunks = {}
    local ok, code, _, status = self:_performHttp({
        url = target_url,
        method = "POST",
        headers = {
            ["Content-Type"] = ctype,
            ["Content-Length"] = tostring(#body),
            ["Accept"] = "application/json",
        },
        source = ltn12.source.string(body),
        sink = ltn12.sink.table(chunks),
    })

    if not ok then
        return nil, "Token refresh network error: " .. tostring(code)
    end

    local raw = table.concat(chunks)
    local parsed_ok, decoded = pcall(json.decode, raw)
    if tonumber(code) ~= 200 or not parsed_ok or type(decoded) ~= "table" or not decoded.access_token then
        local msg = (parsed_ok and type(decoded) == "table" and (decoded.error_description or decoded.error))
            or tostring(status or code)
        return nil, "OAuth token refresh failed (" .. tostring(code) .. "): " .. tostring(msg)
    end

    local expires_in = tonumber(decoded.expires_in) or 3600
    local expires_at = self.now_fn() + math.max(60, expires_in - 60)
    self.config:set("access_token", decoded.access_token, true)
    self.config:set("token_expires_at", expires_at, true)
    if decoded.refresh_token and decoded.refresh_token ~= "" then
        self.config:set("refresh_token", decoded.refresh_token, true)
    end
    self.config:flush()
    logger.dbg("GDriveStream: Refreshed OAuth access token for", provider, "expires_in =", expires_in)
    return decoded.access_token
end

--- Exchange a one-time OAuth authorization code (+ PKCE verifier) for tokens.
-- Supports Google Drive, Dropbox, and Microsoft OneDrive.
function DriveAPI:exchangeAuthCode(opts)
    opts = opts or {}
    local provider = Config.normalizeProvider(opts.provider or self:getProvider())
    local client_id = Config.trim(opts.client_id or self.config:get("client_id"))
    local client_secret = Config.trim(opts.client_secret or self.config:get("client_secret"))
    local code = Config.trim(opts.code)
    local verifier = Config.trim(opts.code_verifier)
    local redirect_uri = Config.trim(opts.redirect_uri)

    if client_id == "" or code == "" or redirect_uri == "" then
        return nil, "Missing client_id, authorization code, or redirect_uri."
    end

    local params = {
        client_id = client_id,
        code = code,
        grant_type = "authorization_code",
        redirect_uri = redirect_uri,
    }
    if client_secret ~= "" then
        params.client_secret = client_secret
    end
    if verifier ~= "" then
        params.code_verifier = verifier
    end

    local body = DriveAPI.buildQuery(params)
    local chunks = {}
    local ok, status_code, _, status = self:_performHttp({
        url = self:getTokenEndpoint(provider),
        method = "POST",
        headers = {
            ["Content-Type"] = "application/x-www-form-urlencoded",
            ["Content-Length"] = tostring(#body),
            ["Accept"] = "application/json",
        },
        source = ltn12.source.string(body),
        sink = ltn12.sink.table(chunks),
    })

    if not ok then
        return nil, "OAuth token exchange network error: " .. tostring(status_code)
    end

    local raw = table.concat(chunks)
    local parsed_ok, decoded = pcall(json.decode, raw)
    if tonumber(status_code) ~= 200 or not parsed_ok or type(decoded) ~= "table" or not decoded.access_token then
        local msg = (parsed_ok and type(decoded) == "table" and (decoded.error_description or decoded.error))
            or tostring(status or status_code)
        return nil, "OAuth token exchange failed (" .. tostring(status_code) .. "): " .. tostring(msg)
    end

    if not decoded.refresh_token or decoded.refresh_token == "" then
        return nil, string.format("%s did not return a refresh_token. Ensure offline access is enabled and sign in again.", Config.getProviderDisplayName(provider))
    end

    local expires_in = tonumber(decoded.expires_in) or 3600
    return {
        provider = provider,
        client_id = client_id,
        client_secret = client_secret,
        refresh_token = decoded.refresh_token,
        access_token = decoded.access_token,
        token_expires_at = self.now_fn() + math.max(60, expires_in - 60),
    }
end

--- Return valid OAuth access token (refreshing if expired or forced).
function DriveAPI:getAccessToken(force_refresh)
    local access_token = Config.trim(self.config:get("access_token"))
    local expires_at = tonumber(self.config:get("token_expires_at")) or 0
    local now = self.now_fn()

    if not force_refresh and access_token ~= "" and (expires_at == 0 or now < expires_at) then
        return access_token
    end

    if Config.trim(self.config:get("refresh_token")) ~= "" then
        return self:refreshAccessToken()
    end

    if access_token ~= "" and not force_refresh then
        return access_token
    end
    return nil, "Google Drive OAuth token expired and no refresh_token is configured."
end

--- Build auth headers and query parameter additions based on auth_mode.
function DriveAPI:_prepareAuth(params, force_refresh)
    local mode = self.config:get("auth_mode")
    local headers = {
        ["Accept"] = "application/json",
        ["User-Agent"] = "KOReader-GDriveStream/1.0",
    }
    params = params or {}

    if mode == Config.AUTH_MODES.API_KEY then
        local api_key = Config.trim(self.config:get("api_key"))
        if api_key == "" then
            return nil, nil, "Missing Google Drive API Key."
        end
        params.key = api_key
        return headers, params, nil
    else
        local token, err = self:getAccessToken(force_refresh)
        if not token then
            return nil, nil, err
        end
        headers["Authorization"] = "Bearer " .. token
        return headers, params, nil
    end
end

function DriveAPI:_extractApiError(code, raw_body)
    if ok_json and json and type(raw_body) == "string" and raw_body ~= "" then
        local ok, decoded = pcall(json.decode, raw_body)
        if ok and type(decoded) == "table" and type(decoded.error) == "table" then
            local msg = decoded.error.message or decoded.error.status or tostring(code)
            return "Google Drive API error (" .. tostring(code) .. "): " .. tostring(msg)
        end
    end
    return "Google Drive HTTP error (" .. tostring(code) .. ")"
end

--- Perform a JSON API request with automatic OAuth 401 refresh & retry.
function DriveAPI:requestJson(method, path, params, body_str, content_type, base_override)
    local function attempt(force_refresh)
        local pcopy = {}
        for k, v in pairs(params or {}) do
            pcopy[k] = v
        end
        local headers, final_params, auth_err = self:_prepareAuth(pcopy, force_refresh)
        if not headers then
            return nil, auth_err, 0
        end

        local base = base_override or self.api_base
        local qs = DriveAPI.buildQuery(final_params)
        local url = base .. path .. (qs ~= "" and ("?" .. qs) or "")

        local source = nil
        if body_str then
            headers["Content-Type"] = content_type or "application/json; charset=UTF-8"
            headers["Content-Length"] = tostring(#body_str)
            source = ltn12.source.string(body_str)
        end

        local chunks = {}
        local ok, code = self:_performHttp({
            url = url,
            method = method or "GET",
            headers = headers,
            source = source,
            sink = ltn12.sink.table(chunks),
        })
        if not ok then
            return nil, "Network error: " .. tostring(code), 0
        end

        local raw = table.concat(chunks)
        local status_code = tonumber(code) or 0
        if status_code >= 200 and status_code < 300 then
            if raw == "" then
                return {}, nil, status_code
            end
            local dok, decoded = pcall(json.decode, raw)
            if not dok then
                return nil, "Failed to parse Google Drive JSON response", status_code
            end
            return decoded, nil, status_code
        end

        return nil, self:_extractApiError(status_code, raw), status_code
    end

    local data, err, code = attempt(false)
    if code == 401 and self.config:get("auth_mode") == Config.AUTH_MODES.OAUTH then
        if Config.trim(self.config:get("refresh_token")) ~= "" then
            data, err, code = attempt(true)
        end
    end
    return data, err, code
end

--- Fetch metadata for a single file or folder.
function DriveAPI:getFileMetadata(file_id)
    local provider = self:getProvider()
    if provider == Config.PROVIDERS.DROPBOX then
        return Providers.dropboxGetMetadata(self, file_id, DriveAPI)
    elseif provider == Config.PROVIDERS.ONEDRIVE then
        return Providers.oneDriveGetMetadata(self, file_id, DriveAPI)
    elseif provider == Config.PROVIDERS.WEBDAV then
        return Providers.webdavGetMetadata(self, file_id, DriveAPI)
    end

    local id = Config.trim(file_id)
    if id == "" then
        id = "root"
    end
    local data, err = self:requestJson("GET", "/files/" .. DriveAPI.urlEncode(id), {
        fields = "id,name,mimeType,size,modifiedTime,parents,shortcutDetails",
        supportsAllDrives = "true",
    })
    if not data then
        return nil, err
    end
    return DriveAPI.normalizeItem(data)
end

--- List folders and supported ebook files inside `folder_id`.
function DriveAPI:listFolder(folder_id, page_token)
    local provider = self:getProvider()
    if provider == Config.PROVIDERS.DROPBOX then
        return Providers.dropboxListFolder(self, folder_id, page_token, DriveAPI)
    elseif provider == Config.PROVIDERS.ONEDRIVE then
        return Providers.oneDriveListFolder(self, folder_id, page_token, DriveAPI)
    elseif provider == Config.PROVIDERS.WEBDAV then
        return Providers.webdavListFolder(self, folder_id, page_token, DriveAPI)
    end

    local fid = Config.trim(folder_id)
    if fid == "" then
        fid = "root"
    end
    local q = string.format("'%s' in parents and trashed = false", DriveAPI.escapeDriveQueryLiteral(fid))
    local sort_by = self.config:get("sort_by")
    local order_by = (sort_by == "modified") and "folder,modifiedTime desc,name" or "folder,name"

    local data, err = self:requestJson("GET", "/files", {
        q = q,
        fields = "nextPageToken,files(id,name,mimeType,size,modifiedTime,shortcutDetails)",
        orderBy = order_by,
        pageSize = "100",
        pageToken = page_token or "",
        supportsAllDrives = "true",
        includeItemsFromAllDrives = "true",
    })
    if not data then
        return nil, err
    end

    local show_all = self.config:get("show_all_files") == true
    local items = {}
    for _, raw in ipairs(data.files or {}) do
        if show_all or DriveAPI.isSupportedFile(raw) then
            local norm = DriveAPI.normalizeItem(raw)
            if norm then
                table.insert(items, norm)
            end
        end
    end

    if sort_by ~= "modified" and (not page_token or page_token == "")
        and (not data.nextPageToken or data.nextPageToken == "") then
        DriveAPI.naturalSortItems(items)
    end

    return {
        items = items,
        next_page_token = data.nextPageToken,
    }
end

--- List only subfolders (and folder shortcuts) inside `folder_id` for the folder picker.
function DriveAPI:listSubfolders(folder_id, page_token)
    local provider = self:getProvider()
    if provider ~= Config.PROVIDERS.GDRIVE then
        local res, err = self:listFolder(folder_id, page_token)
        if not res then
            return nil, err
        end
        local folders = {}
        for _, it in ipairs(res.items or {}) do
            if it.is_folder then
                table.insert(folders, it)
            end
        end
        return {
            items = folders,
            next_page_token = res.next_page_token,
        }
    end

    local fid = Config.trim(folder_id)
    if fid == "" then
        fid = "root"
    end
    local q = string.format(
        "'%s' in parents and (mimeType = '%s' or mimeType = '%s') and trashed = false",
        DriveAPI.escapeDriveQueryLiteral(fid),
        DriveAPI.FOLDER_MIME,
        DriveAPI.SHORTCUT_MIME
    )

    local data, err = self:requestJson("GET", "/files", {
        q = q,
        fields = "nextPageToken,files(id,name,mimeType,modifiedTime,shortcutDetails)",
        orderBy = "name",
        pageSize = "100",
        pageToken = page_token or "",
        supportsAllDrives = "true",
        includeItemsFromAllDrives = "true",
    })
    if not data then
        return nil, err
    end

    local items = {}
    for _, raw in ipairs(data.files or {}) do
        local norm = DriveAPI.normalizeItem(raw)
        if norm and norm.is_folder then
            table.insert(items, norm)
        end
    end

    if (not page_token or page_token == "") and (not data.nextPageToken or data.nextPageToken == "") then
        DriveAPI.naturalSortItems(items)
    end

    return {
        items = items,
        next_page_token = data.nextPageToken,
    }
end

--- Search files by name across the cloud source (or inside a specific parent folder if scoped).
function DriveAPI:searchFiles(query_text, parent_folder_id, page_token)
    local q_clean = Config.trim(query_text)
    if q_clean == "" then
        return nil, "Empty search query"
    end

    local provider = self:getProvider()
    if provider == Config.PROVIDERS.DROPBOX then
        return Providers.dropboxSearchFiles(self, q_clean, parent_folder_id, page_token, DriveAPI)
    elseif provider == Config.PROVIDERS.ONEDRIVE then
        return Providers.oneDriveSearchFiles(self, q_clean, parent_folder_id, page_token, DriveAPI)
    elseif provider == Config.PROVIDERS.WEBDAV then
        return Providers.webdavSearchFiles(self, q_clean, parent_folder_id, DriveAPI)
    end

    local escaped = DriveAPI.escapeDriveQueryLiteral(q_clean)
    local q = string.format("name contains '%s' and trashed = false", escaped)
    if parent_folder_id and parent_folder_id ~= "" and parent_folder_id ~= "root" then
        q = string.format("'%s' in parents and %s", DriveAPI.escapeDriveQueryLiteral(parent_folder_id), q)
    end

    local data, err = self:requestJson("GET", "/files", {
        q = q,
        fields = "nextPageToken,files(id,name,mimeType,size,modifiedTime,shortcutDetails)",
        orderBy = "folder,name_natural",
        pageSize = "50",
        pageToken = page_token or "",
        supportsAllDrives = "true",
        includeItemsFromAllDrives = "true",
    })
    if not data then
        return nil, err
    end

    local show_all = self.config:get("show_all_files") == true
    local items = {}
    for _, raw in ipairs(data.files or {}) do
        if show_all or DriveAPI.isSupportedFile(raw) then
            local norm = DriveAPI.normalizeItem(raw)
            if norm then
                table.insert(items, norm)
            end
        end
    end

    return {
        items = items,
        next_page_token = data.nextPageToken,
    }
end

--- Build provider-specific GET/POST request details for streaming or Range reads.
function DriveAPI:_buildTransferRequest(file_meta, force_refresh, range_header)
    local provider = self:getProvider()
    if provider == Config.PROVIDERS.DROPBOX then
        local temp_url, terr = Providers.dropboxGetTemporaryLink(self, file_meta, force_refresh)
        if temp_url then
            local hdrs = {
                ["Accept"] = "*/*",
                ["User-Agent"] = "KOReader-GDriveStream/1.0",
            }
            if range_header then
                hdrs["Range"] = range_header
            end
            return {
                provider = provider,
                url = temp_url,
                orig_host = extractHost(temp_url),
                method = "GET",
                headers = hdrs,
                used_temp_link = true,
            }
        end
        -- Fallback to Dropbox content download endpoint
        local token, auth_err = self:getAccessToken(force_refresh)
        if not token then
            return nil, auth_err or terr
        end
        local path_ref = file_meta.id or file_meta.path or ""
        local hdrs = {
            ["Authorization"] = "Bearer " .. token,
            ["Dropbox-API-Arg"] = Providers.encodeDropboxArgHeader({ path = path_ref }),
            ["Accept"] = "*/*",
            ["User-Agent"] = "KOReader-GDriveStream/1.0",
        }
        if range_header then
            hdrs["Range"] = range_header
        end
        return {
            provider = provider,
            url = Providers.DROPBOX_CONTENT_BASE .. "/files/download",
            orig_host = "content.dropboxapi.com",
            method = "POST",
            headers = hdrs,
        }
    elseif provider == Config.PROVIDERS.ONEDRIVE then
        local token, auth_err = self:getAccessToken(force_refresh)
        if not token then
            return nil, auth_err
        end
        local url = (not force_refresh and file_meta.download_url and file_meta.download_url ~= "")
            and file_meta.download_url
            or (Providers.ONEDRIVE_API_BASE .. "/me/drive/items/" .. DriveAPI.urlEncode(file_meta.id) .. "/content")
        local hdrs = {
            ["Accept"] = "*/*",
            ["User-Agent"] = "KOReader-GDriveStream/1.0",
        }
        if url:find("graph.microsoft.com", 1, true) then
            hdrs["Authorization"] = "Bearer " .. token
        end
        if range_header then
            hdrs["Range"] = range_header
        end
        return {
            provider = provider,
            url = url,
            orig_host = extractHost(url),
            method = "GET",
            headers = hdrs,
            used_temp_link = url ~= (Providers.ONEDRIVE_API_BASE .. "/me/drive/items/" .. DriveAPI.urlEncode(file_meta.id) .. "/content"),
        }
    elseif provider == Config.PROVIDERS.WEBDAV then
        local url, _np, perr = Providers.webdavBuildTarget(self.config, file_meta.id, false)
        if not url then
            return nil, perr
        end
        local hdrs = Providers.webdavAuthHeaders(self.config, { ["Accept"] = "*/*" })
        if range_header then
            hdrs["Range"] = range_header
        end
        return {
            provider = provider,
            url = url,
            orig_host = extractHost(url),
            method = "GET",
            headers = hdrs,
        }
    end

    local params = {}
    local path
    if not range_header and (file_meta.is_gdoc or file_meta.mimeType == DriveAPI.GDOC_MIME) then
        path = "/files/" .. DriveAPI.urlEncode(file_meta.id) .. "/export"
        params.mimeType = "application/epub+zip"
    else
        path = "/files/" .. DriveAPI.urlEncode(file_meta.id)
        params.alt = "media"
        params.supportsAllDrives = "true"
    end
    local headers, final_params, auth_err = self:_prepareAuth(params, force_refresh)
    if not headers then
        return nil, auth_err
    end
    headers["Accept"] = "*/*"
    if range_header then
        headers["Range"] = range_header
    end
    local url = self.api_base .. path .. "?" .. DriveAPI.buildQuery(final_params)
    return {
        provider = provider,
        url = url,
        orig_host = extractHost(url),
        method = "GET",
        headers = headers,
    }
end

--- Internal helper: stream a cloud file (or GDoc->EPUB export) into `target_path`.
function DriveAPI:_streamToPath(file_meta, target_path, max_bytes, on_progress)
    if not file_meta or not file_meta.id or not target_path or target_path == "" then
        return nil, "Invalid file metadata or destination path"
    end

    local provider = self:getProvider()
    local function runStream(force_refresh)
        local req_spec, auth_err = self:_buildTransferRequest(file_meta, force_refresh, nil)
        if not req_spec then
            return nil, auth_err, 0, false
        end

        local url = req_spec.url
        local current_headers = req_spec.headers
        local current_method = req_spec.method or "GET"
        local redirects = 0

        while redirects <= 5 do
            local sink, tracker = RamBuffer.createCappedFileSink(target_path, max_bytes, on_progress)
            if not sink then
                return nil, tracker, 0, req_spec.used_temp_link
            end

            local ok, code, resp_headers = self:_performHttp({
                url = url,
                method = current_method,
                headers = current_headers,
                sink = sink,
                stream = true,
            })

            tracker.close()

            if not ok then
                os.remove(target_path)
                local aborted, reason = tracker.wasAborted()
                if aborted and reason then
                    return nil, reason, 0, req_spec.used_temp_link
                end
                return nil, "Stream network error: " .. tostring(code), 0, req_spec.used_temp_link
            end

            local status_code = tonumber(code) or 0
            if status_code == 301 or status_code == 302 or status_code == 303 or status_code == 307 or status_code == 308 then
                os.remove(target_path)
                local location = getHeaderCaseInsensitive(resp_headers, "location")
                if not location or location == "" then
                    return nil, "Redirect without Location header", status_code, req_spec.used_temp_link
                end
                local next_host = extractHost(location)
                local next_headers = {
                    ["Accept"] = "*/*",
                    ["User-Agent"] = "KOReader-GDriveStream/1.0",
                }
                if isTrustedHost(provider, req_spec.orig_host, next_host) and current_headers["Authorization"] then
                    next_headers["Authorization"] = current_headers["Authorization"]
                end
                url = location
                current_method = "GET"
                current_headers = next_headers
                redirects = redirects + 1
            elseif status_code >= 200 and status_code < 300 then
                local aborted, reason = tracker.wasAborted()
                if aborted then
                    os.remove(target_path)
                    return nil, reason or "Stream aborted", status_code, req_spec.used_temp_link
                end
                local content_len = tonumber(getHeaderCaseInsensitive(resp_headers, "content-length"))
                local written = tracker.getBytesWritten()
                if content_len and max_bytes and max_bytes > 0 and content_len > max_bytes then
                    os.remove(target_path)
                    return nil, "File exceeds safe RAM stream limit (" .. RamBuffer.formatBytes(max_bytes) .. ")", status_code, req_spec.used_temp_link
                end
                if written == 0 then
                    os.remove(target_path)
                    return nil, Config.getProviderDisplayName(provider) .. " returned an empty file", status_code, req_spec.used_temp_link
                end
                return true, written, status_code, req_spec.used_temp_link
            else
                local err_body = ""
                local efh = io.open(target_path, "rb")
                if efh then
                    err_body = efh:read(2048) or ""
                    efh:close()
                end
                os.remove(target_path)
                return nil, self:_extractApiError(status_code, err_body), status_code, req_spec.used_temp_link
            end
        end

        os.remove(target_path)
        return nil, "Too many HTTP redirects while streaming file", 0, req_spec.used_temp_link
    end

    local ok, result_or_err, code, used_temp = runStream(false)
    local should_retry = (not ok) and self.config:get("auth_mode") == Config.AUTH_MODES.OAUTH and (
        (code == 401 and Config.trim(self.config:get("refresh_token")) ~= "")
        or (used_temp and (code == 401 or code == 403 or code == 410))
    )
    if should_retry then
        ok, result_or_err = runStream(true)
    end
    return ok, result_or_err
end

--- Stream a Google Drive file directly into a RAM tmpfs file path with strict byte cap.
-- Never writes anywhere else; deletes partial RAM file on error or cap overflow.
-- Returns: true, bytes_written  OR  nil, error_message
function DriveAPI:streamFileToRam(file_meta, ram_path, max_bytes, on_progress)
    return self:_streamToPath(file_meta, ram_path, max_bytes, on_progress)
end

--- Download a text/ebook file atomically to local device storage (`dest_path`).
-- Rejects folders and audiobooks so audiobooks remain strictly streaming-only.
-- Returns: true, bytes_written  OR  nil, error_message
function DriveAPI:downloadBookToFile(file_meta, dest_path, on_progress)
    if not DriveAPI.isDownloadableBook(file_meta) then
        return nil, "Only text/ebook files can be downloaded (audiobooks are streaming-only)."
    end
    if type(dest_path) ~= "string" or dest_path == "" then
        return nil, "Invalid download destination path"
    end
    local tmp_part = dest_path .. ".part"
    os.remove(tmp_part)
    local ok, bytes_or_err = self:_streamToPath(file_meta, tmp_part, 0, on_progress)
    if not ok then
        os.remove(tmp_part)
        return nil, bytes_or_err
    end
    os.remove(dest_path)
    local renamed, rename_err = os.rename(tmp_part, dest_path)
    if not renamed then
        os.remove(tmp_part)
        return nil, "Failed to finalize downloaded file: " .. tostring(rename_err)
    end
    return true, bytes_or_err
end

--- List every audio file inside a folder (all pages), natural-name ordered.
-- Used to turn a folder into an audiobook playlist across any cloud provider.
function DriveAPI:listAudioTracks(folder_id, max_tracks)
    local limit = max_tracks or 1000
    local provider = self:getProvider()
    if provider ~= Config.PROVIDERS.GDRIVE then
        local tracks = {}
        local token = nil
        repeat
            local res, err = self:listFolder(folder_id, token)
            if not res then
                return nil, err
            end
            for _, norm in ipairs(res.items or {}) do
                if norm and norm.is_audio then
                    table.insert(tracks, norm)
                    if #tracks >= limit then
                        break
                    end
                end
            end
            token = res.next_page_token
        until #tracks >= limit or not token or token == ""
        DriveAPI.naturalSortItems(tracks)
        return tracks
    end

    local fid = Config.trim(folder_id)
    if fid == "" then
        fid = "root"
    end
    local q = string.format("'%s' in parents and trashed = false", DriveAPI.escapeDriveQueryLiteral(fid))
    local tracks = {}
    local token = nil
    repeat
        local data, err = self:requestJson("GET", "/files", {
            q = q,
            fields = "nextPageToken,files(id,name,mimeType,size,modifiedTime,shortcutDetails)",
            orderBy = "folder,name",
            pageSize = "200",
            pageToken = token or "",
            supportsAllDrives = "true",
            includeItemsFromAllDrives = "true",
        })
        if not data then
            return nil, err
        end
        for _, raw in ipairs(data.files or {}) do
            local norm = DriveAPI.normalizeItem(raw)
            if norm and norm.is_audio then
                table.insert(tracks, norm)
                if #tracks >= limit then
                    break
                end
            end
        end
        token = data.nextPageToken
    until #tracks >= limit or not token or token == ""
    DriveAPI.naturalSortItems(tracks)
    return tracks
end

--- Fetch a byte range of a cloud file into a Lua string (memory only; no disk I/O).
-- Returns: { data = string, total = number|nil, eof = bool }  OR  nil, error_message
function DriveAPI:fetchRange(file_meta, start_byte, length)
    if not file_meta or not file_meta.id then
        return nil, "Invalid file metadata"
    end
    start_byte = math.max(0, math.floor(tonumber(start_byte) or 0))
    length = math.max(1, math.floor(tonumber(length) or 262144))
    local last_byte = start_byte + length - 1
    local range_hdr = string.format("bytes=%d-%d", start_byte, last_byte)
    local provider = self:getProvider()

    local function runFetch(force_refresh)
        local req_spec, auth_err = self:_buildTransferRequest(file_meta, force_refresh, range_hdr)
        if not req_spec then
            return nil, auth_err, 0, false
        end

        local url = req_spec.url
        local current_headers = req_spec.headers
        local current_method = req_spec.method or "GET"
        local redirects = 0

        while redirects <= 5 do
            local parts, got, capped = {}, 0, false
            local function sink(chunk, err)
                if chunk == nil then
                    return 1
                end
                if chunk == "" then
                    return 1
                end
                local room = length - got
                if room <= 0 then
                    capped = true
                    return nil, "range-cap"
                end
                if #chunk > room then
                    chunk = chunk:sub(1, room)
                    capped = true
                end
                parts[#parts + 1] = chunk
                got = got + #chunk
                if capped then
                    return nil, "range-cap"
                end
                return 1
            end

            local ok, code, resp_headers = self:_performHttp({
                url = url,
                method = current_method,
                headers = current_headers,
                sink = sink,
                stream = true,
            })

            if not ok and not capped then
                return nil, "Audio stream network error: " .. tostring(code), 0, req_spec.used_temp_link
            end
            local status_code = capped and (tonumber(code) or 200) or (tonumber(code) or 0)

            if status_code == 301 or status_code == 302 or status_code == 303
                or status_code == 307 or status_code == 308 then
                local location = getHeaderCaseInsensitive(resp_headers, "location")
                if not location or location == "" then
                    return nil, "Redirect without Location header", status_code, req_spec.used_temp_link
                end
                local next_headers = {
                    ["Accept"] = "*/*",
                    ["Range"] = current_headers["Range"],
                    ["User-Agent"] = "KOReader-GDriveStream/1.0",
                }
                if isTrustedHost(provider, req_spec.orig_host, extractHost(location)) and current_headers["Authorization"] then
                    next_headers["Authorization"] = current_headers["Authorization"]
                end
                url = location
                current_method = "GET"
                current_headers = next_headers
                redirects = redirects + 1
            elseif status_code == 416 then
                local cr = getHeaderCaseInsensitive(resp_headers, "content-range") or ""
                local total = tonumber(cr:match("/(%d+)%s*$"))
                return { data = "", total = total, eof = true }, nil, status_code, req_spec.used_temp_link
            elseif status_code == 206 or (status_code == 200 and start_byte == 0) then
                local data = table.concat(parts)
                local cr = getHeaderCaseInsensitive(resp_headers, "content-range") or ""
                local total = tonumber(cr:match("/(%d+)%s*$"))
                if not total and status_code == 200 then
                    total = tonumber(getHeaderCaseInsensitive(resp_headers, "content-length"))
                    if capped then
                        total = file_meta.size and file_meta.size > 0 and file_meta.size or nil
                    end
                end
                local known_total = total or (file_meta.size and file_meta.size > 0 and file_meta.size) or nil
                local eof = (#data == 0) or (known_total ~= nil and start_byte + #data >= known_total)
                return { data = data, total = known_total, eof = eof }, nil, status_code, req_spec.used_temp_link
            elseif status_code == 200 then
                return nil, Config.getProviderDisplayName(provider) .. " ignored the Range request; cannot seek this file", status_code, req_spec.used_temp_link
            else
                return nil, self:_extractApiError(status_code, table.concat(parts):sub(1, 2048)), status_code, req_spec.used_temp_link
            end
        end
        return nil, "Too many HTTP redirects while streaming audio", 0, req_spec.used_temp_link
    end

    local res, err, code, used_temp = runFetch(false)
    local should_retry = (not res) and self.config:get("auth_mode") == Config.AUTH_MODES.OAUTH and (
        (code == 401 and Config.trim(self.config:get("refresh_token")) ~= "")
        or (used_temp and (code == 401 or code == 403 or code == 410))
    )
    if should_retry then
        res, err = runFetch(true)
    end
    if not res then
        return nil, err
    end
    return res
end

--- Optional: Read a tiny JSON progress file from cloud app storage.
function DriveAPI:readAppDataJson(filename)
    local provider = self:getProvider()
    if provider == Config.PROVIDERS.WEBDAV or self.config:get("auth_mode") == Config.AUTH_MODES.WEBDAV then
        return Providers.webdavReadSyncJson(self, filename)
    end
    if self.config:get("auth_mode") ~= Config.AUTH_MODES.OAUTH then
        return nil, "Cloud sync requires OAuth or WebDAV mode"
    end
    if provider == Config.PROVIDERS.DROPBOX then
        return Providers.dropboxReadSyncJson(self, filename)
    elseif provider == Config.PROVIDERS.ONEDRIVE then
        return Providers.oneDriveReadSyncJson(self, filename, DriveAPI)
    end

    local q = string.format("name = '%s' and 'appDataFolder' in parents and trashed = false",
        DriveAPI.escapeDriveQueryLiteral(filename))
    local list, err = self:requestJson("GET", "/files", {
        spaces = "appDataFolder",
        q = q,
        fields = "files(id,name,modifiedTime)",
        pageSize = "1",
    })
    if not list then
        return nil, err
    end
    local first = list.files and list.files[1]
    if not first or not first.id then
        return nil, nil -- not found
    end
    local data, derr = self:requestJson("GET", "/files/" .. DriveAPI.urlEncode(first.id), {
        alt = "media",
    })
    if not data then
        return nil, derr
    end
    return data, nil, first.id
end

--- Optional: Save a tiny JSON progress file into cloud app storage.
function DriveAPI:writeAppDataJson(filename, payload_table)
    local provider = self:getProvider()
    local encoded = json.encode(payload_table)
    if provider == Config.PROVIDERS.WEBDAV or self.config:get("auth_mode") == Config.AUTH_MODES.WEBDAV then
        local ok, werr = Providers.webdavWriteSyncJson(self, filename, encoded)
        return ok ~= nil and ok ~= false, werr
    end
    if self.config:get("auth_mode") ~= Config.AUTH_MODES.OAUTH then
        return false, "Cloud sync requires OAuth or WebDAV mode"
    end
    if provider == Config.PROVIDERS.DROPBOX then
        local ok, derr = Providers.dropboxWriteSyncJson(self, filename, encoded)
        return ok ~= nil and ok ~= false, derr
    elseif provider == Config.PROVIDERS.ONEDRIVE then
        return Providers.oneDriveWriteSyncJson(self, filename, encoded, DriveAPI)
    end

    local q = string.format("name = '%s' and 'appDataFolder' in parents and trashed = false",
        DriveAPI.escapeDriveQueryLiteral(filename))
    local list, err = self:requestJson("GET", "/files", {
        spaces = "appDataFolder",
        q = q,
        fields = "files(id)",
        pageSize = "1",
    })
    if not list then
        return false, err
    end
    local existing = list.files and list.files[1]
    if existing and existing.id then
        local _, uerr = self:requestJson(
            "PATCH",
            "/files/" .. DriveAPI.urlEncode(existing.id),
            { uploadType = "media" },
            encoded,
            "application/json; charset=UTF-8",
            self.upload_base
        )
        return uerr == nil, uerr
    end

    local boundary = "gds_boundary_" .. tostring(os.time())
    local meta = json.encode({ name = filename, parents = { "appDataFolder" } })
    local multipart = "--" .. boundary .. "\r\n"
        .. "Content-Type: application/json; charset=UTF-8\r\n\r\n"
        .. meta .. "\r\n"
        .. "--" .. boundary .. "\r\n"
        .. "Content-Type: application/json; charset=UTF-8\r\n\r\n"
        .. encoded .. "\r\n"
        .. "--" .. boundary .. "--"

    local _, cerr = self:requestJson(
        "POST",
        "/files",
        { uploadType = "multipart" },
        multipart,
        "multipart/related; boundary=" .. boundary,
        self.upload_base
    )
    return cerr == nil, cerr
end

--- Upload or update a small text/markdown file in a cloud folder.
function DriveAPI:uploadTextFile(folder_id, filename, content_text, mime_type, existing_file_id)
    local provider = self:getProvider()
    local clean_name = Config.trim(filename or "Highlights.md")
    if clean_name == "" then
        clean_name = "Highlights.md"
    end
    mime_type = mime_type or "text/markdown; charset=UTF-8"
    local body = tostring(content_text or "")

    if provider == Config.PROVIDERS.WEBDAV or self.config:get("auth_mode") == Config.AUTH_MODES.WEBDAV then
        local folder = (folder_id and folder_id ~= "" and folder_id ~= "root") and folder_id or "/"
        local created, werr = Providers.webdavWriteSyncJson(self, clean_name, body, folder)
        if not created then
            return nil, werr, 500
        end
        return created
    end
    if self.config:get("auth_mode") ~= Config.AUTH_MODES.OAUTH then
        return nil, "Uploading notes requires OAuth or WebDAV mode", 400
    end
    if provider == Config.PROVIDERS.DROPBOX then
        local folder = (folder_id and folder_id ~= "" and folder_id ~= "root") and folder_id or ""
        return Providers.dropboxWriteSyncJson(self, clean_name, body, folder)
    elseif provider == Config.PROVIDERS.ONEDRIVE then
        return Providers.oneDriveUploadTextFile(self, folder_id, clean_name, body, mime_type, DriveAPI)
    end

    if existing_file_id and existing_file_id ~= "" then
        local updated, uerr, ucode = self:requestJson(
            "PATCH",
            "/files/" .. DriveAPI.urlEncode(existing_file_id),
            { uploadType = "media" },
            body,
            mime_type,
            self.upload_base
        )
        if not updated then
            return nil, uerr, ucode
        end
        return updated
    end

    local meta_tbl = { name = clean_name }
    local fid = Config.trim(folder_id or "")
    if fid ~= "" and fid ~= "root" then
        meta_tbl.parents = { fid }
    end
    local boundary = "gds_note_" .. tostring(os.time()) .. "_" .. tostring(math.random(100, 999))
    local multipart = "--" .. boundary .. "\r\n"
        .. "Content-Type: application/json; charset=UTF-8\r\n\r\n"
        .. json.encode(meta_tbl) .. "\r\n"
        .. "--" .. boundary .. "\r\n"
        .. "Content-Type: " .. mime_type .. "\r\n\r\n"
        .. body .. "\r\n"
        .. "--" .. boundary .. "--"

    local created, cerr, ccode = self:requestJson(
        "POST",
        "/files",
        { uploadType = "multipart" },
        multipart,
        "multipart/related; boundary=" .. boundary,
        self.upload_base
    )
    if not created then
        return nil, cerr, ccode
    end
    return created
end

return DriveAPI
