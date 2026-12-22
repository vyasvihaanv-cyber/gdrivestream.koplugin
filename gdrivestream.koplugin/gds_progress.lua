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

local function tablesEqual(a, b, depth)
    if a == b then
        return true
    end
    if type(a) ~= "table" or type(b) ~= "table" then
        return false
    end
    if (depth or 0) > 12 then
        return false
    end
    for k, v in pairs(a) do
        if not tablesEqual(v, b[k], (depth or 0) + 1) then
            return false
        end
    end
    for k, v in pairs(b) do
        if a[k] == nil and v ~= nil then
            return false
        end
    end
    return true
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
        annotation_count_cache = {},
        _synced_cloud = {},
        _pending_fraction = {},
    }
    setmetatable(o, self)
    self.__index = self
    return o
end

function ProgressStore:getLocalPath(file_id)
    return self.store_dir .. "/" .. safeFileId(file_id) .. ".lua"
end

function ProgressStore:_openLocalRaw(file_id)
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
    return ls.data
end

function ProgressStore:loadLocal(file_id)
    local data = self:_openLocalRaw(file_id)
    return data and deepCopy(data) or nil
end

local function countSnapshotAnnotations(snap)
    local ds = snap and snap.doc_state
    if type(ds) ~= "table" then
        return 0
    end
    if type(ds.annotations) == "table" and #ds.annotations > 0 then
        return #ds.annotations
    end
    local count = 0
    if type(ds.bookmarks) == "table" then
        count = count + #ds.bookmarks
    end
    if type(ds.highlight) == "table" then
        for _, page_list in pairs(ds.highlight) do
            if type(page_list) == "table" then
                count = count + #page_list
            end
        end
    end
    return count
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
    local key = safeFileId(file_id)
    local pct = type(snapshot.doc_state) == "table" and tonumber(snapshot.doc_state.percent_finished) or nil
    self.percent_cache[key] = pct or false
    self.annotation_count_cache[key] = countSnapshotAnnotations(snapshot)
    self._synced_cloud[key] = nil
    return true
end

function ProgressStore:clearProgress(file_id)
    if not file_id or file_id == "" then
        return false
    end
    local path = self:getLocalPath(file_id)
    os.remove(path)
    os.remove(path .. ".old")
    local key = safeFileId(file_id)
    self.percent_cache[key] = false
    self.annotation_count_cache[key] = 0
    self._synced_cloud[key] = nil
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
    local snap = self:_openLocalRaw(file_id)
    local pct = (snap and type(snap.doc_state) == "table" and tonumber(snap.doc_state.percent_finished)) or nil
    self.percent_cache[key] = pct or false
    self.annotation_count_cache[key] = snap and countSnapshotAnnotations(snap) or 0
    return pct
end

--- Fraction (0..1) from a newer web-reader snapshot that should be applied
--- after ReaderUI has opened the document. Cleared once consumed.
function ProgressStore:getPendingFraction(file_id)
    local frac = file_id and self._pending_fraction[file_id]
    if frac and frac > 0 then
        return frac
    end
    return nil
end

function ProgressStore:clearPendingFraction(file_id)
    if file_id then
        self._pending_fraction[file_id] = nil
    end
end

function ProgressStore:getAnnotationCount(file_id)
    if not self.config:get("save_progress") or not file_id or file_id == "" then
        return 0
    end
    local key = safeFileId(file_id)
    local cached = self.annotation_count_cache[key]
    if cached ~= nil then
        return cached
    end
    local snap = self:_openLocalRaw(file_id)
    local pct = (snap and type(snap.doc_state) == "table" and tonumber(snap.doc_state.percent_finished)) or nil
    self.percent_cache[key] = pct or false
    local count = snap and countSnapshotAnnotations(snap) or 0
    self.annotation_count_cache[key] = count
    return count
end

function ProgressStore:markBookFinished(file_id, file_name, opts)
    if not file_id or file_id == "" then
        return false
    end
    opts = opts or {}
    local snap = self:loadLocal(file_id) or {
        file_id = file_id,
        file_name = file_name or "",
        doc_state = {},
    }
    if type(snap.doc_state) ~= "table" then
        snap.doc_state = {}
    end
    snap.updated_at = os.time()
    snap.doc_state.percent_finished = 1.0
    if type(snap.doc_state.summary) ~= "table" then
        snap.doc_state.summary = {}
    end
    snap.doc_state.summary.status = "complete"
    snap.doc_state.summary.modified = os.date("!%Y-%m-%d")
    self:saveLocal(file_id, snap)
    self.config:updateRecentProgress(file_id, 1.0)
    local skey = safeFileId(file_id)
    if self.config:get("sync_progress_to_drive") and self.api then
        local remote_name = "gdrivestream_progress_" .. skey .. ".json"
        if self.api:writeAppDataJson(remote_name, snap) then
            self._synced_cloud[skey] = true
        end
        if opts.update_index == true then
            pcall(function() self:syncReadingIndex() end)
        end
    end
    return true
end

--- Restore saved reading progress into KOReader's DocSettings for `ram_path` BEFORE opening it.
function ProgressStore:restoreBeforeOpen(file_id, ram_path)
    if not self.config:get("save_progress") then
        return false
    end
    if not ok_docsettings or not DocSettings then
        return false
    end

    local local_snap = self:_openLocalRaw(file_id)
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

    local is_web = best_snap.reader == "web" or best_snap.reader_engine == "web"

    local ok, err = pcall(function()
        local ds = DocSettings:open(ram_path)
        for _, key in ipairs(PRESERVED_KEYS) do
            -- A newer web-reader snapshot has no crengine xpointer; honouring an
            -- old one here would jump the Kindle backwards. `reader_fraction`
            -- is applied by the caller after the document has opened instead.
            local skip_xpointer = is_web and (key == "last_xpointer" or key == "last_page")
            if not skip_xpointer and best_snap.doc_state[key] ~= nil then
                ds:saveSetting(key, deepCopy(best_snap.doc_state[key]))
            end
        end
        ds:flush()
    end)

    if is_web then
        local frac = tonumber(best_snap.reader_fraction) or tonumber(best_snap.doc_state.percent_finished)
        if frac then
            self._pending_fraction[file_id] = math.max(0, math.min(1, frac))
        end
    else
        self._pending_fraction[file_id] = nil
    end

    if not ok then
        logger.warn("GDriveStream: Failed to restore progress for", file_id, err)
        return false
    end
    logger.dbg("GDriveStream: Restored reading progress for", file_id)
    return true
end

--- Capture reading progress from KOReader's DocSettings for `ram_path` on close.
-- Returns percent_finished (number or nil).
function ProgressStore:captureOnClose(file_id, ram_path, file_name, opts)
    if not self.config:get("save_progress") then
        return nil
    end
    if not ok_docsettings or not DocSettings or not file_id or not ram_path then
        return nil
    end
    opts = opts or {}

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

    local existing_raw = self:_openLocalRaw(file_id)
    local unchanged = existing_raw and type(existing_raw.doc_state) == "table" and tablesEqual(existing_raw.doc_state, doc_state)
    local snapshot
    if unchanged then
        snapshot = existing_raw
    else
        snapshot = {
            file_id = file_id,
            file_name = file_name or "",
            updated_at = os.time(),
            doc_state = doc_state,
        }
        self:saveLocal(file_id, snapshot)
        self.config:updateRecentProgress(file_id, percent)
    end

    local skey = safeFileId(file_id)
    if self.config:get("sync_progress_to_drive") and self.api and not (unchanged and self._synced_cloud[skey]) then
        local remote_name = "gdrivestream_progress_" .. skey .. ".json"
        local synced, serr = self.api:writeAppDataJson(remote_name, snapshot)
        if synced then
            self._synced_cloud[skey] = true
        else
            logger.warn("GDriveStream: Could not sync progress to Drive appDataFolder:", serr)
        end
        if opts.update_index == true then
            pcall(function() self:syncReadingIndex() end)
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

local AUDIO_INDEX_FILE = "gdrivestream_audio_index.json"

function ProgressStore:mergeAudioBookmarks(key, remote_list)
    if not key or key == "" or type(remote_list) ~= "table" or #remote_list == 0 then
        return self.config and self.config.getAudioBookmarks and self.config:getAudioBookmarks(key) or {}, 0
    end
    local existing = (self.config and self.config.getAudioBookmarks and self.config:getAudioBookmarks(key)) or {}
    local by_sig = {}
    local merged = {}

    local function sigOf(bm)
        local tidx = tonumber(bm.track_index) or 1
        local pos = math.floor(tonumber(bm.pos_seconds) or 0)
        return tostring(tidx) .. "|" .. tostring(pos)
    end

    for _, bm in ipairs(existing) do
        if type(bm) == "table" then
            local cp = deepCopy(bm)
            local sig = sigOf(cp)
            by_sig[sig] = #merged + 1
            merged[#merged + 1] = cp
        end
    end

    local added = 0
    for _, bm in ipairs(remote_list) do
        if type(bm) == "table" and (bm.pos_seconds ~= nil or bm.track_index ~= nil) then
            local cp = deepCopy(bm)
            cp.track_index = tonumber(cp.track_index) or 1
            cp.pos_seconds = math.floor(tonumber(cp.pos_seconds) or 0)
            cp.created_at = tonumber(cp.created_at) or os.time()
            local sig = sigOf(cp)
            local idx = by_sig[sig]
            if not idx then
                by_sig[sig] = #merged + 1
                merged[#merged + 1] = cp
                added = added + 1
            else
                local cur = merged[idx]
                if (not cur.name or cur.name == "") and cp.name and cp.name ~= "" then
                    cur.name = cp.name
                    added = added + 1
                end
            end
        end
    end

    if added > 0 and self.config then
        table.sort(merged, function(a, b)
            return (tonumber(a.created_at) or 0) < (tonumber(b.created_at) or 0)
        end)
        while #merged > 50 do
            table.remove(merged, 1)
        end
        local all = self.config:get("audio_bookmarks")
        if type(all) ~= "table" then
            all = {}
        end
        all[key] = merged
        self.config:set("audio_bookmarks", all)
    end
    return merged, added
end

function ProgressStore:buildAudioSyncPayload()
    local items = {}
    local raw_prog = self.config and self.config:get("audio_progress")
    if type(raw_prog) == "table" then
        for k, v in pairs(raw_prog) do
            if type(v) == "table" and v.track_index then
                local cp = deepCopy(v)
                cp.key = cp.key or k
                items[k] = cp
            end
        end
    end
    local bookmarks = {}
    local raw_bm = self.config and self.config:get("audio_bookmarks")
    if type(raw_bm) == "table" then
        for k, list in pairs(raw_bm) do
            if type(list) == "table" and #list > 0 then
                bookmarks[k] = deepCopy(list)
            end
        end
    end
    local finished = {}
    local raw_fin = self.config and self.config:get("finished_audio")
    if type(raw_fin) == "table" then
        for id, ts in pairs(raw_fin) do
            finished[id] = tonumber(ts) or os.time()
        end
    end
    local listening_stats = (self.config and self.config.getListeningStats)
        and self.config:getListeningStats()
        or { days = {}, longest_streak = 0, daily_goal_minutes = 30 }
    return {
        updated_at = os.time(),
        items = items,
        bookmarks = bookmarks,
        finished_audio = finished,
        listening_stats = listening_stats,
    }
end

function ProgressStore:mergeRemoteAudioState(payload)
    local stats = { updated = 0, bookmarks = 0, finished = 0, stats_updated = false }
    if not self.config or type(payload) ~= "table" then
        return stats
    end

    local function applyItem(k, rec)
        if not k or k == "" or type(rec) ~= "table" then
            return
        end
        if type(rec.bookmarks) == "table" and #rec.bookmarks > 0 then
            local _, n = self:mergeAudioBookmarks(k, rec.bookmarks)
            stats.bookmarks = stats.bookmarks + n
        end
        if rec.finished and self.config.markAudioFinished and not self.config:isAudioFinished(k) then
            self.config:markAudioFinished(k)
            stats.finished = stats.finished + 1
        end
        if type(rec.finished_tracks) == "table" and self.config.markAudioFinished then
            for tid, val in pairs(rec.finished_tracks) do
                if val and not self.config:isAudioFinished(tid) then
                    self.config:markAudioFinished(tid)
                    stats.finished = stats.finished + 1
                end
            end
        end
        if rec.track_index then
            local local_rec = self.config.getAudioProgress and self.config:getAudioProgress(k) or nil
            local remote_ts = tonumber(rec.updated_at or rec.updated) or 0
            local local_ts = local_rec and tonumber(local_rec.updated_at or local_rec.updated) or 0
            if remote_ts > local_ts then
                local cp = deepCopy(rec)
                cp.bookmarks = nil
                cp.finished = nil
                cp.finished_tracks = nil
                self.config:saveAudioProgress(k, cp)
                stats.updated = stats.updated + 1
            end
        end
    end

    local items = payload.items
    if type(items) == "table" then
        if #items > 0 then
            for _, rec in ipairs(items) do
                if type(rec) == "table" and rec.key then
                    applyItem(rec.key, rec)
                end
            end
        else
            for k, rec in pairs(items) do
                applyItem(k, rec)
            end
        end
    end

    if type(payload.bookmarks) == "table" then
        for k, list in pairs(payload.bookmarks) do
            if type(list) == "table" and #list > 0 then
                local _, n = self:mergeAudioBookmarks(k, list)
                stats.bookmarks = stats.bookmarks + n
            end
        end
    end

    if type(payload.finished_audio) == "table" and self.config.markAudioFinished then
        for id, ts in pairs(payload.finished_audio) do
            if ts and not self.config:isAudioFinished(id) then
                self.config:markAudioFinished(id)
                stats.finished = stats.finished + 1
            end
        end
    end

    if type(payload.listening_stats) == "table" and self.config.mergeListeningStats then
        local _, chg = self.config:mergeListeningStats(payload.listening_stats)
        stats.stats_updated = chg
    end

    return stats
end

--- Pull unified audiobook index (all recent items, bookmarks, finished flags) from Drive appDataFolder.
function ProgressStore:pullAudioIndex()
    if not self.config or not self.config:get("sync_progress_to_drive") or not self.api then
        return nil, "Drive sync disabled"
    end
    local remote, err = self.api:readAppDataJson(AUDIO_INDEX_FILE)
    if type(remote) ~= "table" then
        return nil, err
    end
    return self:mergeRemoteAudioState(remote)
end

--- Pull remote index updates, then write merged audiobook index to Drive appDataFolder.
function ProgressStore:syncAudioIndex()
    if not self.config or not self.config:get("sync_progress_to_drive") or not self.api then
        return false, "Drive sync disabled"
    end
    pcall(function() self:pullAudioIndex() end)
    local payload = self:buildAudioSyncPayload()
    local ok, err = self.api:writeAppDataJson(AUDIO_INDEX_FILE, payload)
    if not ok then
        logger.warn("GDriveStream: Failed to sync audiobook index:", err)
        return false, err
    end
    return true
end

--- Sync an audiobook progress record (`pos_seconds`, `track_index`, bookmarks, finished) to Drive appDataFolder.
function ProgressStore:syncAudioProgress(key, rec, opts)
    if not key or key == "" or type(rec) ~= "table" then
        return false, "Invalid audio progress payload"
    end
    if not self.config:get("sync_progress_to_drive") or not self.api then
        return false, "Drive sync disabled"
    end
    opts = opts or {}
    local payload = deepCopy(rec)
    payload.key = key
    payload.device = payload.device or "kindle"
    payload.updated_at = tonumber(payload.updated_at or payload.updated) or os.time()
    if self.config.getAudioBookmarks then
        local bms = self.config:getAudioBookmarks(key)
        if type(bms) == "table" and #bms > 0 then
            payload.bookmarks = deepCopy(bms)
        end
    end
    if self.config.isAudioFinished and self.config:isAudioFinished(key) then
        payload.finished = true
    end
    local remote_name = "gdrivestream_audio_" .. safeFileId(key) .. ".json"
    local ok, err = self.api:writeAppDataJson(remote_name, payload)
    if not ok then
        logger.warn("GDriveStream: Failed to sync audiobook progress:", err)
        return false, err
    end
    if not opts.skip_index then
        pcall(function()
            local idx_ok = true
            local remote_idx = self.api:readAppDataJson(AUDIO_INDEX_FILE)
            if type(remote_idx) == "table" then
                self:mergeRemoteAudioState(remote_idx)
            end
            idx_ok = self.api:writeAppDataJson(AUDIO_INDEX_FILE, self:buildAudioSyncPayload())
            return idx_ok
        end)
    end
    return true
end

--- Fetch newer audiobook progress (and merge bookmarks/finished state) from Drive appDataFolder.
-- Returns latest_rec, updated_from_remote_bool.
function ProgressStore:fetchAudioProgress(key, local_rec)
    if not key or key == "" or not self.config:get("sync_progress_to_drive") or not self.api then
        return local_rec, false
    end
    local remote_name = "gdrivestream_audio_" .. safeFileId(key) .. ".json"
    local remote = self.api:readAppDataJson(remote_name)
    if type(remote) ~= "table" then
        return local_rec, false
    end
    if type(remote.bookmarks) == "table" and #remote.bookmarks > 0 then
        self:mergeAudioBookmarks(key, remote.bookmarks)
    end
    if remote.finished and self.config and self.config.markAudioFinished then
        self.config:markAudioFinished(key)
    end
    if not remote.track_index then
        return local_rec, false
    end
    local remote_ts = tonumber(remote.updated_at or remote.updated) or 0
    local local_ts = local_rec and tonumber(local_rec.updated_at or local_rec.updated) or 0
    if remote_ts > local_ts then
        local clean = deepCopy(remote)
        clean.bookmarks = nil
        clean.finished = nil
        if self.config and self.config.saveAudioProgress then
            self.config:saveAudioProgress(key, clean)
        end
        return clean, true
    end
    return local_rec, false
end

--- Bidirectional sync for all locally downloaded ebooks tracked in Config.
function ProgressStore:syncAllDownloadedBooks(config, api_resolver)
    local cfg = config or self.config
    if not cfg or not cfg.listDownloadedBooks then
        return { synced = 0, missing = 0 }
    end
    local list = cfg:listDownloadedBooks()
    local synced, missing = 0, 0
    for _, entry in ipairs(list) do
        local path, rec = entry.path, entry.rec
        local exists = lfs.attributes(path, "mode") == "file"
        if exists and rec and rec.file_id then
            local orig_api = self.api
            if api_resolver and rec.profile_id and rec.profile_id ~= "" then
                self.api = api_resolver(rec.profile_id)
            end
            self:restoreBeforeOpen(rec.file_id, path)
            self:captureOnClose(rec.file_id, path, rec.file_name, { skip_index = true })
            self.api = orig_api
            synced = synced + 1
        elseif not exists then
            cfg:untrackDownloadedBook(path)
            missing = missing + 1
        end
    end
    if synced > 0 and self.config and self.config:get("sync_progress_to_drive") and self.api then
        pcall(function() self:syncReadingIndex() end)
    end
    return { synced = synced, missing = missing }
end

local function normalizeHighlightEntries(doc_state)
    local items = {}
    if type(doc_state) ~= "table" then
        return items
    end
    local seen = {}
    local function addEntry(page, text, note, chapter, datetime, kind)
        local t = tostring(text or ""):gsub("^%s+", ""):gsub("%s+$", "")
        local n = tostring(note or ""):gsub("^%s+", ""):gsub("%s+$", "")
        if t == "" and n == "" then
            return
        end
        local key = tostring(page or "") .. "|" .. t .. "|" .. n
        if seen[key] then
            return
        end
        seen[key] = true
        table.insert(items, {
            page = tonumber(page) or 0,
            text = t,
            note = n,
            chapter = tostring(chapter or ""),
            datetime = tostring(datetime or ""),
            kind = kind or "highlight",
        })
    end

    if type(doc_state.annotations) == "table" then
        for _, ann in ipairs(doc_state.annotations) do
            if type(ann) == "table" then
                addEntry(ann.pageno or ann.page, ann.text, ann.note, ann.chapter, ann.datetime, "annotation")
            end
        end
    end
    if type(doc_state.highlight) == "table" then
        for pg, list in pairs(doc_state.highlight) do
            if type(list) == "table" then
                for _, h in ipairs(list) do
                    if type(h) == "table" then
                        addEntry(h.pageno or pg, h.text, h.note, h.chapter, h.datetime, "highlight")
                    end
                end
            end
        end
    end
    if type(doc_state.bookmarks) == "table" then
        for _, bm in ipairs(doc_state.bookmarks) do
            if type(bm) == "table" then
                addEntry(bm.pageno or bm.page, bm.text, bm.notes or bm.note, bm.chapter, bm.datetime, "bookmark")
            end
        end
    end

    table.sort(items, function(a, b)
        if a.page ~= b.page then
            return a.page < b.page
        end
        return a.datetime < b.datetime
    end)
    return items
end

--- Extract normalized highlights, notes & bookmarks for a streamed or local downloaded book.
function ProgressStore:extractHighlights(file_id, doc_path)
    if doc_path and doc_path ~= "" and ok_docsettings and DocSettings and lfs.attributes(doc_path) then
        local ok, ds = pcall(DocSettings.open, DocSettings, doc_path)
        if ok and ds and type(ds.data) == "table" then
            local found = normalizeHighlightEntries(ds.data)
            if #found > 0 then
                return found
            end
        end
    end
    if file_id and file_id ~= "" then
        local snap = self:loadLocal(file_id)
        if snap and type(snap.doc_state) == "table" then
            return normalizeHighlightEntries(snap.doc_state)
        end
    end
    return {}
end

--- Render a Markdown summary of highlights & notes for `file_id` / `doc_path`.
function ProgressStore:formatHighlightsMarkdown(file_id, doc_path, book_title)
    local entries = self:extractHighlights(file_id, doc_path)
    local title = tostring(book_title or "Book Notes")
    local lines = {
        "# " .. title,
        "",
        string.format("_Exported by Google Drive Stream · %d entries_", #entries),
        "",
    }
    for _, e in ipairs(entries) do
        local loc = e.page > 0 and string.format("Page %d", e.page) or "Bookmark"
        if e.chapter ~= "" then
            loc = loc .. " · " .. e.chapter
        end
        if e.text ~= "" then
            table.insert(lines, string.format("- **%s**: %s", loc, e.text))
        else
            table.insert(lines, string.format("- **%s**", loc))
        end
        if e.note ~= "" then
            table.insert(lines, "  > Note: " .. e.note)
        end
    end
    return table.concat(lines, "\n") .. "\n", #entries
end

--- Export highlights/notes to local `.md` file, Drive `appDataFolder`, and optionally a Drive folder.
function ProgressStore:exportHighlights(file_id, doc_path, book_title, opts)
    opts = opts or {}
    local md_text, count = self:formatHighlightsMarkdown(file_id, doc_path, book_title)
    if count == 0 then
        return nil, "No highlights, notes, or bookmarks found for this book yet."
    end
    local base_name = RamBuffer.sanitizeFilename(book_title or "Book", "md"):gsub("%.[^%.]+$", "")
    local md_filename = base_name .. " - Highlights.md"
    local local_path = nil

    if opts.dest_dir and opts.dest_dir ~= "" then
        ensureDir(opts.dest_dir)
        local_path = opts.dest_dir:gsub("/+$", "") .. "/" .. md_filename
        local fh, ferr = io.open(local_path, "wb")
        if fh then
            fh:write(md_text)
            fh:close()
        else
            return nil, "Could not write highlights file: " .. tostring(ferr)
        end
    end

    local appdata_synced = false
    local drive_file = nil
    local drive_err = nil
    if self.api and self.config and self.config:get("auth_mode") == "oauth" then
        if self.config:get("sync_progress_to_drive") then
            appdata_synced = self.api:writeAppDataJson(
                "gdrivestream_highlights_" .. safeFileId(file_id) .. ".json",
                {
                    file_id = file_id,
                    title = book_title,
                    updated_at = os.time(),
                    markdown = md_text,
                    count = count,
                }
            ) == true
        end
        if opts.drive_folder_id and opts.drive_folder_id ~= "" and self.api.uploadTextFile then
            local up, uerr = self.api:uploadTextFile(opts.drive_folder_id, md_filename, md_text, "text/markdown; charset=UTF-8")
            if up then
                drive_file = up
            else
                drive_err = uerr
            end
        end
    end

    return {
        count = count,
        local_path = local_path,
        appdata_synced = appdata_synced,
        drive_file = drive_file,
        drive_err = drive_err,
        markdown = md_text,
    }
end

local READING_INDEX_FILE = "gdrivestream_reading_index.json"
local MAX_INDEX_HIGHLIGHTS = 40

function ProgressStore:buildReadingSyncPayload()
    local books = {}
    local seen_ids = {}
    local function addFileId(fid, fallback_rec)
        fid = tostring(fid or "")
        if fid == "" or seen_ids[fid] then
            return
        end
        seen_ids[fid] = true
        local snap = self:loadLocal(fid)
        local ds = snap and type(snap.doc_state) == "table" and snap.doc_state or {}
        local raw_hl = normalizeHighlightEntries(ds)
        local hl = {}
        local start_i = math.max(1, #raw_hl - MAX_INDEX_HIGHLIGHTS + 1)
        for i = start_i, #raw_hl do
            hl[#hl + 1] = raw_hl[i]
        end
        local pct = tonumber(ds.percent_finished) or (fallback_rec and tonumber(fallback_rec.percent_finished))
        local summary_status = type(ds.summary) == "table" and tostring(ds.summary.status or "") or ""
        local status = (summary_status ~= "" and summary_status) or ((pct and pct >= 0.98) and "complete" or "reading")
        local fname = (snap and snap.file_name and snap.file_name ~= "" and snap.file_name)
            or (fallback_rec and (fallback_rec.name or fallback_rec.file_name))
            or fid
        local ext = (fallback_rec and fallback_rec.ext) or (fname:match("%.([^%.]+)$") or "")
        local in_q = (self.config and self.config.isInReadingQueue and self.config:isInReadingQueue(fid)) == true
        local updated_at = (snap and tonumber(snap.updated_at))
            or (fallback_rec and tonumber(fallback_rec.last_opened or fallback_rec.downloaded_at))
            or 0
        if snap or fallback_rec or in_q then
            books[fid] = {
                file_id = fid,
                file_name = fname,
                ext = tostring(ext or ""):lower(),
                percent_finished = pct or 0,
                last_page = tonumber(ds.last_page) or 0,
                status = status,
                updated_at = updated_at,
                annotation_count = #raw_hl,
                in_queue = in_q,
                highlights = hl,
            }
        end
    end

    if self.config then
        local recents = self.config:get("recent_books")
        if type(recents) == "table" then
            for _, r in ipairs(recents) do
                if type(r) == "table" and r.id then
                    addFileId(r.id, r)
                end
            end
        end
        local downloaded = self.config:get("downloaded_books")
        if type(downloaded) == "table" then
            for _, r in pairs(downloaded) do
                if type(r) == "table" and r.file_id then
                    addFileId(r.file_id, r)
                end
            end
        end
    end

    if self.store_dir and lfs.attributes(self.store_dir, "mode") == "directory" then
        local ok_dir, iter, dir_obj = pcall(lfs.dir, self.store_dir)
        if ok_dir and iter then
            for entry in iter, dir_obj do
                if entry:sub(-4) == ".lua" then
                    local ok_ls, ls = pcall(LuaSettings.open, LuaSettings, self.store_dir .. "/" .. entry)
                    if ok_ls and ls and type(ls.data) == "table" and ls.data.file_id then
                        addFileId(ls.data.file_id, nil)
                    end
                end
            end
        end
    end

    local raw_q = self.config and self.config:get("reading_queue")
    local queue = {}
    if type(raw_q) == "table" then
        for id, rec in pairs(raw_q) do
            if type(rec) == "table" then
                queue[id] = deepCopy(rec)
            end
        end
    end

    return {
        updated_at = os.time(),
        books = books,
        reading_queue = queue,
    }
end

function ProgressStore:mergeRemoteReadingState(payload)
    local stats = { books_updated = 0, queue_updated = 0 }
    if not self.config or type(payload) ~= "table" then
        return stats
    end

    local local_q = self.config:get("reading_queue")
    if type(local_q) ~= "table" then local_q = {} end
    local q_changed = false
    if type(payload.reading_queue) == "table" then
        for id, rrec in pairs(payload.reading_queue) do
            if type(id) == "string" and id ~= "" and type(rrec) == "table" then
                local lrec = type(local_q[id]) == "table" and local_q[id] or nil
                local r_ts = tonumber(rrec.updated_at) or 0
                local l_ts = lrec and (tonumber(lrec.updated_at) or 0) or -1
                if r_ts > l_ts then
                    local_q[id] = {
                        id = tostring(rrec.id or id),
                        title = tostring(rrec.title or (lrec and lrec.title) or ""),
                        kind = tostring(rrec.kind or (lrec and lrec.kind) or "ebook"),
                        ext = tostring(rrec.ext or (lrec and lrec.ext) or ""),
                        queued = rrec.queued == true,
                        updated_at = r_ts > 0 and r_ts or os.time(),
                        device = tostring(rrec.device or "remote"),
                    }
                    q_changed = true
                    stats.queue_updated = stats.queue_updated + 1
                end
            end
        end
    end
    if q_changed then
        self.config:set("reading_queue", local_q)
    end

    if type(payload.books) == "table" then
        for fid, rbook in pairs(payload.books) do
            if type(fid) == "string" and fid ~= "" and type(rbook) == "table" then
                local r_ts = tonumber(rbook.updated_at) or 0
                local lsnap = self:loadLocal(fid)
                local l_ts = lsnap and (tonumber(lsnap.updated_at) or 0) or 0
                local r_pct = tonumber(rbook.percent_finished)
                if r_ts > l_ts and (r_pct or rbook.status == "complete") then
                    local snap = lsnap or {
                        file_id = fid,
                        file_name = tostring(rbook.file_name or ""),
                        doc_state = {},
                    }
                    if type(snap.doc_state) ~= "table" then snap.doc_state = {} end
                    if r_pct then
                        snap.doc_state.percent_finished = r_pct
                    end
                    if tonumber(rbook.last_page) and tonumber(rbook.last_page) > 0 then
                        snap.doc_state.last_page = tonumber(rbook.last_page)
                    end
                    if rbook.status == "complete" then
                        if type(snap.doc_state.summary) ~= "table" then snap.doc_state.summary = {} end
                        snap.doc_state.summary.status = "complete"
                    end
                    snap.updated_at = r_ts
                    self:saveLocal(fid, snap)
                    if r_pct and self.config.updateRecentProgress then
                        self.config:updateRecentProgress(fid, r_pct)
                    end
                    stats.books_updated = stats.books_updated + 1
                end
            end
        end
    end

    return stats
end

function ProgressStore:pullReadingIndex()
    if not self.config or not self.config:get("sync_progress_to_drive") or not self.api then
        return nil, "Drive sync disabled"
    end
    local remote, err = self.api:readAppDataJson(READING_INDEX_FILE)
    if type(remote) ~= "table" then
        return nil, err
    end
    return self:mergeRemoteReadingState(remote)
end

function ProgressStore:syncReadingIndex()
    if not self.config or not self.config:get("sync_progress_to_drive") or not self.api then
        return false, "Drive sync disabled"
    end
    pcall(function() self:pullReadingIndex() end)
    local payload = self:buildReadingSyncPayload()
    local ok, err = self.api:writeAppDataJson(READING_INDEX_FILE, payload)
    if not ok then
        logger.warn("GDriveStream: Failed to sync reading index:", err)
        return false, err
    end
    return true
end

return ProgressStore
