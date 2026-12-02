-- Lightweight reading progress, bookmarks & highlights store keyed by Drive File ID.
-- Stores ONLY tiny reading state (position, bookmarks, annotations, reading prefs) —
-- NEVER stores any book files or binary content.
-- Restores into KOReader's ephemeral sidecar before opening a RAM-streamed book,
-- captures changes on book close, and purges the ephemeral sidecar alongside RAM.

local DataStorage = require("datastorage")
local LuaSettings = require("luasettings")
local lfs = require("libs/libkoreader-lfs")
local logger = require("logger")

local ok_docsettings, DocSettings = pcall(require, "docsettings")
local RamBuffer = require("gds_ram_buffer")

local ProgressStore = {}

-- Only persist compact reading state keys (never binary blobs or stale local paths)
local PRESERVED_KEYS = {
    "last_xpointer",
    "last_page",
    "percent_finished",
    "bookmarks",
    "annotations",
    "highlight",
    "highlight_drawer",
    "summary",
    "copt_font_size",
    "copt_line_spacing",
    "copt_h_page_margins",
    "copt_v_page_margins",
    "copt_view_mode",
    "font_face",
    "zoom_mode",
    "kopt_zoom_mode_type",
    "kopt_page_margin",
    "kopt_rotation_mode",
    "kopt_trim_page",
    "stats",
}

local function safeFileId(file_id)
    return tostring(file_id or "unknown"):gsub("[^%w_%-]", "_")
end

local function ensureDir(path)
    local attr = lfs.attributes(path)
    if attr and attr.mode == "directory" then
        return true
    end
    return lfs.mkdir(path) ~= nil
end

local function deepCopy(val, seen)
    if type(val) ~= "table" then
        return val
    end
    seen = seen or {}
    if seen[val] then
        return seen[val]
    end
    local copy = {}
    seen[val] = copy
    for k, v in pairs(val) do
        copy[deepCopy(k, seen)] = deepCopy(v, seen)
    end
    return copy
end

function ProgressStore:new(config, api, opts)
    opts = opts or {}
    local base_dir = opts.store_dir or (DataStorage:getSettingsDir() .. "/gdrivestream_progress")
    local o = {
        config = config,
        api = api,
        store_dir = base_dir,
        percent_cache = {},
    }
    setmetatable(o, self)
    self.__index = self
    return o
end

function ProgressStore:getLocalPath(file_id)
    return self.store_dir .. "/" .. safeFileId(file_id) .. ".lua"
end

function ProgressStore:loadLocal(file_id)
    if not file_id or file_id == "" then
        return nil
    end
    local path = self:getLocalPath(file_id)
    if not lfs.attributes(path) then
        return nil
    end
    local ok, ls = pcall(LuaSettings.open, LuaSettings, path)
    if not ok or not ls or type(ls.data) ~= "table" then
        return nil
    end
    return deepCopy(ls.data)
end

function ProgressStore:saveLocal(file_id, snapshot)
    if not file_id or file_id == "" or type(snapshot) ~= "table" then
        return false
    end
    ensureDir(self.store_dir)
    local path = self:getLocalPath(file_id)
    local ok, ls = pcall(LuaSettings.open, LuaSettings, path)
    if not ok or not ls then
        return false
    end
    ls.data = deepCopy(snapshot)
    ls:flush()
    local pct = type(snapshot.doc_state) == "table" and tonumber(snapshot.doc_state.percent_finished) or nil
    self.percent_cache[safeFileId(file_id)] = pct or false
    return true
end

function ProgressStore:clearProgress(file_id)
    if not file_id or file_id == "" then
        return false
    end
    local path = self:getLocalPath(file_id)
    os.remove(path)
    os.remove(path .. ".old")
    self.percent_cache[safeFileId(file_id)] = false
    self.config:updateRecentProgress(file_id, nil)
    return true
end

function ProgressStore:getPercentFinished(file_id)
    if not self.config:get("save_progress") or not file_id or file_id == "" then
        return nil
    end
    local key = safeFileId(file_id)
    local cached = self.percent_cache[key]
    if cached ~= nil then
        return cached ~= false and cached or nil
    end
    local snap = self:loadLocal(file_id)
    local pct = (snap and type(snap.doc_state) == "table" and tonumber(snap.doc_state.percent_finished)) or nil
    self.percent_cache[key] = pct or false
    return pct
end

--- Restore saved reading progress into KOReader's DocSettings for `ram_path` BEFORE opening it.
function ProgressStore:restoreBeforeOpen(file_id, ram_path)
    if not self.config:get("save_progress") then
        return false
    end
    if not ok_docsettings or not DocSettings then
        return false
    end

    local local_snap = self:loadLocal(file_id)
    local best_snap = local_snap

    -- Optionally pull newer progress snapshot from Drive appDataFolder
    if self.config:get("sync_progress_to_drive") and self.api then
        local remote_name = "gdrivestream_progress_" .. safeFileId(file_id) .. ".json"
        local remote_snap = self.api:readAppDataJson(remote_name)
        if type(remote_snap) == "table" and type(remote_snap.doc_state) == "table" then
            local remote_ts = tonumber(remote_snap.updated_at) or 0
            local local_ts = local_snap and tonumber(local_snap.updated_at) or 0
            if remote_ts > local_ts then
                best_snap = remote_snap
                self:saveLocal(file_id, remote_snap)
            end
        end
    end

    if not best_snap or type(best_snap.doc_state) ~= "table" then
        return false
    end

    local ok, err = pcall(function()
        local ds = DocSettings:open(ram_path)
        for _, key in ipairs(PRESERVED_KEYS) do
            if best_snap.doc_state[key] ~= nil then
                ds:saveSetting(key, deepCopy(best_snap.doc_state[key]))
            end
        end
        ds:flush()
    end)

    if not ok then
        logger.warn("GDriveStream: Failed to restore progress for", file_id, err)
        return false
    end
    logger.dbg("GDriveStream: Restored reading progress for", file_id)
    return true
end

--- Capture reading progress from KOReader's DocSettings for `ram_path` on close.
-- Returns percent_finished (number or nil).
function ProgressStore:captureOnClose(file_id, ram_path, file_name)
    if not self.config:get("save_progress") then
        return nil
    end
    if not ok_docsettings or not DocSettings or not file_id or not ram_path then
        return nil
    end

    local doc_state = {}
    local has_any = false
    local percent = nil

    local ok, err = pcall(function()
        local ds = DocSettings:open(ram_path)
        local data = ds and ds.data or nil
        if type(data) ~= "table" then
            return
        end
        for _, key in ipairs(PRESERVED_KEYS) do
            if data[key] ~= nil then
                doc_state[key] = deepCopy(data[key])
                has_any = true
            end
        end
        percent = tonumber(data.percent_finished)
    end)

    if not ok then
        logger.warn("GDriveStream: Failed capturing progress for", file_id, err)
        return nil
    end

    if not has_any then
        return nil
    end

    local snapshot = {
        file_id = file_id,
        file_name = file_name or "",
        updated_at = os.time(),
        doc_state = doc_state,
    }
    self:saveLocal(file_id, snapshot)
    self.config:updateRecentProgress(file_id, percent)

    if self.config:get("sync_progress_to_drive") and self.api then
        local remote_name = "gdrivestream_progress_" .. safeFileId(file_id) .. ".json"
        local synced, serr = self.api:writeAppDataJson(remote_name, snapshot)
        if not synced then
            logger.warn("GDriveStream: Could not sync progress to Drive appDataFolder:", serr)
        end
    end

    logger.dbg("GDriveStream: Captured progress for", file_id, "percent =", percent)
    return percent
end

--- Purge KOReader's ephemeral sidecar directory for a RAM-streamed path so zero junk remains
-- in docsettings/, hashdocsettings/, or /tmp.
function ProgressStore:purgeEphemeralSidecar(ram_path)
    if not ram_path or not ok_docsettings or not DocSettings then
        return
    end
    pcall(function()
        if DocSettings.purgeSidecar then
            DocSettings:purgeSidecar(ram_path)
            return
        end
        if DocSettings.getSidecarDir then
            local sdr = DocSettings:getSidecarDir(ram_path)
            if sdr and sdr ~= "" then
                RamBuffer.purgePath(sdr)
            end
        end
    end)
end

return ProgressStore
