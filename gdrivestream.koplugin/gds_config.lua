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
    audio_chunk_kb = 256,           -- Size of each HTTP Range request (KB)
    audio_skip_seconds = 30,        -- Skip forward/back step
    audio_rewind_seconds = 10,      -- Auto-rewind when resuming a saved position
    audio_speed = 1.0,              -- Playback speed (needs a player that supports it)
    audio_bitrate_kbps = 64,        -- Fallback bitrate for time estimates when it cannot be detected
    audio_progress = {},            -- Tiny listening positions keyed by Drive file/folder ID (numbers only, never audio)

    -- Library tab folders (virtual Books & Audiobooks folders inside KOReader File Browser home)
    library_show_folders = true,    -- Show Drive Books & Audiobooks folders in KOReader Library tab
    library_books_folder_id = "",   -- Google Drive Folder ID for Library Books folder
    library_books_folder_name = "", -- Display name for Library Books folder
    library_books_hidden = false,   -- Explicit hide flag when user removes default Books folder
    library_audio_folder_id = "",   -- Google Drive Folder ID for Library Audiobooks folder
    library_audio_folder_name = "", -- Display name for Library Audiobooks folder
    library_audio_hidden = false,   -- Explicit hide flag when user removes default Audiobooks folder
    library_mount_dir = "",         -- Optional local path override ("" = KOReader home_dir)
    download_dir = "",              -- Optional folder for downloaded ebooks ("" = KOReader home_dir; audiobooks never downloaded)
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
        local rt = Config.trim(self:get("refresh_token"))
        local at = Config.trim(self:get("access_token"))
        return (cid ~= "" and rt ~= "") or at ~= ""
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
    rec.updated = os.time()
    all[key] = rec
    -- Keep at most 40 entries (drop least recently updated)
    local keys = {}
    for k, v in pairs(all) do
        table.insert(keys, { k = k, t = type(v) == "table" and v.updated or 0 })
    end
    if #keys > 40 then
        table.sort(keys, function(a, b) return a.t > b.t end)
        for i = 41, #keys do
            all[keys[i].k] = nil
        end
    end
    self:set("audio_progress", all)
end

function Config:clearAudioProgress(key)
    local all = self:get("audio_progress")
    if type(all) == "table" and key and all[key] ~= nil then
        all[key] = nil
        self:set("audio_progress", all)
    end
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
    table.sort(out, function(a, b) return (a.rec.updated or 0) > (b.rec.updated or 0) end)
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
            item.percent_finished = percent_finished
            item.last_opened = os.time()
            self:set("recent_books", recents)
            return
        end
    end
end

local function libraryKeys(kind)
    if kind == "audiobooks" or kind == "audio" then
        return "library_audio_folder_id", "library_audio_folder_name", "library_audio_hidden", "Google Drive Audiobooks"
    end
    return "library_books_folder_id", "library_books_folder_name", "library_books_hidden", "Google Drive Books"
end

function Config:getLibraryFolder(kind)
    local id_key, name_key, _hidden_key, default_name = libraryKeys(kind)
    local id = Config.trim(self:get(id_key))
    if id == "" then
        return nil
    end
    local name = Config.trim(self:get(name_key))
    if name == "" then
        name = (id == "root") and "My Drive" or default_name
    end
    return {
        kind = (kind == "audiobooks" or kind == "audio") and "audiobooks" or "books",
        id = id,
        name = name,
    }
end

function Config:setLibraryFolder(kind, folder_id, folder_name)
    local id_key, name_key, hidden_key, default_name = libraryKeys(kind)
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
    self:flush()
    return true
end

function Config:clearLibraryFolder(kind, hide)
    local id_key, name_key, hidden_key = libraryKeys(kind)
    self:set(id_key, "", true)
    self:set(name_key, "", true)
    if hide ~= nil then
        self:set(hidden_key, hide == true, true)
    end
    self:flush()
end

function Config:clearAuth()
    self:set("client_id", "", true)
    self:set("client_secret", "", true)
    self:set("refresh_token", "", true)
    self:set("access_token", "", true)
    self:set("token_expires_at", 0, true)
    self:set("api_key", "", true)
    self:set("root_folder_id", "root", true)
    self:set("root_folder_name", "My Drive", true)
    self:set("library_books_folder_id", "", true)
    self:set("library_books_folder_name", "", true)
    self:set("library_books_hidden", false, true)
    self:set("library_audio_folder_id", "", true)
    self:set("library_audio_folder_name", "", true)
    self:set("library_audio_hidden", false, true)
    self:flush()
end

return Config
