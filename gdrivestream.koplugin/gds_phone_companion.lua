-- Phone Audiobook Player & Cross-Device Sync Companion Server for Google Drive Stream.
-- Starts a PIN-protected local HTTP server on Kindle Wi-Fi (with QR code) so a phone browser
-- can stream audiobooks directly, inspect/sync listening positions, bookmarks & finished state
-- over Wi-Fi, or pair 1-scan for away-from-home streaming via the hosted PWA + Drive appDataFolder.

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
local Tags = require("gds_tags")
local WebSetup = require("gds_web_setup")

local PhoneCompanion = {}

PhoneCompanion.HOSTED_PWA_URL = "https://vyasvihaanv-cyber.github.io/gdrivestream.koplugin/"

local PORT_START = 8776
local PORT_END = 8786
local STREAM_CHUNK_CAP = 512 * 1024 -- 512 KB cap per HTTP Range response so Kindle UI never stalls

local MIME_BY_EXT = {
    mp3 = "audio/mpeg",
    m4b = "audio/mp4",
    m4a = "audio/mp4",
    mp4 = "audio/mp4",
    aac = "audio/aac",
    ogg = "audio/ogg",
    oga = "audio/ogg",
    opus = "audio/ogg",
    flac = "audio/flac",
    wav = "audio/wav",
}

local B64_URL_ALPHA = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

function PhoneCompanion.base64UrlEncode(data)
    data = tostring(data or "")
    local out = {}
    local len = #data
    local i = 1
    while i <= len do
        local b1 = data:byte(i) or 0
        local b2 = (i + 1 <= len) and data:byte(i + 1) or nil
        local b3 = (i + 2 <= len) and data:byte(i + 2) or nil
        local n = b1 * 65536 + (b2 or 0) * 256 + (b3 or 0)
        local c1 = math.floor(n / 262144) % 64 + 1
        local c2 = math.floor(n / 4096) % 64 + 1
        local c3 = math.floor(n / 64) % 64 + 1
        local c4 = n % 64 + 1
        out[#out + 1] = B64_URL_ALPHA:sub(c1, c1)
        out[#out + 1] = B64_URL_ALPHA:sub(c2, c2)
        if b2 ~= nil then
            out[#out + 1] = B64_URL_ALPHA:sub(c3, c3)
        end
        if b3 ~= nil then
            out[#out + 1] = B64_URL_ALPHA:sub(c4, c4)
        end
        i = i + 3
    end
    return table.concat(out)
end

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

local function parseQuery(qs)
    local out = {}
    if type(qs) ~= "string" then
        return out
    end
    for pair in qs:gmatch("[^&]+") do
        local k, v = pair:match("^([^=]+)=?(.*)$")
        if k then
            out[urlDecode(k)] = urlDecode(v or "")
        end
    end
    return out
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

function PhoneCompanion:new(opts)
    opts = opts or {}
    local o = {
        config = opts.config,
        api = opts.api,
        progress = opts.progress,
        audio = opts.audio,
        browser = opts.browser,
        plugin_dir = opts.plugin_dir,
        hosted_url = opts.hosted_url or PhoneCompanion.HOSTED_PWA_URL,
        pin = opts.pin or WebSetup.generatePin(),
        server = nil,
        port = nil,
        running = false,
        poll_fn = nil,
        dialog = nil,
        qr_dialog = nil,
        _meta_cache = {},
        _html_cache = nil,
    }
    setmetatable(o, self)
    self.__index = self
    return o
end

function PhoneCompanion:_getAudioConfigAndApi()
    local cfg = self.config
    local api = self.api
    local lib_audio = cfg and cfg.getLibraryFolder and cfg:getLibraryFolder("audiobooks") or nil
    if lib_audio and lib_audio.profile_id and lib_audio.profile_id ~= "" and self.browser and self.browser.getApiForProfile then
        api = self.browser:getApiForProfile(lib_audio.profile_id)
        cfg = (api and api.config) or cfg
    elseif not api and cfg then
        api = DriveAPI:new(cfg)
    end
    return cfg, api, lib_audio
end

function PhoneCompanion:buildPairingData()
    local cfg, _api, lib_audio = self:_getAudioConfigAndApi()
    cfg = cfg or self.config
    local provider = cfg.getProvider and cfg:getProvider() or Config.normalizeProvider(cfg:get("provider"))
    local def_id, def_name = Config.defaultRootForProvider(provider)
    local raw_root = cfg:get("root_folder_id")
    local root_id = (raw_root ~= nil and Config.trim(tostring(raw_root)) ~= "") and raw_root or def_id
    if provider == Config.PROVIDERS.DROPBOX and raw_root == "" then
        root_id = ""
    end
    return {
        v = 1,
        provider = provider,
        auth_mode = cfg:get("auth_mode") or Config.AUTH_MODES.OAUTH,
        client_id = Config.trim(cfg:get("client_id") or ""),
        client_secret = Config.trim(cfg:get("client_secret") or ""),
        token_proxy_url = Config.trim(cfg:get("token_proxy_url") or ""),
        refresh_token = Config.trim(cfg:get("refresh_token") or ""),
        access_token = Config.trim(cfg:get("access_token") or ""),
        token_expires_at = tonumber(cfg:get("token_expires_at")) or 0,
        api_key = Config.trim(cfg:get("api_key") or ""),
        webdav_url = Config.trim(cfg:get("webdav_url") or ""),
        webdav_username = Config.trim(cfg:get("webdav_username") or ""),
        webdav_password = tostring(cfg:get("webdav_password") or ""),
        root_folder_id = root_id,
        root_folder_name = Config.trim(cfg:get("root_folder_name") or "") ~= "" and cfg:get("root_folder_name") or def_name,
        audio_folder_id = lib_audio and lib_audio.id or nil,
        audio_folder_name = lib_audio and lib_audio.name or nil,
        sync_progress_to_drive = self.config:get("sync_progress_to_drive") ~= false,
    }
end

function PhoneCompanion:buildPairingUrl(base_url)
    local b = base_url or self.hosted_url or PhoneCompanion.HOSTED_PWA_URL
    if not ok_json or not json then
        return b
    end
    local encoded = PhoneCompanion.base64UrlEncode(json.encode(self:buildPairingData()))
    return b .. "#pair=" .. encoded
end

function PhoneCompanion:buildStatePayload()
    local sync_payload = (self.progress and self.progress.buildAudioSyncPayload)
        and self.progress:buildAudioSyncPayload()
        or {
            updated_at = os.time(),
            items = self.config:get("audio_progress") or {},
            bookmarks = self.config:get("audio_bookmarks") or {},
            finished_audio = self.config:get("finished_audio") or {},
        }
    local cfg, _api, lib_audio = self:_getAudioConfigAndApi()
    cfg = cfg or self.config
    local provider = cfg.getProvider and cfg:getProvider() or Config.normalizeProvider(cfg:get("provider"))
    local def_id, def_name = Config.defaultRootForProvider(provider)

    local active = nil
    local eng = self.audio
    if eng and eng.currentTrack and eng:currentTrack() then
        local st = eng:getStatus()
        local tracks_summary = {}
        for i, t in ipairs(eng.tracks or {}) do
            tracks_summary[i] = {
                id = t.id,
                name = t.name,
                ext = t.ext,
                size = t.size,
                is_audio = true,
            }
        end
        active = {
            key = eng.key,
            kind = eng.kind or "file",
            folder_id = eng.folder_id,
            title = st.title or eng.title,
            state = st.state,
            track_index = st.track_index,
            track_count = st.track_count,
            track_name = st.track_name,
            track_id = eng:currentTrack().id,
            pos_seconds = math.floor(tonumber(st.pos_seconds) or 0),
            duration_seconds = st.total_seconds and math.floor(tonumber(st.total_seconds) or 0) or nil,
            speed = st.speed or 1.0,
            tracks = tracks_summary,
        }
    end

    local reading_payload = (self.progress and self.progress.buildReadingSyncPayload)
        and self.progress:buildReadingSyncPayload()
        or { books = {}, reading_queue = cfg:get("reading_queue") or {} }

    return {
        ok = true,
        updated_at = os.time(),
        provider = provider,
        auth_mode = cfg:get("auth_mode") or Config.AUTH_MODES.OAUTH,
        root_folder_id = cfg:get("root_folder_id") or def_id,
        root_folder_name = cfg:get("root_folder_name") or def_name,
        library_audio = lib_audio,
        sync_progress_to_drive = self.config:get("sync_progress_to_drive") == true,
        active = active,
        items = sync_payload.items or {},
        bookmarks = sync_payload.bookmarks or {},
        finished_audio = sync_payload.finished_audio or {},
        reading_books = reading_payload.books or {},
        reading_queue = reading_payload.reading_queue or (cfg:get("reading_queue") or {}),
        listening_stats = sync_payload.listening_stats or (cfg.getListeningStats and cfg:getListeningStats() or {}),
    }
end

function PhoneCompanion:_loadHtmlTemplate()
    if self._html_cache then
        return self._html_cache
    end
    local candidates = {}
    if self.plugin_dir and self.plugin_dir ~= "" then
        candidates[#candidates + 1] = self.plugin_dir .. "/phone_player.html"
    end
    candidates[#candidates + 1] = "gdrivestream.koplugin/phone_player.html"
    candidates[#candidates + 1] = "phone_player.html"
    for _, path in ipairs(candidates) do
        local fh = io.open(path, "rb")
        if fh then
            local data = fh:read("*a")
            fh:close()
            if data and #data > 0 then
                self._html_cache = data
                return data
            end
        end
    end
    return nil
end

function PhoneCompanion:_renderHtml()
    local tpl = self:_loadHtmlTemplate()
    local boot_obj = {
        lan_mode = true,
        pin = self.pin,
        pwa_url = self:buildPairingUrl(),
        pairing = self:buildPairingData(),
        state = self:buildStatePayload(),
    }
    local boot_json = (ok_json and json) and json.encode(boot_obj) or "{}"
    -- Escape "</script" inside JSON defensively
    boot_json = boot_json:gsub("</", "<\\/")
    local inject = '<script>window.__GDS_KINDLE_BOOT__=' .. boot_json .. ';</script>\n</head>'

    if tpl then
        if tpl:find("</head>", 1, true) then
            return (tpl:gsub("</head>", function() return inject end, 1))
        end
        return inject .. "\n" .. tpl
    end
    return [[<!DOCTYPE html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>GDriveStream Phone Player</title>]]
        .. inject
        .. [[<body><h2>Google Drive Stream Phone Companion</h2><p>HTML UI bundle not found locally. Open the <a id="pwa" href="#">Away-From-Home PWA</a>.</p><script>document.getElementById("pwa").href=window.__GDS_KINDLE_BOOT__.pwa_url;</script></body></html>]]
end

function PhoneCompanion.parseByteRange(range_header, total_size)
    if type(range_header) ~= "string" or range_header == "" then
        return 0, nil
    end
    local s_str, e_str = range_header:match("[Bb][Yy][Tt][Ee][Ss]=(%d*)%-(%d*)")
    if not s_str and not e_str then
        return 0, nil
    end
    local start_b = tonumber(s_str)
    local end_b = tonumber(e_str)
    if not start_b then
        if end_b and total_size and total_size > 0 then
            start_b = math.max(0, total_size - end_b)
            end_b = total_size - 1
        else
            start_b = 0
        end
    end
    if total_size and total_size > 0 and start_b >= total_size then
        return nil, nil, true -- unsatisfiable
    end
    return start_b, end_b, false
end

function PhoneCompanion:_handleStream(qparams, headers, head_only)
    local file_id = Config.trim(qparams.id or "")
    if file_id == "" then
        return "400 Bad Request", { ["Content-Type"] = "text/plain" }, "Missing file id"
    end
    local _, api = self:_getAudioConfigAndApi()
    if not api then
        return "500 Internal Server Error", { ["Content-Type"] = "text/plain" }, "Drive API unavailable"
    end

    local meta = self._meta_cache[file_id]
    if not meta then
        local fetched, ferr = api:getFileMetadata(file_id)
        if not fetched then
            return "502 Bad Gateway", { ["Content-Type"] = "text/plain" }, tostring(ferr or "Failed to load file metadata")
        end
        meta = fetched
        self._meta_cache[file_id] = meta
    end

    local total = tonumber(meta.size) or nil
    local ext = tostring(meta.ext or ""):lower()
    local ctype = MIME_BY_EXT[ext] or meta.mimeType or "application/octet-stream"
    local range_hdr = headers["range"] or ""
    local start_b, req_end_b, unsat = PhoneCompanion.parseByteRange(range_hdr, total)
    if unsat then
        local rh = {
            ["Content-Type"] = ctype,
            ["Accept-Ranges"] = "bytes",
        }
        if total then
            rh["Content-Range"] = "bytes */" .. tostring(total)
        end
        return "416 Range Not Satisfiable", rh, ""
    end

    if head_only and range_hdr == "" then
        local rh = {
            ["Content-Type"] = ctype,
            ["Accept-Ranges"] = "bytes",
            ["Cache-Control"] = "no-store",
        }
        if total and total > 0 then
            rh["Content-Length"] = tostring(total)
        end
        return "200 OK", rh, "", true
    end

    local want_len = STREAM_CHUNK_CAP
    if req_end_b and req_end_b >= start_b then
        want_len = math.min(STREAM_CHUNK_CAP, (req_end_b - start_b) + 1)
    end
    if total and total > 0 then
        want_len = math.min(want_len, math.max(1, total - start_b))
    end

    local chunk_res, err = api:fetchRange(meta, start_b, want_len)
    if not chunk_res then
        return "502 Bad Gateway", { ["Content-Type"] = "text/plain" }, tostring(err or "Range fetch failed")
    end

    local data = chunk_res.data or ""
    local known_total = chunk_res.total or total
    if known_total and not meta.size then
        meta.size = known_total
    end

    local out_headers = {
        ["Content-Type"] = ctype,
        ["Accept-Ranges"] = "bytes",
        ["Cache-Control"] = "no-store",
    }

    if #data == 0 then
        if known_total then
            out_headers["Content-Range"] = "bytes */" .. tostring(known_total)
        end
        return "416 Range Not Satisfiable", out_headers, ""
    end

    local end_b = start_b + #data - 1
    if known_total and known_total > 0 then
        out_headers["Content-Range"] = string.format("bytes %d-%d/%d", start_b, end_b, known_total)
    else
        out_headers["Content-Range"] = string.format("bytes %d-%d/*", start_b, end_b)
    end
    out_headers["Content-Length"] = tostring(#data)
    return "206 Partial Content", out_headers, head_only and "" or data, head_only
end

function PhoneCompanion:_serveWebAsset(route, head_only)
    local rel = tostring(route or ""):gsub("^/+", "")
    if rel == "" or rel:find("%.%.") or rel:find("\\", 1, true) then
        return nil
    end
    local allowed = rel:match("^vendor/") or rel:match("^icons/")
        or rel == "manifest.json" or rel == "sw.js" or rel == "privacy.html"
    if not allowed then
        return nil
    end
    if not self.plugin_dir or self.plugin_dir == "" then
        return nil
    end
    local full = self.plugin_dir .. "/" .. rel
    local fh = io.open(full, "rb")
    if not fh then
        return "404 Not Found", { ["Content-Type"] = "text/plain; charset=utf-8" }, "Not found"
    end
    local data = fh:read("*a") or ""
    fh:close()
    local ext = (rel:match("%.([A-Za-z0-9]+)$") or ""):lower()
    local mimes = {
        js = "text/javascript; charset=utf-8",
        mjs = "text/javascript; charset=utf-8",
        css = "text/css; charset=utf-8",
        json = "application/json; charset=utf-8",
        html = "text/html; charset=utf-8",
        png = "image/png",
        svg = "image/svg+xml",
        woff = "font/woff",
        woff2 = "font/woff2",
        ttf = "font/ttf",
        cmap = "application/octet-stream",
        bcmap = "application/octet-stream",
        pfb = "application/octet-stream",
    }
    local h = {
        ["Content-Type"] = mimes[ext] or "application/octet-stream",
        ["Content-Length"] = tostring(#data),
        ["Cache-Control"] = "public, max-age=3600",
    }
    return "200 OK", h, head_only and "" or data, head_only
end

function PhoneCompanion:_handleRequest(method, path, headers, body)
    local route, qs = path:match("^([^%?]+)%??(.*)$")
    local qparams = parseQuery(qs)
    local cors = {
        ["Access-Control-Allow-Origin"] = "*",
        ["Access-Control-Allow-Methods"] = "GET, POST, OPTIONS",
        ["Access-Control-Allow-Headers"] = "Content-Type, X-GDS-Pin, Range",
    }

    if method == "OPTIONS" then
        return "204 No Content", cors, ""
    end
    if method == "GET" and route == "/favicon.ico" then
        return "204 No Content", { ["Content-Type"] = "image/x-icon" }, ""
    end

    -- Reader engine, PWA icons and shell files are non-secret static assets.
    -- Serve them without the PIN so module imports and the manifest work.
    if method == "GET" or method == "HEAD" then
        local sh, shdrs, sbody, shhead = self:_serveWebAsset(route, method == "HEAD")
        if sh then
            for k, v in pairs(cors) do shdrs[k] = v end
            return sh, shdrs, sbody, shhead
        end
    end

    if qparams.pin ~= self.pin and (headers["x-gds-pin"] or "") ~= self.pin then
        return "403 Forbidden", { ["Content-Type"] = "text/plain; charset=utf-8" },
            "Invalid or missing PIN. Scan or open the exact Phone Companion URL from your Kindle."
    end

    if method == "GET" and (route == "/" or route == "" or route == "/player") then
        local h = { ["Content-Type"] = "text/html; charset=utf-8" }
        for k, v in pairs(cors) do h[k] = v end
        return "200 OK", h, self:_renderHtml()
    end

    if method == "GET" and route == "/api/state" then
        if qparams.cloud == "1" and self.progress then
            if self.progress.pullAudioIndex then
                pcall(function() self.progress:pullAudioIndex() end)
            end
            if self.progress.pullReadingIndex then
                pcall(function() self.progress:pullReadingIndex() end)
            end
        end
        local h = { ["Content-Type"] = "application/json; charset=utf-8" }
        for k, v in pairs(cors) do h[k] = v end
        return "200 OK", h, (ok_json and json) and json.encode(self:buildStatePayload()) or '{"ok":false}'
    end

    if method == "GET" and route == "/api/pairing" then
        local h = { ["Content-Type"] = "application/json; charset=utf-8" }
        for k, v in pairs(cors) do h[k] = v end
        return "200 OK", h, (ok_json and json) and json.encode({
            ok = true,
            pairing = self:buildPairingData(),
            pwa_url = self:buildPairingUrl(),
        }) or '{"ok":false}'
    end

    if method == "POST" and route == "/api/sync" then
        local h = { ["Content-Type"] = "application/json; charset=utf-8" }
        for k, v in pairs(cors) do h[k] = v end
        if not ok_json or not json then
            return "500 Internal Server Error", h, '{"error":"JSON unavailable"}'
        end
        local ok, payload = pcall(json.decode, body or "")
        if not ok or type(payload) ~= "table" then
            return "400 Bad Request", h, '{"error":"Invalid JSON body"}'
        end
        local stats = { updated = 0, bookmarks = 0, finished = 0 }
        if self.progress and self.progress.mergeRemoteAudioState then
            stats = self.progress:mergeRemoteAudioState(payload)
        end
        if self.progress and self.progress.mergeRemoteReadingState then
            local rstats = self.progress:mergeRemoteReadingState(payload)
            stats.books_updated = rstats.books_updated or 0
            stats.queue_updated = rstats.queue_updated or 0
        end
        if type(payload.listening_stats) == "table" and self.config and self.config.mergeListeningStats then
            self.config:mergeListeningStats(payload.listening_stats)
        end
        if self.config and self.config.flush then
            self.config:flush()
        end
        -- Optionally push merged state up to Cloud AppData in the background/request
        local cloud_synced = false
        if payload.push_cloud ~= false and self.config and self.config:get("sync_progress_to_drive") then
            if self.progress and self.progress.syncAudioIndex then
                local cs = pcall(function()
                    cloud_synced = self.progress:syncAudioIndex() == true
                end)
                if not cs then cloud_synced = false end
            end
            if self.progress and self.progress.syncReadingIndex then
                pcall(function() self.progress:syncReadingIndex() end)
            end
        end
        return "200 OK", h, json.encode({
            ok = true,
            stats = stats,
            cloud_synced = cloud_synced,
            state = self:buildStatePayload(),
        })
    end

    if method == "GET" and route == "/api/list" then
        local h = { ["Content-Type"] = "application/json; charset=utf-8" }
        for k, v in pairs(cors) do h[k] = v end
        local _, api = self:_getAudioConfigAndApi()
        if not api then
            return "500 Internal Server Error", h, '{"error":"Drive API unavailable"}'
        end
        local folder_id = Config.trim(qparams.folder_id or "")
        local page_token = Config.trim(qparams.page_token or "")
        local query = Config.trim(qparams.q or "")
        local items, next_tok, err
        if query ~= "" then
            items, next_tok, err = api:searchFiles(query, page_token ~= "" and page_token or nil)
        else
            if folder_id == "" then
                folder_id = self:buildPairingData().audio_folder_id or self:buildPairingData().root_folder_id
            end
            items, next_tok, err = api:listFolder(folder_id, page_token ~= "" and page_token or nil)
        end
        if not items then
            return "502 Bad Gateway", h, json.encode({ error = tostring(err or "Failed to list Drive folder") })
        end
        for _, it in ipairs(items) do
            self._meta_cache[it.id] = it
        end
        return "200 OK", h, json.encode({
            ok = true,
            folder_id = folder_id,
            files = items,
            nextPageToken = next_tok,
        })
    end

    if method == "GET" and route == "/api/chapters" then
        local h = { ["Content-Type"] = "application/json; charset=utf-8" }
        for k, v in pairs(cors) do h[k] = v end
        local file_id = Config.trim(qparams.id or "")
        if file_id == "" then
            return "400 Bad Request", h, '{"error":"Missing file id"}'
        end
        local _, api = self:_getAudioConfigAndApi()
        if not api then
            return "500 Internal Server Error", h, '{"error":"Drive API unavailable"}'
        end
        local meta = self._meta_cache[file_id] or api:getFileMetadata(file_id)
        if not meta then
            return "404 Not Found", h, '{"error":"File not found"}'
        end
        self._meta_cache[file_id] = meta
        local ext = tostring(meta.ext or ""):lower()
        local chapters = {}
        if Tags.CHAPTER_EXTS[ext] then
            local head_res = api:fetchRange(meta, 0, 128 * 1024)
            local ok_t, parsed = pcall(Tags.load, ext, head_res and head_res.data or nil, meta.size, function(off, len)
                local r = api:fetchRange(meta, off, len)
                return r and r.data or nil
            end)
            if ok_t and type(parsed) == "table" and type(parsed.chapters) == "table" then
                chapters = parsed.chapters
            end
        end
        return "200 OK", h, json.encode({ ok = true, id = file_id, chapters = chapters })
    end

    if method == "GET" and route == "/api/cover" then
        local file_id = Config.trim(qparams.id or "")
        if file_id == "" then
            local h = { ["Content-Type"] = "application/json; charset=utf-8" }
            for k, v in pairs(cors) do h[k] = v end
            return "400 Bad Request", h, '{"error":"Missing file id"}'
        end
        local _, api = self:_getAudioConfigAndApi()
        if not api then
            local h = { ["Content-Type"] = "application/json; charset=utf-8" }
            for k, v in pairs(cors) do h[k] = v end
            return "500 Internal Server Error", h, '{"error":"Drive API unavailable"}'
        end
        local meta = self._meta_cache[file_id] or api:getFileMetadata(file_id)
        if not meta then
            local h = { ["Content-Type"] = "text/plain; charset=utf-8" }
            for k, v in pairs(cors) do h[k] = v end
            return "404 Not Found", h, "File not found"
        end
        self._meta_cache[file_id] = meta
        local ext = tostring(meta.ext or ""):lower()
        local cover = nil
        if Tags.CHAPTER_EXTS[ext] or ext == "aac" then
            local head_res = (ext == "mp3") and api:fetchRange(meta, 0, 256 * 1024) or nil
            local ok_t, parsed = pcall(Tags.load, ext, head_res and head_res.data or nil, meta.size, function(off, len)
                local r = api:fetchRange(meta, off, len)
                return r and r.data or nil
            end)
            if ok_t and type(parsed) == "table" and type(parsed.cover) == "table" and parsed.cover.data and #parsed.cover.data > 0 then
                cover = parsed.cover
            end
        end
        if not cover then
            local h = { ["Content-Type"] = "text/plain; charset=utf-8" }
            for k, v in pairs(cors) do h[k] = v end
            return "404 Not Found", h, "No embedded cover"
        end
        local h = {
            ["Content-Type"] = cover.mime or "image/jpeg",
            ["Cache-Control"] = "public, max-age=86400",
        }
        for k, v in pairs(cors) do h[k] = v end
        return "200 OK", h, cover.data
    end

    if (method == "GET" or method == "HEAD") and route == "/stream" then
        local status, sh, body_out, omit_body = self:_handleStream(qparams, headers, method == "HEAD")
        for k, v in pairs(cors) do sh[k] = v end
        return status, sh, body_out, omit_body
    end

    return "404 Not Found", { ["Content-Type"] = "text/plain; charset=utf-8" }, "Not found"
end

function PhoneCompanion:_sendResponse(client, status_line, headers_map, body, omit_body)
    body = body or ""
    local lines = { "HTTP/1.1 " .. status_line }
    local has_clen = false
    for k, v in pairs(headers_map or {}) do
        if k:lower() == "content-length" then
            has_clen = true
        end
        lines[#lines + 1] = tostring(k) .. ": " .. tostring(v)
    end
    if not has_clen then
        lines[#lines + 1] = "Content-Length: " .. tostring(#body)
    end
    lines[#lines + 1] = "Connection: close"
    lines[#lines + 1] = ""
    lines[#lines + 1] = ""
    client:send(table.concat(lines, "\r\n"))
    if not omit_body and #body > 0 then
        client:send(body)
    end
end

function PhoneCompanion:_acceptOnce()
    if not self.running or not self.server then
        return
    end
    for _ = 1, 6 do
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
            if clen > 0 and clen <= 524288 then
                body = client:receive(clen) or ""
            end
            if method and path then
                local status, hdrs, resp_body, omit_body = self:_handleRequest(method, path, headers, body)
                self:_sendResponse(client, status, hdrs, resp_body, omit_body)
            end
        end
        client:close()
    end
end

function PhoneCompanion:start()
    if not ok_socket or not socket then
        UIManager:show(InfoMessage:new{
            text = _("LuaSocket is unavailable on this device."),
        })
        return false
    end
    if self.audio and self.audio.isActive and self.audio:isActive() and self.audio._saveProgress then
        pcall(function() self.audio:_saveProgress(false) end)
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
            text = _("Could not bind Phone Companion port (8776-8786)."),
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
    local pwa_url = self:buildPairingUrl()

    local function poll()
        if not self.running then
            return
        end
        pcall(function()
            self:_acceptOnce()
        end)
        if self.running then
            UIManager:scheduleIn(0.08, poll)
        end
    end
    self.poll_fn = poll
    UIManager:scheduleIn(0.08, poll)

    local pc = self
    local buttons = {}
    if ok_qr and QRMessage then
        table.insert(buttons, {
            {
                text = _("Show QR: Listen on Same Wi-Fi"),
                callback = function()
                    local ok_dev, Device = pcall(require, "device")
                    local w = ok_dev and Device and Device.screen and Device.screen:getWidth() or nil
                    local h = ok_dev and Device and Device.screen and Device.screen:getHeight() or nil
                    pc.qr_dialog = QRMessage:new{
                        text = url,
                        width = w,
                        height = h,
                    }
                    UIManager:show(pc.qr_dialog)
                end,
            },
        })
        table.insert(buttons, {
            {
                text = _("Show QR: Pair Phone for Anywhere (PWA)"),
                callback = function()
                    local ok_dev, Device = pcall(require, "device")
                    local w = ok_dev and Device and Device.screen and Device.screen:getWidth() or nil
                    local h = ok_dev and Device and Device.screen and Device.screen:getHeight() or nil
                    pc.qr_dialog = QRMessage:new{
                        text = pwa_url,
                        width = w,
                        height = h,
                    }
                    UIManager:show(pc.qr_dialog)
                end,
            },
        })
    end
    table.insert(buttons, {
        {
            text = _("Sync Now with Cloud"),
            callback = function()
                if pc.browser and pc.browser.syncOfflineProgressNow then
                    pc.browser:syncOfflineProgressNow()
                elseif pc.progress and pc.progress.syncAudioIndex then
                    pc.progress:syncAudioIndex()
                end
            end,
        },
        {
            text = _("Stop Phone Server"),
            callback = function()
                pc:stop()
            end,
        },
    })

    local extra = (ip == "127.0.0.1")
        and _("\n\nWarning: Could not detect Kindle Wi-Fi IP (got 127.0.0.1). Connect Wi-Fi first and reopen.")
        or _("\n\nScan/open on your phone to listen directly and 2-way sync positions, bookmarks & finished badges. Use 'Pair Phone for Anywhere (PWA)' to keep listening off Wi-Fi too.")

    self.dialog = ButtonDialog:new{
        title = _("Phone Audiobook Companion running!\n\nOpen on your phone (same Wi-Fi):\n\n")
            .. url .. extra,
        buttons = buttons,
    }
    UIManager:show(self.dialog)
    logger.info("GDriveStream: Phone Companion started at", url)
    return true, url, pwa_url
end

function PhoneCompanion:stop()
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
    logger.info("GDriveStream: Phone Companion stopped")
end

return PhoneCompanion
