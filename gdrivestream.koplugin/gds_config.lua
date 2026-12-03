-- Configuration, credential storage, and Google Drive URL/ID parsing
-- for Google Drive Stream (gdrivestream.koplugin).

local DataStorage = require("datastorage")
local LuaSettings = require("luasettings")
local logger = require("logger")

local ok_json, json = pcall(require, "rapidjson")
if not ok_json then
    ok_json, json = pcall(require, "json")
end

local Config = {}

Config.AUTH_MODES = {
    OAUTH = "oauth",
    API_KEY = "api_key",
}

Config.DEFAULTS = {
    auth_mode = "oauth",            -- "oauth" (private Drive) or "api_key" (shared folder)
    client_id = "",
    client_secret = "",
    token_proxy_url = "",           -- Optional stateless OAuth broker URL (keeps client_secret off devices)
    refresh_token = "",
    access_token = "",
    token_expires_at = 0,
    api_key = "",
    root_folder_id = "root",        -- "root" for full My Drive, or specific folder ID
    root_folder_name = "My Drive",
    strict_ram_only = true,         -- NEVER write books to flash/user storage
    max_ram_mb = 24,                -- Safety cap for RAM stream buffer (MB)
    ram_headroom_mb = 4,            -- Keep at least this much free in /tmp tmpfs (MB)
    save_progress = true,           -- Preserve tiny reading progress/bookmarks by Drive File ID
    sync_progress_to_drive = false, -- Optional sync of progress to Drive appDataFolder
    reopen_browser_on_close = true, -- Return to Drive browser after closing streamed book
    purge_on_suspend = false,       -- Optionally wipe RAM buffer on sleep
    show_all_files = false,         -- False = show folders + KOReader-supported books + Google Docs
    sort_by = "name",               -- "name" or "modified"
    recent_books = {},              -- Tiny list of recently streamed books (metadata only, never book bytes)

    -- Audiobook streaming (audio bytes only ever live in RAM / a pipe, never on disk)
    audio_player_cmd = "",          -- "" = auto-detect (ffplay, mpg123, mplayer, sox/play); or custom command reading stdin
    audio_buffer_kb = 2048,         -- Max RAM read-ahead buffer (KB)
    audio_prefetch_kb = 2048,       -- RAM-only head of the NEXT audio file kept ready (KB, 0 = off)
    audio_chunk_kb = 256,           -- Size of each HTTP Range request (KB)
    audio_skip_seconds = 30,        -- Skip forward/back step
    audio_rewind_seconds = 10,      -- Auto-rewind when resuming a saved position
    audio_speed = 1.0,              -- Playback speed (needs a player that supports it)
    audio_bitrate_kbps = 64,        -- Fallback bitrate for time estimates when it cannot be detected
    audio_smart_rewind = true,      -- Rewind a few seconds when resuming after a long pause
    audio_bookmarks = {},           -- Named listening positions keyed by audiobook key (numbers/text only)
    audio_progress = {},            -- Tiny listening positions keyed by Drive file/folder ID (numbers only, never audio)
    finished_audio = {},            -- Finished audiobook/track IDs keyed by Drive ID -> timestamp (numbers only)

    -- Library tab folders (virtual Books & Audiobooks folders inside KOReader File Browser home)
    library_show_folders = true,    -- Show Drive Books & Audiobooks folders in KOReader Library tab
    library_books_folder_id = "",   -- Google Drive Folder ID for Library Books folder
    library_books_folder_name = "", -- Display name for Library Books folder
    library_books_profile_id = "",  -- Optional profile ID for Library Books ("" = active profile)
    library_books_hidden = false,   -- Explicit hide flag when user removes default Books folder
    library_audio_folder_id = "",   -- Google Drive Folder ID for Library Audiobooks folder
    library_audio_folder_name = "", -- Display name for Library Audiobooks folder
    library_audio_profile_id = "",  -- Optional profile ID for Library Audiobooks ("" = active profile)
    library_audio_hidden = false,   -- Explicit hide flag when user removes default Audiobooks folder
    library_mount_dir = "",         -- Optional local path override ("" = KOReader home_dir)
    download_dir = "",              -- Optional folder for downloaded ebooks ("" = KOReader home_dir; audiobooks never downloaded)

    -- Downloaded ebooks offline tracking & cleanup (ebooks/text only; audiobooks never downloaded)
    downloaded_books = {},          -- Map of normalized local path -> { file_id, file_name, profile_id, mimeType, ext, size, downloaded_at }
    auto_delete_finished_books = false, -- Optional auto-delete local downloaded ebook once >=98% finished

    -- Bluetooth controls & AVRCP headset buttons
    audio_bt_autoconnect = true,    -- Attempt to enable/reconnect Bluetooth when starting audiobook
    audio_bt_autopause = true,      -- Auto-pause playback if Bluetooth headphones disconnect
    audio_bt_device = "",           -- Preferred Bluetooth device MAC or name ("" = auto)
    audio_bt_avrcp = true,          -- Listen to Bluetooth headset play/pause/skip buttons while playing
    audio_auto_sleep_seconds = 60,  -- Automatically dim & open audio sleep screen after N seconds idle on Now Playing (0 = off)

    -- Multi-account / multi-source Drive profiles
    profiles = {},                  -- Map of profile_id -> { id, name, auth_mode, ... }
    active_profile_id = "default",  -- Active profile ID
}

local SETTINGS_FILENAME = "gdrivestream.lua"
local IMPORT_FILENAMES = {
    "gdrivestream_auth.json",
    "gdrive_auth.json",
}

function Config.getSettingsPath()
    return DataStorage:getSettingsDir() .. "/" .. SETTINGS_FILENAME
end

function Config:new(opts)
    local o = opts or {}
    setmetatable(o, self)
    self.__index = self
    o.settings_path = o.settings_path or Config.getSettingsPath()
    o.store = LuaSettings:open(o.settings_path)
    o:_ensureDefaults()
    o:_ensureDefaultProfile()
    return o
end

function Config:_ensureDefaults()
    local changed = false
    for k, v in pairs(Config.DEFAULTS) do
        if self.store:readSetting(k) == nil then
            if type(v) == "table" then
                self.store:saveSetting(k, {})
            else
                self.store:saveSetting(k, v)
            end
            changed = true
        end
    end
    if changed then
        self.store:flush()
    end
end

function Config:get(key)
    local val = self.store:readSetting(key)
    if val == nil then
        local def = Config.DEFAULTS[key]
        if type(def) == "table" then
            return {}
        end
        return def
    end
    return val
end

function Config:set(key, value, no_flush)
    self.store:saveSetting(key, value)
    if not no_flush then
        self.store:flush()
    end
end

function Config:flush()
    self.store:flush()
end

--- Trim leading and trailing whitespace.
function Config.trim(s)
    if type(s) ~= "string" then
        return ""
    end
    return (s:gsub("^%s+", ""):gsub("%s+$", ""))
end

--- Extract a Google Drive Folder ID from a URL or raw ID string.
-- Accepts:
--   "root" or "" -> "root"
--   "https://drive.google.com/drive/folders/<ID>?usp=sharing"
--   "https://drive.google.com/drive/u/0/folders/<ID>"
--   "https://drive.google.com/open?id=<ID>"
--   "https://drive.google.com/drive/mobile/folders/<ID>"
--   Raw folder ID: "1AbCdEfGhIjKlMnOpQrStUvWxYz_-"
function Config.parseFolderId(input)
    local s = Config.trim(input)
    if s == "" or s:lower() == "root" or s:lower() == "my drive" then
        return "root"
    end

    -- Match /folders/<id>
    local id = s:match("/folders/([%w_%-]+)")
    if id and #id >= 10 then
        return id
    end

    -- Match ?id=<id> or &id=<id>
    id = s:match("[?&]id=([%w_%-]+)")
    if id and #id >= 10 then
        return id
    end

    -- Match raw Drive ID (alphanumeric, -, _)
    if s:match("^[%w_%-]+$") and #s >= 10 then
        return s
    end

    return nil, "Invalid Google Drive folder URL or Folder ID"
end

function Config:isConfigured()
    local mode = self:get("auth_mode")
    if mode == Config.AUTH_MODES.API_KEY then
        local key = Config.trim(self:get("api_key"))
        local folder = Config.trim(self:get("root_folder_id"))
        return key ~= "" and folder ~= "" and folder ~= "root"
    else
        local cid = Config.trim(self:get("client_id"))
        local proxy = Config.trim(self:get("token_proxy_url"))
        local rt = Config.trim(self:get("refresh_token"))
        local at = Config.trim(self:get("access_token"))
        return ((cid ~= "" or proxy ~= "") and rt ~= "") or at ~= ""
    end
end

function Config:getStatusSummary()
    local mode = self:get("auth_mode")
    local folder_id = self:get("root_folder_id")
    local folder_name = self:get("root_folder_name")
    if not self:isConfigured() then
        return "Not connected"
    end
    local target = (folder_id == "root") and "Entire My Drive" or (folder_name ~= "" and folder_name or folder_id)
    if mode == Config.AUTH_MODES.API_KEY then
        return "Shared Folder (" .. target .. ")"
    end
    return "Google Drive OAuth (" .. target .. ")"
end

--- Apply a table of configuration fields (e.g. from JSON import or Wi-Fi portal).
function Config:applyCredentialsTable(tbl)
    if type(tbl) ~= "table" then
        return false, "Invalid credentials payload"
    end

    -- Support nested Google Cloud "installed" or "web" client secret JSON structure
    local nested = tbl.installed or tbl.web
    if type(nested) == "table" then
        if nested.client_id and not tbl.client_id then
            tbl.client_id = nested.client_id
        end
        if nested.client_secret and not tbl.client_secret then
            tbl.client_secret = nested.client_secret
        end
    end

    local mode = Config.trim(tbl.auth_mode or "")
    if mode == "" then
        if Config.trim(tbl.api_key or "") ~= "" and Config.trim(tbl.refresh_token or "") == "" then
            mode = Config.AUTH_MODES.API_KEY
        else
            mode = Config.AUTH_MODES.OAUTH
        end
    end

    if mode ~= Config.AUTH_MODES.OAUTH and mode ~= Config.AUTH_MODES.API_KEY then
        return false, "Unsupported auth_mode: " .. tostring(mode)
    end

    local effective_rt = Config.trim(tbl.refresh_token ~= nil and tbl.refresh_token or self:get("refresh_token"))
    local effective_at = Config.trim(tbl.access_token ~= nil and tbl.access_token or self:get("access_token"))
    if mode == Config.AUTH_MODES.OAUTH and effective_rt == "" and effective_at == "" then
        if tbl.client_id ~= nil then
            self:set("client_id", Config.trim(tbl.client_id), true)
        end
        if tbl.client_secret ~= nil then
            self:set("client_secret", Config.trim(tbl.client_secret), true)
        end
        self:flush()
        return false, "This JSON only has your OAuth Client ID/Secret (client_secret_*.json) — it does NOT contain a Google sign-in token yet.\n\nTo finish signing in:\n1. Open the Wi-Fi Setup page on your phone or PC, load this JSON there, and click 'Sign in with Google', OR\n2. Run tools/gdrive_auth.py on your computer to create gdrivestream_auth.json."
    end

    self:set("auth_mode", mode, true)

    if tbl.client_id ~= nil then
        self:set("client_id", Config.trim(tbl.client_id), true)
    end
    if tbl.client_secret ~= nil then
        self:set("client_secret", Config.trim(tbl.client_secret), true)
    end
    if tbl.token_proxy_url ~= nil then
        self:set("token_proxy_url", Config.trim(tbl.token_proxy_url), true)
    end
    if tbl.refresh_token ~= nil then
        self:set("refresh_token", Config.trim(tbl.refresh_token), true)
        -- Reset cached access token when refresh token changes unless explicitly provided
        if tbl.access_token == nil then
            self:set("access_token", "", true)
            self:set("token_expires_at", 0, true)
        end
    end
    if tbl.access_token ~= nil then
        self:set("access_token", Config.trim(tbl.access_token), true)
        self:set("token_expires_at", tonumber(tbl.token_expires_at) or 0, true)
    end
    if tbl.api_key ~= nil then
        self:set("api_key", Config.trim(tbl.api_key), true)
    end

    local raw_folder = tbl.root_folder_id or tbl.folder_id or tbl.folder_url
    if raw_folder ~= nil then
        local parsed, err = Config.parseFolderId(raw_folder)
        if not parsed then
            return false, err
        end
        self:set("root_folder_id", parsed, true)
        if tbl.root_folder_name and Config.trim(tbl.root_folder_name) ~= "" then
            self:set("root_folder_name", Config.trim(tbl.root_folder_name), true)
        elseif parsed == "root" then
            self:set("root_folder_name", "My Drive", true)
        else
            self:set("root_folder_name", "Linked Folder", true)
        end
    end

    if tbl.max_ram_mb ~= nil then
        local mb = tonumber(tbl.max_ram_mb)
        if mb and mb >= 4 and mb <= 512 then
            self:set("max_ram_mb", math.floor(mb), true)
        end
    end
    if tbl.sync_progress_to_drive ~= nil then
        self:set("sync_progress_to_drive", not not tbl.sync_progress_to_drive, true)
    end

    self:flush()
    self:syncActiveToProfile(tbl.profile_name)
    return true
end

--- Search standard KOReader directories for an auth JSON file and import it.
function Config:importCredentialsFromDisk(plugin_dir)
    if not ok_json or not json then
        return false, "JSON parser unavailable"
    end

    local search_dirs = {
        DataStorage:getSettingsDir(),
        DataStorage:getDataDir(),
    }
    if plugin_dir and plugin_dir ~= "" then
        table.insert(search_dirs, plugin_dir)
    end

    for _, dir in ipairs(search_dirs) do
        for _, fname in ipairs(IMPORT_FILENAMES) do
            local path = dir .. "/" .. fname
            local fh = io.open(path, "r")
            if fh then
                local raw = fh:read("*a")
                fh:close()
                local ok, decoded = pcall(json.decode, raw)
                if not ok or type(decoded) ~= "table" then
                    return false, "Invalid JSON in " .. path
                end
                local applied, err = self:applyCredentialsTable(decoded)
                if not applied then
                    return false, err
                end
                logger.info("GDriveStream: Imported credentials from", path)
                return true, path
            end
        end
    end

    return false, "No gdrivestream_auth.json found in koreader/settings/, koreader/, or plugin folder."
end

--- Record a recently streamed book (metadata ONLY — never book content).
function Config:recordRecentBook(file_meta, percent_finished)
    if not file_meta or not file_meta.id then
        return
    end
    local recents = self:get("recent_books")
    if type(recents) ~= "table" then
        recents = {}
    end

    local filtered = {}
    for _, item in ipairs(recents) do
        if item.id ~= file_meta.id then
            table.insert(filtered, item)
        end
    end

    table.insert(filtered, 1, {
        id = file_meta.id,
        name = file_meta.name or "Untitled",
        mimeType = file_meta.mimeType or "",
        size = tonumber(file_meta.size) or 0,
        ext = file_meta.ext or "",
        is_gdoc = not not file_meta.is_gdoc,
        percent_finished = percent_finished,
        last_opened = os.time(),
    })

    while #filtered > 25 do
        table.remove(filtered)
    end

    self:set("recent_books", filtered)
end

--- Saved listening position for an audiobook (Drive file ID or folder ID). Metadata only.
function Config:getAudioProgress(key)
    local all = self:get("audio_progress")
    if type(all) ~= "table" or not key then
        return nil
    end
    return all[key]
end

function Config:saveAudioProgress(key, rec)
    if not key or type(rec) ~= "table" then
        return
    end
    local all = self:get("audio_progress")
    if type(all) ~= "table" then
        all = {}
    end
    local ts = tonumber(rec.updated_at or rec.updated) or os.time()
    rec.updated = ts
    rec.updated_at = ts
    all[key] = rec
    -- Keep at most 40 entries (drop least recently updated)
    local keys = {}
    for k, v in pairs(all) do
        table.insert(keys, { k = k, t = type(v) == "table" and (v.updated_at or v.updated or 0) or 0 })
    end
    if #keys > 40 then
        table.sort(keys, function(a, b) return a.t > b.t end)
        for i = 41, #keys do
            all[keys[i].k] = nil
        end
    end
    self:set("audio_progress", all)
end

--- Audiobook bookmarks (metadata only). Newest last; capped per audiobook.
function Config:getAudioBookmarks(key)
    local all = self:get("audio_bookmarks")
    if type(all) ~= "table" or not key or type(all[key]) ~= "table" then
        return {}
    end
    return all[key]
end

function Config:addAudioBookmark(key, bm)
    if not key or type(bm) ~= "table" then
        return nil
    end
    local all = self:get("audio_bookmarks")
    if type(all) ~= "table" then
        all = {}
    end
    local list = type(all[key]) == "table" and all[key] or {}
    bm.created_at = bm.created_at or os.time()
    table.insert(list, bm)
    while #list > 50 do
        table.remove(list, 1)
    end
    all[key] = list
    self:set("audio_bookmarks", all)
    return #list
end

function Config:removeAudioBookmark(key, idx)
    local all = self:get("audio_bookmarks")
    if type(all) ~= "table" or not key or type(all[key]) ~= "table" or not all[key][idx] then
        return false
    end
    table.remove(all[key], idx)
    if #all[key] == 0 then
        all[key] = nil
    end
    self:set("audio_bookmarks", all)
    return true
end

function Config:clearAudioProgress(key)
    local all = self:get("audio_progress")
    if type(all) == "table" and key and all[key] ~= nil then
        all[key] = nil
        self:set("audio_progress", all)
    end
end

function Config:markAudioFinished(id)
    if not id or id == "" then
        return false
    end
    local all = self:get("finished_audio")
    if type(all) ~= "table" then
        all = {}
    end
    all[id] = os.time()
    local count = 0
    local oldest_k, oldest_t
    for k, ts in pairs(all) do
        count = count + 1
        local n = tonumber(ts) or 0
        if not oldest_t or n < oldest_t then
            oldest_k, oldest_t = k, n
        end
    end
    if count > 200 and oldest_k then
        all[oldest_k] = nil
    end
    self:set("finished_audio", all)
    return true
end

function Config:isAudioFinished(id)
    if not id or id == "" then
        return false
    end
    local all = self:get("finished_audio")
    return type(all) == "table" and all[id] ~= nil
end

function Config:clearAudioFinished(id)
    local all = self:get("finished_audio")
    if type(all) == "table" and id and all[id] ~= nil then
        all[id] = nil
        self:set("finished_audio", all)
        return true
    end
    return false
end

--- Recently listened audiobooks, newest first: list of { key, rec }.
function Config:listRecentAudio()
    local all = self:get("audio_progress")
    local out = {}
    if type(all) == "table" then
        for k, v in pairs(all) do
            if type(v) == "table" then
                table.insert(out, { key = k, rec = v })
            end
        end
    end
    table.sort(out, function(a, b)
        return (a.rec.updated_at or a.rec.updated or 0) > (b.rec.updated_at or b.rec.updated or 0)
    end)
    return out
end

function Config:updateRecentProgress(file_id, percent_finished)
    if not file_id then
        return
    end
    local recents = self:get("recent_books")
    if type(recents) ~= "table" then
        return
    end
    for _, item in ipairs(recents) do
        if item.id == file_id then
            if percent_finished ~= nil and item.percent_finished == percent_finished then
                return
            end
            item.percent_finished = percent_finished
            item.last_opened = os.time()
            self:set("recent_books", recents)
            return
        end
    end
end

--------------------------------------------------------------------------------
-- Downloaded Offline Ebooks Tracking (text/ebooks only; never audiobooks)
--------------------------------------------------------------------------------

local function normLocalPath(p)
    local s = Config.trim(p or "")
    if s ~= "/" then
        s = s:gsub("/+$", "")
    end
    return s
end

function Config:trackDownloadedBook(local_path, meta)
    local clean = normLocalPath(local_path)
    if clean == "" or type(meta) ~= "table" or not meta.file_id or meta.file_id == "" then
        return false
    end
    local map = self:get("downloaded_books")
    if type(map) ~= "table" then
        map = {}
    end
    map[clean] = {
        file_id = tostring(meta.file_id),
        file_name = tostring(meta.file_name or ""),
        profile_id = Config.trim(meta.profile_id or ""),
        mimeType = tostring(meta.mimeType or ""),
        ext = tostring(meta.ext or ""),
        size = tonumber(meta.size) or 0,
        downloaded_at = tonumber(meta.downloaded_at) or os.time(),
    }
    self:set("downloaded_books", map)
    return true
end

function Config:getDownloadedBook(local_path)
    local clean = normLocalPath(local_path)
    if clean == "" then
        return nil
    end
    local map = self:get("downloaded_books")
    if type(map) ~= "table" then
        return nil
    end
    return map[clean]
end

function Config:findDownloadedPathByFileId(file_id)
    if not file_id or file_id == "" then
        return nil
    end
    local map = self:get("downloaded_books")
    if type(map) ~= "table" then
        return nil
    end
    for path, rec in pairs(map) do
        if type(rec) == "table" and rec.file_id == file_id then
            return path, rec
        end
    end
    return nil
end

function Config:untrackDownloadedBook(local_path)
    local clean = normLocalPath(local_path)
    if clean == "" then
        return false
    end
    local map = self:get("downloaded_books")
    if type(map) ~= "table" or map[clean] == nil then
        return false
    end
    map[clean] = nil
    self:set("downloaded_books", map)
    return true
end

function Config:listDownloadedBooks()
    local map = self:get("downloaded_books")
    local out = {}
    if type(map) == "table" then
        for path, rec in pairs(map) do
            if type(rec) == "table" and rec.file_id then
                table.insert(out, { path = path, rec = rec })
            end
        end
    end
    table.sort(out, function(a, b)
        return (a.rec.downloaded_at or 0) > (b.rec.downloaded_at or 0)
    end)
    return out
end

--------------------------------------------------------------------------------
-- Multi-Account / Multi-Source Drive Profiles
--------------------------------------------------------------------------------

local PROFILE_FIELDS = {
    "auth_mode",
    "client_id",
    "client_secret",
    "token_proxy_url",
    "refresh_token",
    "access_token",
    "token_expires_at",
    "api_key",
    "root_folder_id",
    "root_folder_name",
}

local function copyProfileFieldsFromConfig(cfg, existing)
    local out = {}
    if type(existing) == "table" then
        for k, v in pairs(existing) do
            out[k] = v
        end
    end
    for _, k in ipairs(PROFILE_FIELDS) do
        out[k] = cfg:get(k)
    end
    return out
end

local function isProfileConfigured(p)
    if type(p) ~= "table" then
        return false
    end
    if p.auth_mode == Config.AUTH_MODES.API_KEY then
        local key = Config.trim(p.api_key)
        local folder = Config.trim(p.root_folder_id)
        return key ~= "" and folder ~= "" and folder ~= "root"
    end
    local cid = Config.trim(p.client_id)
    local proxy = Config.trim(p.token_proxy_url)
    local rt = Config.trim(p.refresh_token)
    local at = Config.trim(p.access_token)
    return ((cid ~= "" or proxy ~= "") and rt ~= "") or at ~= ""
end

function Config:getActiveProfileId()
    local pid = Config.trim(self:get("active_profile_id") or "")
    return pid ~= "" and pid or "default"
end

function Config:_ensureDefaultProfile()
    local profiles = self:get("profiles")
    if type(profiles) ~= "table" then
        profiles = {}
    end
    local aid = self:getActiveProfileId()
    if type(profiles[aid]) ~= "table" then
        if self:isConfigured() or next(profiles) == nil then
            local p = copyProfileFieldsFromConfig(self, nil)
            p.id = aid
            p.name = (aid == "default") and "Default Drive" or aid
            profiles[aid] = p
            self:set("profiles", profiles, true)
            self:set("active_profile_id", aid, true)
            self:flush()
        end
    end
end

function Config:getProfile(profile_id)
    local pid = Config.trim(profile_id or "")
    if pid == "" then
        pid = self:getActiveProfileId()
    end
    local profiles = self:get("profiles")
    if type(profiles) ~= "table" then
        return nil
    end
    if pid == self:getActiveProfileId() then
        self:syncActiveToProfile()
        profiles = self:get("profiles")
    end
    return profiles[pid]
end

function Config:syncActiveToProfile(optional_name)
    local aid = self:getActiveProfileId()
    local profiles = self:get("profiles")
    if type(profiles) ~= "table" then
        profiles = {}
    end
    local existing = type(profiles[aid]) == "table" and profiles[aid] or nil
    local clean_name = Config.trim(optional_name or "")
    local expected_name = (clean_name ~= "" and clean_name)
        or (existing and Config.trim(existing.name or "") ~= "" and existing.name)
        or ((aid == "default") and "Default Drive" or aid)

    if existing and existing.id == aid and existing.name == expected_name then
        local changed = false
        for _, k in ipairs(PROFILE_FIELDS) do
            if existing[k] ~= self:get(k) then
                changed = true
                break
            end
        end
        if not changed then
            return existing
        end
    end

    local updated = copyProfileFieldsFromConfig(self, existing)
    updated.id = aid
    updated.name = expected_name
    profiles[aid] = updated
    self:set("profiles", profiles, true)
    self:flush()
    return updated
end

function Config:listProfiles()
    self:syncActiveToProfile()
    local aid = self:getActiveProfileId()
    local profiles = self:get("profiles")
    local out = {}
    if type(profiles) == "table" then
        for pid, p in pairs(profiles) do
            if type(p) == "table" then
                table.insert(out, {
                    id = pid,
                    name = (p.name and p.name ~= "") and p.name or pid,
                    auth_mode = p.auth_mode or Config.AUTH_MODES.OAUTH,
                    root_folder_id = p.root_folder_id or "root",
                    root_folder_name = p.root_folder_name or "My Drive",
                    is_active = (pid == aid),
                    is_configured = isProfileConfigured(p),
                })
            end
        end
    end
    table.sort(out, function(a, b)
        if a.id == "default" and b.id ~= "default" then return true end
        if b.id == "default" and a.id ~= "default" then return false end
        return tostring(a.name):lower() < tostring(b.name):lower()
    end)
    return out
end

function Config:saveAsProfile(name, profile_id)
    local clean_name = Config.trim(name or "")
    local profiles = self:get("profiles")
    if type(profiles) ~= "table" then
        profiles = {}
    end
    local pid = Config.trim(profile_id or "")
    if pid == "" then
        local idx = 1
        while profiles["profile_" .. tostring(idx)] ~= nil do
            idx = idx + 1
        end
        pid = "profile_" .. tostring(idx)
    end
    local p = copyProfileFieldsFromConfig(self, profiles[pid])
    p.id = pid
    p.name = clean_name ~= "" and clean_name or pid
    profiles[pid] = p
    self:set("profiles", profiles, true)
    self:set("active_profile_id", pid, true)
    self:flush()
    return pid
end

function Config:switchProfile(profile_id)
    local pid = Config.trim(profile_id or "")
    if pid == "" then
        return false, "Missing profile ID"
    end
    local profiles = self:get("profiles")
    if type(profiles) ~= "table" or type(profiles[pid]) ~= "table" then
        return false, "Profile not found: " .. pid
    end
    if pid ~= self:getActiveProfileId() then
        self:syncActiveToProfile()
    end
    local target = profiles[pid]
    for _, k in ipairs(PROFILE_FIELDS) do
        local v = target[k]
        if v == nil then
            v = Config.DEFAULTS[k]
        end
        self:set(k, v, true)
    end
    self:set("active_profile_id", pid, true)
    self:flush()
    return true
end

function Config:createProfile(name)
    self:syncActiveToProfile()
    local profiles = self:get("profiles")
    if type(profiles) ~= "table" then
        profiles = {}
    end
    local idx = 1
    while profiles["profile_" .. tostring(idx)] ~= nil do
        idx = idx + 1
    end
    local pid = "profile_" .. tostring(idx)
    local clean_name = Config.trim(name or "")
    if clean_name == "" then
        clean_name = "Drive " .. tostring(idx)
    end
    local empty_p = {
        id = pid,
        name = clean_name,
        auth_mode = Config.AUTH_MODES.OAUTH,
        client_id = "",
        client_secret = "",
        token_proxy_url = "",
        refresh_token = "",
        access_token = "",
        token_expires_at = 0,
        api_key = "",
        root_folder_id = "root",
        root_folder_name = "My Drive",
    }
    profiles[pid] = empty_p
    self:set("profiles", profiles, true)
    self:switchProfile(pid)
    return pid
end

function Config:renameProfile(profile_id, new_name)
    local pid = Config.trim(profile_id or "")
    local clean = Config.trim(new_name or "")
    if pid == "" or clean == "" then
        return false
    end
    local profiles = self:get("profiles")
    if type(profiles) ~= "table" or type(profiles[pid]) ~= "table" then
        return false
    end
    profiles[pid].name = clean
    self:set("profiles", profiles)
    return true
end

function Config:deleteProfile(profile_id)
    local pid = Config.trim(profile_id or "")
    local profiles = self:get("profiles")
    if type(profiles) ~= "table" or type(profiles[pid]) ~= "table" then
        return false, "Profile not found"
    end
    profiles[pid] = nil
    if self:get("library_books_profile_id") == pid then
        self:set("library_books_profile_id", "", true)
    end
    if self:get("library_audio_profile_id") == pid then
        self:set("library_audio_profile_id", "", true)
    end
    local was_active = (pid == self:getActiveProfileId())
    if was_active then
        local next_pid = nil
        for k, _v in pairs(profiles) do
            next_pid = k
            break
        end
        if next_pid then
            self:set("profiles", profiles, true)
            self:set("active_profile_id", "", true)
            self:switchProfile(next_pid)
            return true
        else
            self:set("profiles", {}, true)
            self:set("active_profile_id", "default", true)
            self:clearAuth()
            return true
        end
    end
    self:set("profiles", profiles)
    return true
end

local PROFILE_FIELD_SET = {}
for _, k in ipairs(PROFILE_FIELDS) do
    PROFILE_FIELD_SET[k] = true
end

--- Lightweight Config view bound to a specific profile ID (for multi-source Library folders).
function Config:viewForProfile(profile_id)
    local pid = Config.trim(profile_id or "")
    if pid == "" or pid == self:getActiveProfileId() then
        return self
    end
    local parent = self
    local p = self:getProfile(pid)
    if not p then
        return self
    end
    local view = {}
    function view:get(k)
        if PROFILE_FIELD_SET[k] then
            local profs = parent:get("profiles")
            local cur = type(profs) == "table" and profs[pid] or p
            if type(cur) == "table" and cur[k] ~= nil then
                return cur[k]
            end
            return Config.DEFAULTS[k]
        end
        return parent:get(k)
    end
    function view:set(k, v, no_flush)
        if PROFILE_FIELD_SET[k] then
            local profs = parent:get("profiles")
            if type(profs) ~= "table" then profs = {} end
            profs[pid] = profs[pid] or p
            profs[pid][k] = v
            parent:set("profiles", profs, no_flush)
            return
        end
        parent:set(k, v, no_flush)
    end
    function view:flush()
        parent:flush()
    end
    function view:isConfigured()
        local profs = parent:get("profiles")
        local cur = type(profs) == "table" and profs[pid] or p
        return isProfileConfigured(cur)
    end
    function view:getActiveProfileId()
        return pid
    end
    return view
end

function Config:hasAnyConfiguredProfile()
    if self:isConfigured() then
        return true
    end
    local profiles = self:get("profiles")
    if type(profiles) == "table" then
        for _, p in pairs(profiles) do
            if isProfileConfigured(p) then
                return true
            end
        end
    end
    return false
end

--------------------------------------------------------------------------------
-- Library Tab Folder Bindings (Books & Audiobooks)
--------------------------------------------------------------------------------

local function libraryKeys(kind)
    if kind == "audiobooks" or kind == "audio" then
        return "library_audio_folder_id", "library_audio_folder_name", "library_audio_hidden", "library_audio_profile_id", "Google Drive Audiobooks"
    end
    return "library_books_folder_id", "library_books_folder_name", "library_books_hidden", "library_books_profile_id", "Google Drive Books"
end

function Config:getLibraryFolder(kind)
    local id_key, name_key, _hidden_key, prof_key, default_name = libraryKeys(kind)
    local id = Config.trim(self:get(id_key))
    if id == "" then
        return nil
    end
    local name = Config.trim(self:get(name_key))
    if name == "" then
        name = (id == "root") and "My Drive" or default_name
    end
    local profile_id = Config.trim(self:get(prof_key))
    return {
        kind = (kind == "audiobooks" or kind == "audio") and "audiobooks" or "books",
        id = id,
        name = name,
        profile_id = profile_id,
    }
end

function Config:setLibraryFolder(kind, folder_id, folder_name, profile_id)
    local id_key, name_key, hidden_key, prof_key, default_name = libraryKeys(kind)
    local parsed = Config.trim(folder_id)
    if parsed == "" then
        return self:clearLibraryFolder(kind)
    end
    local clean_name = Config.trim(folder_name)
    if clean_name == "" then
        clean_name = (parsed == "root") and "My Drive" or default_name
    end
    self:set(id_key, parsed, true)
    self:set(name_key, clean_name, true)
    self:set(hidden_key, false, true)
    if profile_id ~= nil then
        self:set(prof_key, Config.trim(profile_id), true)
    else
        self:set(prof_key, self:getActiveProfileId(), true)
    end
    self:flush()
    return true
end

function Config:clearLibraryFolder(kind, hide)
    local id_key, name_key, hidden_key, prof_key = libraryKeys(kind)
    self:set(id_key, "", true)
    self:set(name_key, "", true)
    self:set(prof_key, "", true)
    if hide ~= nil then
        self:set(hidden_key, hide == true, true)
    end
    self:flush()
end

function Config:clearAuth()
    self:set("client_id", "", true)
    self:set("client_secret", "", true)
    self:set("token_proxy_url", "", true)
    self:set("refresh_token", "", true)
    self:set("access_token", "", true)
    self:set("token_expires_at", 0, true)
    self:set("api_key", "", true)
    self:set("root_folder_id", "root", true)
    self:set("root_folder_name", "My Drive", true)
    self:set("library_books_folder_id", "", true)
    self:set("library_books_folder_name", "", true)
    self:set("library_books_profile_id", "", true)
    self:set("library_books_hidden", false, true)
    self:set("library_audio_folder_id", "", true)
    self:set("library_audio_folder_name", "", true)
    self:set("library_audio_profile_id", "", true)
    self:set("library_audio_hidden", false, true)
    local aid = self:getActiveProfileId()
    local profiles = self:get("profiles")
    if type(profiles) == "table" and profiles[aid] then
        profiles[aid] = copyProfileFieldsFromConfig(self, profiles[aid])
        profiles[aid].id = aid
        self:set("profiles", profiles, true)
    end
    self:flush()
end

return Config
