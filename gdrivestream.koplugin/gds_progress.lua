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
        _synced_cloud = {},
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

--- Sync an audiobook progress record (`pos_seconds`, `track_index`, etc.) to Drive appDataFolder.
function ProgressStore:syncAudioProgress(key, rec)
    if not key or key == "" or type(rec) ~= "table" then
        return false, "Invalid audio progress payload"
    end
    if not self.config:get("sync_progress_to_drive") or not self.api then
        return false, "Drive sync disabled"
    end
    local payload = deepCopy(rec)
    payload.key = key
    payload.updated_at = tonumber(payload.updated_at or payload.updated) or os.time()
    local remote_name = "gdrivestream_audio_" .. safeFileId(key) .. ".json"
    local ok, err = self.api:writeAppDataJson(remote_name, payload)
    if not ok then
        logger.warn("GDriveStream: Failed to sync audiobook progress:", err)
        return false, err
    end
    return true
end

--- Fetch newer audiobook progress from Drive appDataFolder if available.
-- Returns latest_rec, updated_from_remote_bool.
function ProgressStore:fetchAudioProgress(key, local_rec)
    if not key or key == "" or not self.config:get("sync_progress_to_drive") or not self.api then
        return local_rec, false
    end
    local remote_name = "gdrivestream_audio_" .. safeFileId(key) .. ".json"
    local remote = self.api:readAppDataJson(remote_name)
    if type(remote) ~= "table" or not remote.track_index then
        return local_rec, false
    end
    local remote_ts = tonumber(remote.updated_at or remote.updated) or 0
    local local_ts = local_rec and tonumber(local_rec.updated_at or local_rec.updated) or 0
    if remote_ts > local_ts then
        if self.config and self.config.saveAudioProgress then
            self.config:saveAudioProgress(key, remote)
        end
        return remote, true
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
            self:captureOnClose(rec.file_id, path, rec.file_name)
            self.api = orig_api
            synced = synced + 1
        elseif not exists then
            cfg:untrackDownloadedBook(path)
            missing = missing + 1
        end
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

return ProgressStore
