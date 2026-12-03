-- Multi-cloud provider implementations (Dropbox, OneDrive, WebDAV)
-- for GDriveStream (gdrivestream.koplugin).
-- Keeps HTTP transport, keep-alive, RAM caps, and token refresh unified via DriveAPI.

local ltn12 = require("ltn12")
local ok_json, json = pcall(require, "rapidjson")
if not ok_json then
    ok_json, json = pcall(require, "json")
end

local Config = require("gds_config")

local Providers = {}

Providers.DROPBOX_API_BASE = "https://api.dropboxapi.com/2"
Providers.DROPBOX_CONTENT_BASE = "https://content.dropboxapi.com/2"
Providers.DROPBOX_TOKEN_URL = "https://api.dropboxapi.com/oauth2/token"

Providers.ONEDRIVE_API_BASE = "https://graph.microsoft.com/v1.0"
Providers.ONEDRIVE_TOKEN_URL = "https://login.microsoftonline.com/common/oauth2/v2.0/token"

local B64_ALPHA = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

function Providers.base64Encode(data)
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
        out[#out + 1] = B64_ALPHA:sub(c1, c1)
        out[#out + 1] = B64_ALPHA:sub(c2, c2)
        out[#out + 1] = b2 and B64_ALPHA:sub(c3, c3) or "="
        out[#out + 1] = b3 and B64_ALPHA:sub(c4, c4) or "="
        i = i + 3
    end
    return table.concat(out)
end

function Providers.urlDecode(s)
    if type(s) ~= "string" then
        return ""
    end
    s = s:gsub("+", " ")
    s = s:gsub("%%(%x%x)", function(hex)
        return string.char(tonumber(hex, 16))
    end)
    return s
end

local ENC_MAP = {}
for b = 0, 255 do
    ENC_MAP[string.char(b)] = string.format("%%%02X", b)
end

local function encodeSegment(seg)
    return (tostring(seg or ""):gsub("([^%w%-_%.~])", ENC_MAP))
end

function Providers.encodeUrlPath(path_str)
    local p = tostring(path_str or "")
    if p == "" or p == "/" then
        return "/"
    end
    local trailing = p:sub(-1) == "/"
    local parts = {}
    for seg in p:gmatch("[^/]+") do
        parts[#parts + 1] = encodeSegment(seg)
    end
    local joined = "/" .. table.concat(parts, "/")
    if trailing and joined ~= "/" then
        joined = joined .. "/"
    end
    return joined
end

function Providers.safeJsonStringAscii(str)
    local s = tostring(str or "")
    local out = { '"' }
    local i = 1
    local len = #s
    while i <= len do
        local b = s:byte(i)
        if b == 34 then
            out[#out + 1] = '\\"'
            i = i + 1
        elseif b == 92 then
            out[#out + 1] = "\\\\"
            i = i + 1
        elseif b == 10 then
            out[#out + 1] = "\\n"
            i = i + 1
        elseif b == 13 then
            out[#out + 1] = "\\r"
            i = i + 1
        elseif b == 9 then
            out[#out + 1] = "\\t"
            i = i + 1
        elseif b < 32 then
            out[#out + 1] = string.format("\\u%04x", b)
            i = i + 1
        elseif b < 128 then
            out[#out + 1] = string.char(b)
            i = i + 1
        else
            -- Decode UTF-8 codepoint into HTTP-header-safe \uXXXX escapes for Dropbox-API-Arg
            local cp = b
            local adv = 1
            if b >= 192 and b < 224 and i + 1 <= len then
                cp = (b - 192) * 64 + (s:byte(i + 1) % 64)
                adv = 2
            elseif b >= 224 and b < 240 and i + 2 <= len then
                cp = ((b - 224) * 4096) + ((s:byte(i + 1) % 64) * 64) + (s:byte(i + 2) % 64)
                adv = 3
            elseif b >= 240 and b < 248 and i + 3 <= len then
                cp = ((b - 240) * 262144) + ((s:byte(i + 1) % 64) * 4096)
                    + ((s:byte(i + 2) % 64) * 64) + (s:byte(i + 3) % 64)
                adv = 4
            end
            if cp <= 0xFFFF then
                out[#out + 1] = string.format("\\u%04x", cp)
            else
                local sub = cp - 0x10000
                local hi = 0xD800 + math.floor(sub / 1024)
                local lo = 0xDC00 + (sub % 1024)
                out[#out + 1] = string.format("\\u%04x\\u%04x", hi, lo)
            end
            i = i + adv
        end
    end
    out[#out + 1] = '"'
    return table.concat(out)
end

function Providers.encodeDropboxArgHeader(tbl)
    local parts = {}
    local keys = {}
    for k in pairs(tbl or {}) do
        keys[#keys + 1] = k
    end
    table.sort(keys)
    for _, k in ipairs(keys) do
        local v = tbl[k]
        local vstr
        if type(v) == "string" then
            vstr = Providers.safeJsonStringAscii(v)
        elseif type(v) == "boolean" then
            vstr = v and "true" or "false"
        elseif type(v) == "number" then
            vstr = tostring(v)
        else
            vstr = json and json.encode(v) or '""'
        end
        parts[#parts + 1] = Providers.safeJsonStringAscii(k) .. ":" .. vstr
    end
    return "{" .. table.concat(parts, ",") .. "}"
end

function Providers.isTrustedRedirectHost(provider, orig_host, next_host)
    if not next_host or next_host == "" then
        return false
    end
    if next_host == "127.0.0.1" or next_host == "localhost" then
        return true
    end
    if provider == Config.PROVIDERS.DROPBOX then
        return next_host == "api.dropboxapi.com" or next_host == "content.dropboxapi.com"
    elseif provider == Config.PROVIDERS.ONEDRIVE then
        return next_host == "graph.microsoft.com" or next_host:sub(-20) == ".graph.microsoft.com"
    elseif provider == Config.PROVIDERS.WEBDAV then
        return orig_host ~= "" and next_host == orig_host
    end
    return next_host == "googleapis.com"
        or next_host:sub(-15) == ".googleapis.com"
        or next_host == "google.com"
        or next_host:sub(-11) == ".google.com"
end

function Providers.getTokenEndpoint(provider, default_google_url)
    if provider == Config.PROVIDERS.DROPBOX then
        return Providers.DROPBOX_TOKEN_URL
    elseif provider == Config.PROVIDERS.ONEDRIVE then
        return Providers.ONEDRIVE_TOKEN_URL
    end
    return default_google_url or "https://oauth2.googleapis.com/token"
end

--------------------------------------------------------------------------------
-- Dropbox API v2
--------------------------------------------------------------------------------

function Providers.normalizeDropboxPath(fid)
    local s = Config.trim(fid or "")
    if s == "" or s == "root" or s == "/" then
        return ""
    end
    if s:sub(1, 3) == "id:" or s:sub(1, 4) == "rev:" or s:sub(1, 3) == "ns:" then
        return s
    end
    if s:sub(1, 1) ~= "/" then
        s = "/" .. s
    end
    return (s:gsub("/+$", ""))
end

function Providers.normalizeDropboxItem(raw, DriveAPI)
    if type(raw) ~= "table" then
        return nil
    end
    local tag = tostring(raw[".tag"] or ""):lower()
    local is_folder = (tag == "folder")
    local name = raw.name or "Untitled"
    local ext = is_folder and "" or DriveAPI.getExtension(name)
    local is_audio = (not is_folder) and DriveAPI.isAudioExt(ext)
    local id = Config.trim(raw.id or "")
    local path_disp = Config.trim(raw.path_display or raw.path_lower or "")
    if id == "" then
        id = path_disp
    end
    return {
        id = id,
        raw_id = raw.id or id,
        path = path_disp ~= "" and path_disp or id,
        name = name,
        mimeType = is_folder and DriveAPI.FOLDER_MIME or (raw.mimeType or ""),
        size = tonumber(raw.size) or 0,
        modifiedTime = raw.server_modified or raw.client_modified or "",
        is_folder = is_folder,
        is_gdoc = false,
        is_shortcut = false,
        is_audio = is_audio or false,
        ext = ext,
        provider = Config.PROVIDERS.DROPBOX,
    }
end

function Providers.dropboxRpc(api, endpoint_path, payload_tbl, base_override)
    local function attempt(force_refresh)
        local token, err = api:getAccessToken(force_refresh)
        if not token then
            return nil, err, 0
        end
        local base = (base_override or Providers.DROPBOX_API_BASE):gsub("/+$", "")
        local body_str = json.encode(payload_tbl or {})
        local chunks = {}
        local ok, code, _, status = api:_performHttp({
            url = base .. endpoint_path,
            method = "POST",
            headers = {
                ["Authorization"] = "Bearer " .. token,
                ["Content-Type"] = "application/json; charset=UTF-8",
                ["Content-Length"] = tostring(#body_str),
                ["Accept"] = "application/json",
                ["User-Agent"] = "KOReader-GDriveStream/1.0",
            },
            source = ltn12.source.string(body_str),
            sink = ltn12.sink.table(chunks),
        })
        if not ok then
            return nil, "Dropbox network error: " .. tostring(code), 0
        end
        local raw = table.concat(chunks)
        local scode = tonumber(code) or 0
        if scode >= 200 and scode < 300 then
            if raw == "" then
                return {}, nil, scode
            end
            local dok, decoded = pcall(json.decode, raw)
            if not dok then
                return nil, "Failed to parse Dropbox JSON response", scode
            end
            return decoded, nil, scode
        end
        local msg = tostring(status or scode)
        if raw ~= "" then
            local eok, edec = pcall(json.decode, raw)
            if eok and type(edec) == "table" and edec.error_summary then
                msg = edec.error_summary
            elseif raw ~= "" then
                msg = raw:sub(1, 200)
            end
        end
        return nil, "Dropbox API error (" .. tostring(scode) .. "): " .. tostring(msg), scode
    end

    local data, err, code = attempt(false)
    if code == 401 and Config.trim(api.config:get("refresh_token")) ~= "" then
        data, err, code = attempt(true)
    end
    return data, err, code
end

function Providers.dropboxGetMetadata(api, file_id, DriveAPI)
    local fid = Providers.normalizeDropboxPath(file_id)
    if fid == "" then
        return {
            id = "",
            name = Config.trim(api.config:get("root_folder_name")) ~= "" and api.config:get("root_folder_name") or "Dropbox",
            mimeType = DriveAPI.FOLDER_MIME,
            size = 0,
            is_folder = true,
            is_gdoc = false,
            is_shortcut = false,
            is_audio = false,
            ext = "",
            provider = Config.PROVIDERS.DROPBOX,
        }
    end
    local data, err = Providers.dropboxRpc(api, "/files/get_metadata", { path = fid })
    if not data then
        return nil, err
    end
    return Providers.normalizeDropboxItem(data, DriveAPI)
end

function Providers.dropboxListFolder(api, folder_id, page_token, DriveAPI)
    local data, err
    if page_token and page_token ~= "" then
        data, err = Providers.dropboxRpc(api, "/files/list_folder/continue", { cursor = page_token })
    else
        local dbx_path = Providers.normalizeDropboxPath(folder_id)
        data, err = Providers.dropboxRpc(api, "/files/list_folder", {
            path = dbx_path,
            include_deleted = false,
            include_media_info = false,
        })
    end
    if not data then
        return nil, err
    end

    local show_all = api.config:get("show_all_files") == true
    local items = {}
    for _, raw in ipairs(data.entries or {}) do
        local norm = Providers.normalizeDropboxItem(raw, DriveAPI)
        if norm and norm.name ~= ".gdrivestream_sync" and (show_all or norm.is_folder or DriveAPI.isSupportedFile(norm)) then
            table.insert(items, norm)
        end
    end

    local sort_by = api.config:get("sort_by")
    local has_more = data.has_more == true and data.cursor and data.cursor ~= ""
    if not page_token and not has_more then
        if sort_by == "modified" then
            table.sort(items, function(a, b)
                if (a.is_folder == true) ~= (b.is_folder == true) then
                    return a.is_folder == true
                end
                return tostring(a.modifiedTime or "") > tostring(b.modifiedTime or "")
            end)
        else
            DriveAPI.naturalSortItems(items)
        end
    end

    return {
        items = items,
        next_page_token = has_more and data.cursor or nil,
    }
end

function Providers.dropboxSearchFiles(api, query_text, parent_folder_id, page_token, DriveAPI)
    local data, err
    if page_token and page_token ~= "" then
        data, err = Providers.dropboxRpc(api, "/files/search/continue_v2", { cursor = page_token })
    else
        local opts = { max_results = 50 }
        local p = Providers.normalizeDropboxPath(parent_folder_id)
        if p ~= "" and p:sub(1, 1) == "/" then
            opts.path = p
        end
        data, err = Providers.dropboxRpc(api, "/files/search_v2", {
            query = query_text,
            options = opts,
        })
    end
    if not data then
        return nil, err
    end

    local show_all = api.config:get("show_all_files") == true
    local items = {}
    for _, m in ipairs(data.matches or {}) do
        local meta = type(m.metadata) == "table" and (m.metadata.metadata or m.metadata) or nil
        local norm = meta and Providers.normalizeDropboxItem(meta, DriveAPI) or nil
        if norm and norm.name ~= ".gdrivestream_sync" and (show_all or norm.is_folder or DriveAPI.isSupportedFile(norm)) then
            table.insert(items, norm)
        end
    end
    local has_more = data.has_more == true and data.cursor and data.cursor ~= ""
    return {
        items = items,
        next_page_token = has_more and data.cursor or nil,
    }
end

function Providers.dropboxGetTemporaryLink(api, file_meta, force_new)
    local path_ref = (type(file_meta) == "table" and (file_meta.id or file_meta.path)) or tostring(file_meta or "")
    if path_ref == "" then
        return nil, "Missing Dropbox file ID"
    end
    api._dbx_link_cache = api._dbx_link_cache or {}
    local now = (api.now_fn and api.now_fn()) or os.time()
    local cached = not force_new and api._dbx_link_cache[path_ref] or nil
    if cached and cached.link and (cached.expires_at or 0) > now then
        return cached.link
    end
    local res, err = Providers.dropboxRpc(api, "/files/get_temporary_link", { path = path_ref })
    if not res or not res.link or res.link == "" then
        return nil, err or "Dropbox temporary link unavailable"
    end
    api._dbx_link_cache[path_ref] = {
        link = res.link,
        expires_at = now + 10800,
    }
    return res.link
end

function Providers.dropboxReadSyncJson(api, filename)
    local clean = Config.trim(filename or "")
    if clean == "" then
        return nil, "Invalid filename"
    end
    local path = "/.gdrivestream_sync/" .. clean
    local function attempt(force_refresh)
        local token, err = api:getAccessToken(force_refresh)
        if not token then
            return nil, err, 0
        end
        local chunks = {}
        local ok, code = api:_performHttp({
            url = Providers.DROPBOX_CONTENT_BASE .. "/files/download",
            method = "POST",
            headers = {
                ["Authorization"] = "Bearer " .. token,
                ["Dropbox-API-Arg"] = Providers.encodeDropboxArgHeader({ path = path }),
                ["Content-Length"] = "0",
                ["User-Agent"] = "KOReader-GDriveStream/1.0",
            },
            sink = ltn12.sink.table(chunks),
        })
        if not ok then
            return nil, "Dropbox sync read error: " .. tostring(code), 0
        end
        local scode = tonumber(code) or 0
        if scode == 409 then
            return nil, nil, 404 -- path not found
        end
        if scode >= 200 and scode < 300 then
            local raw = table.concat(chunks)
            local dok, decoded = pcall(json.decode, raw)
            if not dok then
                return nil, "Invalid sync JSON in Dropbox", scode
            end
            return decoded, nil, scode
        end
        return nil, "Dropbox sync read failed (" .. tostring(scode) .. ")", scode
    end

    local res, err, code = attempt(false)
    if code == 401 and Config.trim(api.config:get("refresh_token")) ~= "" then
        res, err, code = attempt(true)
    end
    return res, err
end

function Providers.dropboxWriteSyncJson(api, filename, encoded_json, folder_override)
    local clean = Config.trim(filename or "")
    if clean == "" then
        return false, "Invalid filename"
    end
    local path = folder_override and (Providers.normalizeDropboxPath(folder_override) .. "/" .. clean)
        or ("/.gdrivestream_sync/" .. clean)
    if path:sub(1, 1) ~= "/" then
        path = "/" .. path
    end

    local function attempt(force_refresh)
        local token, err = api:getAccessToken(force_refresh)
        if not token then
            return nil, err, 0
        end
        local body = tostring(encoded_json or "")
        local chunks = {}
        local ok, code = api:_performHttp({
            url = Providers.DROPBOX_CONTENT_BASE .. "/files/upload",
            method = "POST",
            headers = {
                ["Authorization"] = "Bearer " .. token,
                ["Dropbox-API-Arg"] = Providers.encodeDropboxArgHeader({
                    path = path,
                    mode = "overwrite",
                    mute = true,
                }),
                ["Content-Type"] = "application/octet-stream",
                ["Content-Length"] = tostring(#body),
                ["User-Agent"] = "KOReader-GDriveStream/1.0",
            },
            source = ltn12.source.string(body),
            sink = ltn12.sink.table(chunks),
        })
        if not ok then
            return nil, "Dropbox upload network error: " .. tostring(code), 0
        end
        local scode = tonumber(code) or 0
        if scode >= 200 and scode < 300 then
            local dok, decoded = pcall(json.decode, table.concat(chunks))
            return dok and decoded or { path_display = path }, nil, scode
        end
        return nil, "Dropbox upload error (" .. tostring(scode) .. "): " .. table.concat(chunks):sub(1, 180), scode
    end

    local res, err, code = attempt(false)
    if not res and code == 401 and Config.trim(api.config:get("refresh_token")) ~= "" then
        res, err, code = attempt(true)
    end
    return res, err, code
end

--------------------------------------------------------------------------------
-- Microsoft OneDrive (Microsoft Graph v1.0)
--------------------------------------------------------------------------------

function Providers.normalizeOneDriveItem(raw, DriveAPI)
    if type(raw) ~= "table" then
        return nil
    end
    local remote = type(raw.remoteItem) == "table" and raw.remoteItem or nil
    local id = tostring(raw.id or (remote and remote.id) or "")
    local is_folder = type(raw.folder) == "table" or (remote and type(remote.folder) == "table") or false
    local name = raw.name or (remote and remote.name) or "Untitled"
    local ext = is_folder and "" or DriveAPI.getExtension(name)
    local mime = is_folder and DriveAPI.FOLDER_MIME
        or (type(raw.file) == "table" and raw.file.mimeType)
        or (remote and type(remote.file) == "table" and remote.file.mimeType)
        or ""
    local is_audio = (not is_folder) and (DriveAPI.isAudioExt(ext) or tostring(mime):sub(1, 6) == "audio/")
    return {
        id = id,
        raw_id = raw.id or id,
        name = name,
        mimeType = mime,
        size = tonumber(raw.size) or (remote and tonumber(remote.size)) or 0,
        modifiedTime = raw.lastModifiedDateTime or "",
        download_url = raw["@microsoft.graph.downloadUrl"],
        is_folder = is_folder,
        is_gdoc = false,
        is_shortcut = false,
        is_audio = is_audio or false,
        ext = ext,
        provider = Config.PROVIDERS.ONEDRIVE,
    }
end

function Providers.oneDriveRequest(api, method, path_or_full_url, body_str, content_type)
    local function attempt(force_refresh)
        local token, err = api:getAccessToken(force_refresh)
        if not token then
            return nil, err, 0
        end
        local url = path_or_full_url
        if url:sub(1, 8):lower() ~= "https://" and url:sub(1, 7):lower() ~= "http://" then
            url = Providers.ONEDRIVE_API_BASE .. path_or_full_url
        end
        local current_headers = {
            ["Authorization"] = "Bearer " .. token,
            ["Accept"] = "application/json",
            ["User-Agent"] = "KOReader-GDriveStream/1.0",
        }
        local current_method = method or "GET"
        local current_body = body_str
        if current_body then
            current_headers["Content-Type"] = content_type or "application/json; charset=UTF-8"
            current_headers["Content-Length"] = tostring(#current_body)
        end

        local redirects = 0
        while redirects <= 5 do
            local chunks = {}
            local ok, code, resp_headers = api:_performHttp({
                url = url,
                method = current_method,
                headers = current_headers,
                source = current_body and ltn12.source.string(current_body) or nil,
                sink = ltn12.sink.table(chunks),
            })
            if not ok then
                return nil, "OneDrive network error: " .. tostring(code), 0
            end
            local raw = table.concat(chunks)
            local scode = tonumber(code) or 0
            if scode == 301 or scode == 302 or scode == 303 or scode == 307 or scode == 308 then
                local loc
                for hk, hv in pairs(resp_headers or {}) do
                    if tostring(hk):lower() == "location" then
                        loc = hv
                        break
                    end
                end
                if not loc or loc == "" then
                    return nil, "OneDrive redirect without Location", scode
                end
                local next_host = (tostring(loc):match("^https?://([^/:]+)") or ""):lower()
                local next_headers = {
                    ["Accept"] = "application/json",
                    ["User-Agent"] = "KOReader-GDriveStream/1.0",
                }
                if Providers.isTrustedRedirectHost(Config.PROVIDERS.ONEDRIVE, "graph.microsoft.com", next_host) then
                    next_headers["Authorization"] = current_headers["Authorization"]
                end
                url = loc
                current_method = "GET"
                current_body = nil
                current_headers = next_headers
                redirects = redirects + 1
            elseif scode >= 200 and scode < 300 then
                if raw == "" then
                    return {}, nil, scode
                end
                local dok, decoded = pcall(json.decode, raw)
                if dok then
                    return decoded, nil, scode
                end
                return { _raw = raw }, nil, scode
            else
                local msg = "HTTP " .. tostring(scode)
                local eok, edec = pcall(json.decode, raw)
                if eok and type(edec) == "table" and type(edec.error) == "table" then
                    msg = edec.error.message or edec.error.code or msg
                end
                return nil, "OneDrive API error (" .. tostring(scode) .. "): " .. tostring(msg), scode
            end
        end
        return nil, "OneDrive redirect limit exceeded", 0
    end

    local data, err, code = attempt(false)
    if code == 401 and Config.trim(api.config:get("refresh_token")) ~= "" then
        data, err, code = attempt(true)
    end
    return data, err, code
end

function Providers.oneDriveReadSyncJson(api, filename, DriveAPI)
    local clean = Config.trim(filename or "")
    if clean == "" then
        return nil, "Invalid filename"
    end
    local path = "/me/drive/special/approot:/gdrivestream/" .. DriveAPI.urlEncode(clean) .. ":/content"
    local data, err, code = Providers.oneDriveRequest(api, "GET", path)
    if code == 404 then
        return nil, nil
    end
    if not data then
        return nil, err
    end
    return data
end

function Providers.oneDriveWriteSyncJson(api, filename, encoded_json, DriveAPI)
    local clean = Config.trim(filename or "")
    if clean == "" then
        return false, "Invalid filename"
    end
    local path = "/me/drive/special/approot:/gdrivestream/" .. DriveAPI.urlEncode(clean) .. ":/content"
    local data, err = Providers.oneDriveRequest(api, "PUT", path, tostring(encoded_json or ""), "application/json; charset=UTF-8")
    return data ~= nil, err
end

function Providers.oneDriveUploadTextFile(api, folder_id, filename, body_str, mime_type, DriveAPI)
    local clean = Config.trim(filename or "Highlights.md")
    if clean == "" then
        clean = "Highlights.md"
    end
    local fid = Config.trim(folder_id or "")
    local path
    if fid ~= "" and fid ~= "root" then
        path = "/me/drive/items/" .. DriveAPI.urlEncode(fid) .. ":/" .. DriveAPI.urlEncode(clean) .. ":/content"
    else
        path = "/me/drive/root:/" .. DriveAPI.urlEncode(clean) .. ":/content"
    end
    local data, err, code = Providers.oneDriveRequest(api, "PUT", path, tostring(body_str or ""), mime_type or "text/markdown; charset=UTF-8")
    if not data then
        return nil, err, code
    end
    return data
end

function Providers.oneDriveGetMetadata(api, file_id, DriveAPI)
    local fid = Config.trim(file_id or "")
    local path = (fid == "" or fid == "root")
        and "/me/drive/root?$select=id,name,folder,lastModifiedDateTime"
        or ("/me/drive/items/" .. DriveAPI.urlEncode(fid) .. "?$select=id,name,size,file,folder,remoteItem,lastModifiedDateTime,@microsoft.graph.downloadUrl")
    local data, err = Providers.oneDriveRequest(api, "GET", path)
    if not data then
        return nil, err
    end
    local norm = Providers.normalizeOneDriveItem(data, DriveAPI)
    if (fid == "" or fid == "root") and norm then
        norm.id = "root"
        norm.is_folder = true
        norm.name = norm.name ~= "" and norm.name or "OneDrive"
    end
    return norm
end

function Providers.oneDriveListFolder(api, folder_id, page_token, DriveAPI)
    local path
    if page_token and page_token ~= "" then
        path = page_token
    else
        local fid = Config.trim(folder_id or "")
        local base = (fid == "" or fid == "root")
            and "/me/drive/root/children"
            or ("/me/drive/items/" .. DriveAPI.urlEncode(fid) .. "/children")
        path = base .. "?$top=100&$select=id,name,size,file,folder,remoteItem,lastModifiedDateTime,@microsoft.graph.downloadUrl"
    end

    local data, err = Providers.oneDriveRequest(api, "GET", path)
    if not data then
        return nil, err
    end

    local show_all = api.config:get("show_all_files") == true
    local items = {}
    for _, raw in ipairs(data.value or {}) do
        local norm = Providers.normalizeOneDriveItem(raw, DriveAPI)
        if norm and (show_all or norm.is_folder or DriveAPI.isSupportedFile(norm)) then
            table.insert(items, norm)
        end
    end

    local sort_by = api.config:get("sort_by")
    local next_link = data["@odata.nextLink"]
    if not page_token and (not next_link or next_link == "") then
        if sort_by == "modified" then
            table.sort(items, function(a, b)
                if (a.is_folder == true) ~= (b.is_folder == true) then
                    return a.is_folder == true
                end
                return tostring(a.modifiedTime or "") > tostring(b.modifiedTime or "")
            end)
        else
            DriveAPI.naturalSortItems(items)
        end
    end

    return {
        items = items,
        next_page_token = next_link,
    }
end

function Providers.oneDriveSearchFiles(api, query_text, parent_folder_id, page_token, DriveAPI)
    local path
    if page_token and page_token ~= "" then
        path = page_token
    else
        local escaped = tostring(query_text or ""):gsub("'", "''")
        local fid = Config.trim(parent_folder_id or "")
        local base = (fid == "" or fid == "root")
            and string.format("/me/drive/root/search(q='%s')", DriveAPI.urlEncode(escaped))
            or string.format("/me/drive/items/%s/search(q='%s')", DriveAPI.urlEncode(fid), DriveAPI.urlEncode(escaped))
        path = base .. "?$top=50&$select=id,name,size,file,folder,remoteItem,lastModifiedDateTime,@microsoft.graph.downloadUrl"
    end

    local data, err = Providers.oneDriveRequest(api, "GET", path)
    if not data then
        return nil, err
    end

    local show_all = api.config:get("show_all_files") == true
    local items = {}
    for _, raw in ipairs(data.value or {}) do
        local norm = Providers.normalizeOneDriveItem(raw, DriveAPI)
        if norm and (show_all or norm.is_folder or DriveAPI.isSupportedFile(norm)) then
            table.insert(items, norm)
        end
    end
    return {
        items = items,
        next_page_token = data["@odata.nextLink"],
    }
end

--------------------------------------------------------------------------------
-- WebDAV (Nextcloud, ownCloud, Synology, Koofr, rclone serve webdav, etc.)
--------------------------------------------------------------------------------

local PROPFIND_BODY = '<?xml version="1.0" encoding="utf-8"?>'
    .. '<d:propfind xmlns:d="DAV:">'
    .. "<d:prop><d:displayname/><d:getcontentlength/><d:getcontenttype/><d:getlastmodified/><d:resourcetype/></d:prop>"
    .. "</d:propfind>"

local function xmlUnescape(s)
    s = tostring(s or "")
    s = s:gsub("&amp;", "&")
        :gsub("&lt;", "<")
        :gsub("&gt;", ">")
        :gsub("&quot;", '"')
        :gsub("&apos;", "'")
        :gsub("&#x(%x+);", function(h)
            local cp = tonumber(h, 16)
            return (cp and cp < 128) and string.char(cp) or ""
        end)
        :gsub("&#(%d+);", function(d)
            local cp = tonumber(d, 10)
            return (cp and cp < 128) and string.char(cp) or ""
        end)
    return s
end

local function splitUrlBaseAndPath(base_url)
    local u = Config.trim(base_url or ""):gsub("/+$", "")
    local origin, path = u:match("^(https?://[^/]+)(.*)$")
    if not origin then
        return u, ""
    end
    return origin, (path or "")
end

local function normalizeComparePath(raw_href)
    local h = tostring(raw_href or "")
    h = h:gsub("^https?://[^/]+", "")
    h = Providers.urlDecode(h)
    h = h:gsub("/+$", "")
    if h == "" then
        h = "/"
    end
    return h
end

function Providers.webdavBuildTarget(cfg, folder_or_file_id, is_dir)
    local base_url = Config.trim(cfg:get("webdav_url") or "")
    if base_url == "" then
        return nil, nil, "Missing WebDAV server URL."
    end
    local origin, base_path = splitUrlBaseAndPath(base_url)
    local rel = Config.trim(folder_or_file_id or "")
    if rel == "" or rel == "root" or rel == "/" then
        rel = ""
    elseif rel:sub(1, 1) ~= "/" then
        rel = "/" .. rel
    end
    local full_raw_path = (base_path ~= "" and base_path or "") .. rel
    if full_raw_path == "" then
        full_raw_path = "/"
    end
    local encoded_path = Providers.encodeUrlPath(full_raw_path)
    if is_dir and encoded_path:sub(-1) ~= "/" then
        encoded_path = encoded_path .. "/"
    elseif (not is_dir) and #encoded_path > 1 and encoded_path:sub(-1) == "/" then
        encoded_path = encoded_path:sub(1, -2)
    end
    return origin .. encoded_path, normalizeComparePath(full_raw_path), base_path
end

function Providers.webdavAuthHeaders(cfg, extra)
    local h = {
        ["User-Agent"] = "KOReader-GDriveStream/1.0",
    }
    local user = Config.trim(cfg:get("webdav_username") or "")
    local pass = tostring(cfg:get("webdav_password") or "")
    if user ~= "" or pass ~= "" then
        h["Authorization"] = "Basic " .. Providers.base64Encode(user .. ":" .. pass)
    end
    for k, v in pairs(extra or {}) do
        h[k] = v
    end
    return h
end

function Providers.parseWebDavPropfind(xml_str, base_path_prefix, requested_norm_path, DriveAPI, exclude_self)
    -- Strip XML namespace prefixes cleanly on tag delimiters (e.g., <D:response> -> <response>)
    local cleaned = tostring(xml_str or "")
        :gsub("<(/?)[%w_%-]+:", "<%1")

    local items = {}
    local self_item = nil
    local norm_base_prefix = normalizeComparePath(base_path_prefix or "")
    if norm_base_prefix == "/" then
        norm_base_prefix = ""
    end

    for block in cleaned:gmatch("<[Rr][Ee][Ss][Pp][Oo][Nn][Ss][Ee][^>]*>(.-)</[Rr][Ee][Ss][Pp][Oo][Nn][Ss][Ee]>") do
        local raw_href = block:match("<[Hh][Rr][Ee][Ff][^>]*>(.-)</[Hh][Rr][Ee][Ff]>") or ""
        raw_href = xmlUnescape(Config.trim(raw_href))
        local norm_href = normalizeComparePath(raw_href)

        local is_self = (requested_norm_path ~= nil and norm_href == requested_norm_path)
        local rtype_block = block:match("<[Rr][Ee][Ss][Oo][Uu][Rr][Cc][Ee][Tt][Yy][Pp][Ee][^>]*>(.-)</[Rr][Ee][Ss][Oo][Uu][Rr][Cc][Ee][Tt][Yy][Pp][Ee]>") or ""
        local has_collection = rtype_block:lower():find("collection", 1, true) ~= nil
            or raw_href:sub(-1) == "/"

        local disp = block:match("<[Dd][Ii][Ss][Pp][Ll][Aa][Yy][Nn][Aa][Mm][Ee][^>]*>(.-)</[Dd][Ii][Ss][Pp][Ll][Aa][Yy][Nn][Aa][Mm][Ee]>")
        local name = disp and xmlUnescape(Config.trim(disp)) or ""
        if name == "" then
            local seg = norm_href:match("([^/]+)$")
            name = (seg and seg ~= "") and seg or "WebDAV"
        end

        local clen_str = block:match("<[Gg][Ee][Tt][Cc][Oo][Nn][Tt][Ee][Nn][Tt][Ll][Ee][Nn][Gg][Tt][Hh][^>]*>(%d+)</[Gg][Ee][Tt][Cc][Oo][Nn][Tt][Ee][Nn][Tt][Ll][Ee][Nn][Gg][Tt][Hh]>")
        local size = tonumber(clen_str) or 0
        local ctype = xmlUnescape(Config.trim(block:match("<[Gg][Ee][Tt][Cc][Oo][Nn][Tt][Ee][Nn][Tt][Tt][Yy][Pp][Ee][^>]*>(.-)</[Gg][Ee][Tt][Cc][Oo][Nn][Tt][Ee][Nn][Tt][Tt][Yy][Pp][Ee]>") or ""))
        local lmod = xmlUnescape(Config.trim(block:match("<[Gg][Ee][Tt][Ll][Aa][Ss][Tt][Mm][Oo][Dd][Ii][Ff][Ii][Ee][Dd][^>]*>(.-)</[Gg][Ee][Tt][Ll][Aa][Ss][Tt][Mm][Oo][Dd][Ii][Ff][Ii][Ee][Dd]>") or ""))

        local rel_id = norm_href
        if norm_base_prefix ~= "" and rel_id:sub(1, #norm_base_prefix) == norm_base_prefix then
            local rest = rel_id:sub(#norm_base_prefix + 1)
            if rest == "" then
                rel_id = "/"
            elseif rest:sub(1, 1) == "/" then
                rel_id = rest
            end
        end

        local ext = has_collection and "" or DriveAPI.getExtension(name)
        local is_audio = (not has_collection) and (DriveAPI.isAudioExt(ext) or ctype:lower():sub(1, 6) == "audio/")
        local item = {
            id = rel_id,
            raw_id = rel_id,
            name = name,
            mimeType = has_collection and DriveAPI.FOLDER_MIME or ctype,
            size = size,
            modifiedTime = lmod,
            is_folder = has_collection,
            is_gdoc = false,
            is_shortcut = false,
            is_audio = is_audio or false,
            ext = ext,
            provider = Config.PROVIDERS.WEBDAV,
        }

        if is_self then
            self_item = item
            if not exclude_self then
                table.insert(items, item)
            end
        elseif not exclude_self or norm_href ~= requested_norm_path then
            table.insert(items, item)
        end
    end

    return items, self_item
end

function Providers.webdavPropfind(api, folder_or_file_id, depth, is_dir, DriveAPI)
    local url, norm_req_path, base_path = Providers.webdavBuildTarget(api.config, folder_or_file_id, is_dir)
    if not url then
        return nil, nil, base_path -- error string in 3rd arg
    end
    local chunks = {}
    local ok, code, _, status = api:_performHttp({
        url = url,
        method = "PROPFIND",
        headers = Providers.webdavAuthHeaders(api.config, {
            ["Depth"] = tostring(depth or 1),
            ["Content-Type"] = "application/xml; charset=utf-8",
            ["Content-Length"] = tostring(#PROPFIND_BODY),
            ["Accept"] = "application/xml, text/xml, */*",
        }),
        source = ltn12.source.string(PROPFIND_BODY),
        sink = ltn12.sink.table(chunks),
    })
    if not ok then
        return nil, nil, "WebDAV network error: " .. tostring(code)
    end
    local scode = tonumber(code) or 0
    if scode ~= 207 and (scode < 200 or scode >= 300) then
        return nil, nil, "WebDAV HTTP error (" .. tostring(scode) .. "): " .. tostring(status or "")
    end
    local raw = table.concat(chunks)
    local items, self_item = Providers.parseWebDavPropfind(raw, base_path, norm_req_path, DriveAPI, depth == 1)
    return items, self_item
end

function Providers.webdavGetMetadata(api, file_id, DriveAPI)
    local fid = Config.trim(file_id or "")
    if fid == "" or fid == "root" or fid == "/" then
        return {
            id = "/",
            name = Config.trim(api.config:get("root_folder_name")) ~= "" and api.config:get("root_folder_name") or "WebDAV",
            mimeType = DriveAPI.FOLDER_MIME,
            size = 0,
            is_folder = true,
            is_gdoc = false,
            is_shortcut = false,
            is_audio = false,
            ext = "",
            provider = Config.PROVIDERS.WEBDAV,
        }
    end
    local items, self_item, err = Providers.webdavPropfind(api, fid, 0, false, DriveAPI)
    if err then
        return nil, err
    end
    return self_item or (items and items[1])
end

function Providers.webdavListFolder(api, folder_id, _page_token, DriveAPI)
    local items, _self, err = Providers.webdavPropfind(api, folder_id, 1, true, DriveAPI)
    if not items then
        return nil, err
    end
    local show_all = api.config:get("show_all_files") == true
    local filtered = {}
    for _, item in ipairs(items) do
        -- Filter out hidden metadata directory
        if item.name ~= ".gdrivestream_sync" and (show_all or item.is_folder or DriveAPI.isSupportedFile(item)) then
            table.insert(filtered, item)
        end
    end
    if api.config:get("sort_by") == "modified" then
        table.sort(filtered, function(a, b)
            if (a.is_folder == true) ~= (b.is_folder == true) then
                return a.is_folder == true
            end
            return tostring(a.modifiedTime or "") > tostring(b.modifiedTime or "")
        end)
    else
        DriveAPI.naturalSortItems(filtered)
    end
    return {
        items = filtered,
        next_page_token = nil,
    }
end

function Providers.webdavSearchFiles(api, query_text, parent_folder_id, DriveAPI)
    local q_lower = Config.trim(query_text or ""):lower()
    if q_lower == "" then
        return nil, "Empty search query"
    end
    local start_dir = Config.trim(parent_folder_id or "")
    if start_dir == "" or start_dir == "root" then
        start_dir = "/"
    end
    local queue = { start_dir }
    local visited = { [start_dir] = true }
    local matches = {}
    local dirs_scanned = 0
    local max_dirs = 25

    while #queue > 0 and dirs_scanned < max_dirs do
        local cur = table.remove(queue, 1)
        dirs_scanned = dirs_scanned + 1
        local res, err = Providers.webdavListFolder(api, cur, nil, DriveAPI)
        if not res and dirs_scanned == 1 then
            return nil, err
        end
        if res and res.items then
            for _, it in ipairs(res.items) do
                if tostring(it.name or ""):lower():find(q_lower, 1, true) then
                    table.insert(matches, it)
                end
                if it.is_folder and it.id and not visited[it.id] and (#queue + dirs_scanned) < max_dirs then
                    visited[it.id] = true
                    table.insert(queue, it.id)
                end
            end
        end
    end
    DriveAPI.naturalSortItems(matches)
    return {
        items = matches,
        next_page_token = nil,
    }
end

function Providers.webdavReadSyncJson(api, filename)
    local clean = Config.trim(filename or "")
    if clean == "" then
        return nil, "Invalid filename"
    end
    local url, _np, perr = Providers.webdavBuildTarget(api.config, "/.gdrivestream_sync/" .. clean, false)
    if not url then
        return nil, perr
    end
    local chunks = {}
    local ok, code = api:_performHttp({
        url = url,
        method = "GET",
        headers = Providers.webdavAuthHeaders(api.config, { ["Accept"] = "application/json" }),
        sink = ltn12.sink.table(chunks),
    })
    if not ok then
        return nil, "WebDAV sync read error: " .. tostring(code)
    end
    local scode = tonumber(code) or 0
    if scode == 404 then
        return nil, nil
    end
    if scode < 200 or scode >= 300 then
        return nil, "WebDAV sync HTTP error (" .. tostring(scode) .. ")"
    end
    local dok, decoded = pcall(json.decode, table.concat(chunks))
    if not dok then
        return nil, "Invalid JSON in WebDAV sync file"
    end
    return decoded
end

function Providers.webdavWriteSyncJson(api, filename, encoded_json, folder_override)
    local clean = Config.trim(filename or "")
    if clean == "" then
        return false, "Invalid filename"
    end
    if not folder_override and not api._webdav_sync_dir_ok then
        local dir_url = Providers.webdavBuildTarget(api.config, "/.gdrivestream_sync", true)
        if dir_url then
            local mk_ok, mk_code = api:_performHttp({
                url = dir_url,
                method = "MKCOL",
                headers = Providers.webdavAuthHeaders(api.config, {}),
                sink = ltn12.sink.table({}),
            })
            local mc = tonumber(mk_code) or 0
            if mk_ok and (mc == 201 or mc == 301 or mc == 405 or mc == 200 or mc == 204) then
                api._webdav_sync_dir_ok = true
            end
        end
    end
    local rel = folder_override and ((folder_override:gsub("/+$", "")) .. "/" .. clean)
        or ("/.gdrivestream_sync/" .. clean)
    local url, _np, perr = Providers.webdavBuildTarget(api.config, rel, false)
    if not url then
        return false, perr
    end
    local body = tostring(encoded_json or "")
    local chunks = {}
    local ok, code = api:_performHttp({
        url = url,
        method = "PUT",
        headers = Providers.webdavAuthHeaders(api.config, {
            ["Content-Type"] = "application/json; charset=UTF-8",
            ["Content-Length"] = tostring(#body),
        }),
        source = ltn12.source.string(body),
        sink = ltn12.sink.table(chunks),
    })
    if not ok then
        return false, "WebDAV sync write error: " .. tostring(code)
    end
    local scode = tonumber(code) or 0
    if scode >= 200 and scode < 300 then
        return { id = rel, name = clean }, nil
    end
    return false, "WebDAV write HTTP error (" .. tostring(scode) .. ")"
end

return Providers
