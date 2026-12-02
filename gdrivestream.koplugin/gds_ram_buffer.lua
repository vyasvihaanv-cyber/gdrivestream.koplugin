-- Strict RAM-only (/tmp tmpfs) ephemeral streaming buffer for KOReader.
-- Ensures books are NEVER downloaded to Kindle/e-reader flash storage (/mnt/us).
-- Every streamed book lives exclusively in kernel tmpfs RAM while open and is
-- immediately purged when closed, switched, or when KOReader exits.

local lfs = require("libs/libkoreader-lfs")
local logger = require("logger")

local ok_util, util = pcall(require, "util")
local ok_ffi_util, ffiutil = pcall(require, "ffi/util")
local ok_history, ReadHistory = pcall(require, "readhistory")

local RamBuffer = {}

local RAM_SUBDIR_NAME = "gdrivestream_ram"
local CANDIDATE_DIRS = { "/tmp", "/dev/shm", "/var/tmp" }

-- Module-level singleton state shared between FileManager and ReaderUI instances
local _state = {
    base_dir = nil,
    mount_point = nil,
    fs_type = nil,
    is_ram_backed = false,
    active_session = nil, -- { file_id, file_name, ram_path, session_dir, bytes, ext, is_gdoc }
}

local function shellQuote(s)
    return "'" .. tostring(s):gsub("'", "'\\''") .. "'"
end

local function dirExists(path)
    if not path then
        return false
    end
    local attr = lfs.attributes(path)
    return attr and attr.mode == "directory"
end

local function ensureDir(path)
    if dirExists(path) then
        return true
    end
    if ok_util and util and util.makePath then
        local ok = util.makePath(path)
        if ok or dirExists(path) then
            return true
        end
    end
    -- Fallback recursive mkdir via lfs
    local built = path:sub(1, 1) == "/" and "/" or ""
    for part in path:gmatch("[^/]+") do
        built = (built == "/" or built == "") and (built .. part) or (built .. "/" .. part)
        if not dirExists(built) then
            local ok, err = lfs.mkdir(built)
            if not ok and not dirExists(built) then
                return false, err
            end
        end
    end
    return dirExists(path)
end

local function isWritableDir(dir)
    if not dirExists(dir) then
        return false
    end
    local probe = dir .. "/.gds_probe_" .. tostring(os.time()) .. "_" .. tostring(math.random(10000, 99999))
    local fh = io.open(probe, "wb")
    if not fh then
        return false
    end
    fh:write("1")
    fh:close()
    os.remove(probe)
    return true
end

--- Parse Linux /proc/mounts and return list of { mountpoint, fstype }.
function RamBuffer.readProcMounts(mounts_path)
    local path = mounts_path or "/proc/mounts"
    local fh = io.open(path, "r")
    if not fh then
        return nil
    end
    local mounts = {}
    for line in fh:lines() do
        local _, mp, fstype = line:match("^(%S+)%s+(%S+)%s+(%S+)")
        if mp and fstype then
            -- Unescape octal spaces (\040)
            mp = mp:gsub("\\040", " ")
            table.insert(mounts, { mountpoint = mp, fstype = fstype })
        end
    end
    fh:close()
    return mounts
end

--- Find the mount entry covering `target_path` (longest mountpoint prefix match).
function RamBuffer.findMountForPath(target_path, mounts)
    mounts = mounts or RamBuffer.readProcMounts()
    if not mounts then
        return nil
    end
    local normalized = target_path:gsub("/+$", "")
    if normalized == "" then
        normalized = "/"
    end

    local best = nil
    local best_len = -1
    for _, m in ipairs(mounts) do
        local mp = m.mountpoint:gsub("/+$", "")
        if mp == "" then
            mp = "/"
        end
        local matches = false
        if mp == "/" then
            matches = true
        elseif normalized == mp then
            matches = true
        elseif normalized:sub(1, #mp + 1) == mp .. "/" then
            matches = true
        end
        if matches and #mp > best_len then
            best = m
            best_len = #mp
        end
    end
    return best
end

--- Check whether a filesystem type is purely RAM-backed (zero flash storage).
function RamBuffer.isRamFsType(fstype)
    return fstype == "tmpfs" or fstype == "ramfs"
end

--- Detect and initialize the RAM-only base directory.
-- When strict_ram_only is true (default), ONLY accepts verified tmpfs/ramfs mounts.
function RamBuffer.detectBaseDir(strict_ram_only, opts)
    opts = opts or {}
    local mounts = opts.mounts or RamBuffer.readProcMounts(opts.mounts_path)
    local candidates = opts.candidates or CANDIDATE_DIRS

    -- 1. Prefer verified tmpfs / ramfs mountpoints
    if mounts then
        for _, dir in ipairs(candidates) do
            local m = RamBuffer.findMountForPath(dir, mounts)
            if m and RamBuffer.isRamFsType(m.fstype) and isWritableDir(dir) then
                local base = dir:gsub("/+$", "") .. "/" .. RAM_SUBDIR_NAME
                if ensureDir(base) then
                    _state.base_dir = base
                    _state.mount_point = m.mountpoint
                    _state.fs_type = m.fstype
                    _state.is_ram_backed = true
                    return base, true, m.fstype
                end
            end
        end
    end

    if strict_ram_only ~= false then
        _state.base_dir = nil
        _state.is_ram_backed = false
        return nil, false, "No writable RAM-backed tmpfs mount found (/tmp or /dev/shm). Refusing to write books to flash storage while Strict RAM-Only mode is enabled."
    end

    -- Non-strict fallback (for non-tmpfs environments like Android where /tmp isn't tmpfs)
    for _, dir in ipairs(candidates) do
        if isWritableDir(dir) then
            local base = dir:gsub("/+$", "") .. "/" .. RAM_SUBDIR_NAME
            if ensureDir(base) then
                _state.base_dir = base
                _state.mount_point = dir
                _state.fs_type = "ephemeral"
                _state.is_ram_backed = false
                return base, false, "ephemeral"
            end
        end
    end

    return nil, false, "No writable temporary directory available."
end

function RamBuffer.getBaseDir(strict_ram_only)
    if _state.base_dir and dirExists(_state.base_dir) then
        if strict_ram_only ~= false and not _state.is_ram_backed then
            return RamBuffer.detectBaseDir(true)
        end
        return _state.base_dir, _state.is_ram_backed, _state.fs_type
    end
    return RamBuffer.detectBaseDir(strict_ram_only)
end

--- Parse `df -Pk` or `df -k` output to extract (total_bytes, used_bytes, avail_bytes).
-- Handles both single-line and BusyBox 2-line wrapped df output.
function RamBuffer.parseDfOutput(output)
    if type(output) ~= "string" or output == "" then
        return nil
    end
    local lines = {}
    for line in output:gmatch("[^\r\n]+") do
        if line:match("%S") then
            table.insert(lines, line)
        end
    end
    if #lines < 2 then
        return nil
    end

    -- Combine all lines after header so wrapped BusyBox lines parse identically
    local body = table.concat(lines, " ", 2)
    -- Match: <1k-blocks> <used> <available> <pct>%
    local total_k, used_k, avail_k = body:match("(%d+)%s+(%d+)%s+(%d+)%s+%d+%%")
    if total_k and avail_k then
        return tonumber(total_k) * 1024, tonumber(used_k) * 1024, tonumber(avail_k) * 1024
    end
    return nil
end

--- Query total, used, and available bytes in the RAM tmpfs directory (cached 5s for default/base dir).
function RamBuffer.getRamDiskStats(dir)
    local target = dir or _state.base_dir or "/tmp"
    local use_cache = (dir == nil or dir == _state.base_dir)
    local now = os.time()
    if use_cache and _state.stats_cache and _state.stats_dir == target and (now - (_state.stats_ts or 0)) < 5 then
        return _state.stats_cache
    end
    local cmd = "df -Pk " .. shellQuote(target) .. " 2>/dev/null || df -k " .. shellQuote(target) .. " 2>/dev/null"
    local p = io.popen(cmd, "r")
    if not p then
        return nil
    end
    local out = p:read("*a")
    p:close()
    local total_b, used_b, avail_b = RamBuffer.parseDfOutput(out)
    if not avail_b then
        return nil
    end
    local res = {
        total_bytes = total_b,
        used_bytes = used_b,
        avail_bytes = avail_b,
    }
    if use_cache then
        _state.stats_cache = res
        _state.stats_ts = now
        _state.stats_dir = target
    end
    return res
end

--- Calculate total bytes currently occupied inside our RAM stream directory.
function RamBuffer.getCurrentBufferUsage(base_dir)
    local root = base_dir or _state.base_dir
    if not root or not dirExists(root) then
        return 0, 0
    end
    local total_bytes = 0
    local file_count = 0

    local function walk(d)
        local ok, iter, dir_obj = pcall(lfs.dir, d)
        if not ok then
            return
        end
        for entry in iter, dir_obj do
            if entry ~= "." and entry ~= ".." then
                local full = d .. "/" .. entry
                local attr = lfs.attributes(full)
                if attr then
                    if attr.mode == "directory" then
                        walk(full)
                    elseif attr.mode == "file" then
                        total_bytes = total_bytes + (attr.size or 0)
                        file_count = file_count + 1
                    end
                end
            end
        end
    end

    walk(root)
    return total_bytes, file_count
end

--- Sanitize a Drive filename for safe POSIX path usage inside RAM tmpfs.
function RamBuffer.sanitizeFilename(name, fallback_ext)
    local s = tostring(name or "book"):gsub("[/\\:%*%?\"<>|%c]", "_")
    s = s:gsub("^%.+", ""):gsub("%s+", " "):gsub("^%s+", ""):gsub("%s+$", "")
    if s == "" then
        s = "streamed_book"
    end
    -- Keep filename concise so path + .sdr never exceeds filesystem limits
    if #s > 120 then
        local ext = s:match("(%.[^%.]+)$") or ""
        if #ext > 12 then
            ext = ""
        end
        s = s:sub(1, 120 - #ext) .. ext
    end
    if fallback_ext and fallback_ext ~= "" then
        local lower = s:lower()
        local wanted = "." .. fallback_ext:lower():gsub("^%.", "")
        if lower:sub(-#wanted) ~= wanted then
            s = s .. wanted
        end
    end
    return s
end

--- Recursively delete a directory and all files inside it.
function RamBuffer.purgePath(path)
    if not path or path == "" or path == "/" or path == "/tmp" or path == "/dev/shm" then
        return false
    end
    local attr = lfs.attributes(path)
    if not attr then
        return true
    end
    if attr.mode == "file" or attr.mode == "link" then
        return os.remove(path) ~= nil
    end
    if ok_ffi_util and ffiutil and ffiutil.purgeDir then
        local ok = pcall(ffiutil.purgeDir, path)
        if ok and not lfs.attributes(path) then
            return true
        end
    end
    -- Pure Lua recursive fallback
    local ok, iter, dir_obj = pcall(lfs.dir, path)
    if ok then
        for entry in iter, dir_obj do
            if entry ~= "." and entry ~= ".." then
                RamBuffer.purgePath(path .. "/" .. entry)
            end
        end
    end
    return lfs.rmdir(path) ~= nil
end

--- Scrub a streamed RAM file path from KOReader's ReadHistory so dead /tmp entries never appear.
function RamBuffer.removeFromReadHistory(ram_path)
    if not ram_path or ram_path == "" then
        return
    end
    if ok_history and ReadHistory and ReadHistory.removeItemByPath then
        pcall(function()
            ReadHistory:removeItemByPath(ram_path)
        end)
    end
end

local _purge_hooks = {}

--- Register a callback invoked at the start of every purgeAll() (e.g. to stop audio playback
-- before its FIFO / pid file are removed). Registering the same function twice is a no-op.
function RamBuffer.addPurgeHook(fn)
    if type(fn) ~= "function" then
        return
    end
    for _, existing in ipairs(_purge_hooks) do
        if existing == fn then
            return
        end
    end
    table.insert(_purge_hooks, fn)
end

--- Purge ALL files inside the RAM buffer directory (leaving the empty directory or removing it).
function RamBuffer.purgeAll()
    for _, hook in ipairs(_purge_hooks) do
        local ok, err = pcall(hook)
        if not ok then
            logger.warn("GDriveStream: purge hook failed", err)
        end
    end
    local purged_path = _state.active_session and _state.active_session.ram_path or nil
    _state.active_session = nil

    if purged_path then
        RamBuffer.removeFromReadHistory(purged_path)
    end

    -- Purge known base_dir AND any candidate /tmp/gdrivestream_ram left from prior runs
    local dirs_to_clean = {}
    if _state.base_dir then
        dirs_to_clean[_state.base_dir] = true
    end
    for _, cand in ipairs(CANDIDATE_DIRS) do
        dirs_to_clean[cand .. "/" .. RAM_SUBDIR_NAME] = true
    end

    for dir, _ in pairs(dirs_to_clean) do
        if dirExists(dir) then
            local ok, iter, dir_obj = pcall(lfs.dir, dir)
            if ok then
                for entry in iter, dir_obj do
                    if entry ~= "." and entry ~= ".." then
                        RamBuffer.purgePath(dir .. "/" .. entry)
                    end
                end
            end
        end
    end
    logger.dbg("GDriveStream: RAM buffer purged completely")
    _state.stats_cache = nil
    _state.stats_ts = nil
end

--- Purge a specific streamed file/session from RAM.
function RamBuffer.purgeSession(ram_path)
    local target = ram_path or (_state.active_session and _state.active_session.ram_path)
    if not target then
        return
    end
    RamBuffer.removeFromReadHistory(target)

    if _state.active_session and _state.active_session.ram_path == target then
        local sdir = _state.active_session.session_dir
        _state.active_session = nil
        if sdir then
            RamBuffer.purgePath(sdir)
        else
            RamBuffer.purgePath(target)
        end
        _state.stats_cache = nil
        _state.stats_ts = nil
        logger.dbg("GDriveStream: Purged active RAM session", target)
        return
    end

    -- Also support purging by matching path prefix inside base_dir
    if RamBuffer.isStreamedPath(target) then
        local parent = target:match("^(.+)/[^/]+$")
        RamBuffer.purgePath(target)
        -- If parent is a per-file_id session folder inside RAM_SUBDIR_NAME, remove it too
        if parent and parent:find("/" .. RAM_SUBDIR_NAME .. "/", 1, true) then
            RamBuffer.purgePath(parent)
        end
        _state.stats_cache = nil
        _state.stats_ts = nil
    end
end

--- Check whether a filesystem path belongs to our RAM stream buffer.
function RamBuffer.isStreamedPath(path)
    if type(path) ~= "string" or path == "" then
        return false
    end
    if _state.base_dir and path:sub(1, #_state.base_dir + 1) == _state.base_dir .. "/" then
        return true
    end
    for _, cand in ipairs(CANDIDATE_DIRS) do
        local prefix = cand .. "/" .. RAM_SUBDIR_NAME .. "/"
        if path:sub(1, #prefix) == prefix then
            return true
        end
    end
    return false
end

--- Extract Drive file_id from a RAM stream path (/tmp/gdrivestream_ram/<file_id>/<book>).
function RamBuffer.extractFileIdFromPath(path)
    if type(path) ~= "string" then
        return nil
    end
    local id = path:match("/" .. RAM_SUBDIR_NAME .. "/([^/]+)/")
    return id
end

--- Parse `/proc/meminfo` for safely available kernel RAM (`MemAvailable`, or `MemFree` + `Cached` fallback).
function RamBuffer.getMemAvailableBytes(meminfo_path)
    local fh = io.open(meminfo_path or "/proc/meminfo", "r")
    if not fh then
        return nil
    end
    local content = fh:read("*a")
    fh:close()
    if not content or content == "" then
        return nil
    end
    local avail_kb = tonumber(content:match("MemAvailable:%s*(%d+)%s*kB"))
    if avail_kb then
        return avail_kb * 1024
    end
    local free_kb = tonumber(content:match("MemFree:%s*(%d+)%s*kB")) or 0
    local cached_kb = tonumber(content:match("Cached:%s*(%d+)%s*kB")) or 0
    if free_kb + cached_kb > 0 then
        return (free_kb + cached_kb) * 1024
    end
    return nil
end

--- Check whether a book of `expected_bytes` fits safely in RAM tmpfs without risking OOM.
-- Returns: ok (bool), max_allowed_bytes (number), reason_or_nil (string)
function RamBuffer.checkSpaceForBook(expected_bytes, config, opts)
    opts = opts or {}
    local strict = config:get("strict_ram_only") ~= false
    local base_dir, is_ram, err_msg = RamBuffer.getBaseDir(strict)
    if not base_dir then
        return false, 0, err_msg
    end

    local max_ram_bytes = (tonumber(config:get("max_ram_mb")) or 24) * 1024 * 1024
    local headroom_bytes = (tonumber(config:get("ram_headroom_mb")) or 4) * 1024 * 1024

    local stats = RamBuffer.getRamDiskStats(base_dir)
    local current_buf_bytes = RamBuffer.getCurrentBufferUsage(base_dir)

    -- Effective available space after purging our own previous buffer
    local effective_cap = max_ram_bytes
    if stats and stats.avail_bytes then
        local avail_after_purge = stats.avail_bytes + current_buf_bytes - headroom_bytes
        if avail_after_purge < effective_cap then
            effective_cap = avail_after_purge
        end
    end

    -- Also guard against low physical RAM on 256 MB Kindles where tmpfs df shows plenty of cap
    if is_ram and opts.meminfo_path ~= false then
        local mem_avail = RamBuffer.getMemAvailableBytes(opts.meminfo_path)
        if mem_avail then
            local safe_mem = mem_avail + current_buf_bytes - headroom_bytes
            if safe_mem < effective_cap then
                effective_cap = safe_mem
            end
        end
    end

    if effective_cap <= 0 then
        return false, 0, string.format(
            "Insufficient free RAM in %s (headroom: %d MB). Close heavy apps or lower RAM headroom in settings.",
            _state.mount_point or "/tmp",
            math.floor(headroom_bytes / (1024 * 1024))
        )
    end

    local size = tonumber(expected_bytes) or 0
    if size > 0 and size > effective_cap then
        return false, effective_cap, string.format(
            "Book is %s, which exceeds safe RAM stream limit (%s available in %s). Nothing was downloaded to device storage.",
            RamBuffer.formatBytes(size),
            RamBuffer.formatBytes(effective_cap),
            _state.mount_point or "/tmp"
        )
    end

    return true, effective_cap, nil
end

--- Prepare a clean per-book RAM session directory and target file path.
-- Purges any previously streamed book first (single-active-book RAM policy).
function RamBuffer.prepareSession(file_meta, config)
    local strict = config:get("strict_ram_only") ~= false
    local base_dir, is_ram, fs_or_err = RamBuffer.getBaseDir(strict)
    if not base_dir then
        return nil, fs_or_err
    end

    -- Enforce single-active-book RAM budget: purge prior streamed books first
    RamBuffer.purgeAll()

    local safe_id = tostring(file_meta.id or "book"):gsub("[^%w_%-]", "_")
    local fallback_ext = file_meta.is_gdoc and "epub" or file_meta.ext
    local safe_name = RamBuffer.sanitizeFilename(file_meta.name, fallback_ext)
    local session_dir = base_dir .. "/" .. safe_id
    local ok, err = ensureDir(session_dir)
    if not ok then
        return nil, "Failed to create RAM session folder: " .. tostring(err)
    end

    local ram_path = session_dir .. "/" .. safe_name
    local session = {
        file_id = file_meta.id,
        file_name = file_meta.name,
        ram_path = ram_path,
        session_dir = session_dir,
        bytes = 0,
        ext = fallback_ext or (safe_name:match("%.([^%.]+)$") or ""):lower(),
        is_gdoc = not not file_meta.is_gdoc,
        is_ram_backed = is_ram,
        fs_type = fs_or_err,
    }
    return session
end

function RamBuffer.setActiveSession(session)
    _state.active_session = session
end

function RamBuffer.getActiveSession()
    return _state.active_session
end

--- Create a byte-capped ltn12 sink writing directly into a RAM tmpfs file.
-- Automatically aborts & deletes the partial file if `max_bytes` is exceeded.
function RamBuffer.createCappedFileSink(file_path, max_bytes, on_progress)
    local fh, open_err = io.open(file_path, "wb")
    if not fh then
        return nil, "Cannot open RAM buffer file: " .. tostring(open_err)
    end

    -- Large write buffer: socket chunks are ~8KB; batching them into 256KB writes
    -- cuts syscalls/flash write amplification during book downloads.
    pcall(function() fh:setvbuf("full", 262144) end)

    local written = 0
    local aborted = false
    local abort_reason = nil
    local closed = false

    local function closeHandle()
        if not closed then
            closed = true
            fh:close()
        end
    end

    local function sink(chunk, err)
        if chunk == nil then
            closeHandle()
            if err then
                aborted = true
                abort_reason = tostring(err)
                os.remove(file_path)
                return nil, err
            end
            return 1
        end
        if chunk == "" then
            return 1
        end
        local next_total = written + #chunk
        if max_bytes and max_bytes > 0 and next_total > max_bytes then
            aborted = true
            abort_reason = "Stream exceeded RAM buffer limit (" .. RamBuffer.formatBytes(max_bytes) .. ")"
            closeHandle()
            os.remove(file_path)
            return nil, abort_reason
        end
        local ok, write_err = fh:write(chunk)
        if not ok then
            aborted = true
            abort_reason = "RAM write failed: " .. tostring(write_err)
            closeHandle()
            os.remove(file_path)
            return nil, abort_reason
        end
        written = next_total
        if on_progress then
            pcall(on_progress, written)
        end
        return 1
    end

    return sink, {
        getBytesWritten = function() return written end,
        wasAborted = function() return aborted, abort_reason end,
        close = closeHandle,
    }
end

function RamBuffer.formatBytes(bytes)
    local n = tonumber(bytes) or 0
    if n < 1024 then
        return string.format("%d B", n)
    elseif n < 1024 * 1024 then
        return string.format("%.1f KB", n / 1024)
    elseif n < 1024 * 1024 * 1024 then
        return string.format("%.1f MB", n / (1024 * 1024))
    else
        return string.format("%.2f GB", n / (1024 * 1024 * 1024))
    end
end

function RamBuffer.invalidateStatsCache()
    _state.stats_cache = nil
    _state.stats_ts = nil
    _state.stats_dir = nil
end

function RamBuffer.getStatusLine(config)
    local strict = config and (config:get("strict_ram_only") ~= false) or true
    local base_dir, is_ram, fs_type = RamBuffer.getBaseDir(strict)
    if not base_dir then
        return "RAM buffer unavailable"
    end
    local used_buf = RamBuffer.getCurrentBufferUsage(base_dir)
    local now = os.time()
    local stats = _state.stats_cache
    if not stats or _state.stats_dir ~= base_dir or (now - (_state.stats_ts or 0)) >= 15 then
        stats = RamBuffer.getRamDiskStats(base_dir)
        _state.stats_cache = stats
        _state.stats_ts = now
        _state.stats_dir = base_dir
    end
    local free_str = stats and RamBuffer.formatBytes(stats.avail_bytes) or "?"
    local tag = is_ram and ("RAM " .. (fs_type or "tmpfs")) or "ephemeral"
    return string.format("%s: %s active / %s free", tag, RamBuffer.formatBytes(used_buf), free_str)
end

-- Exposed for testing
function RamBuffer._resetStateForTests()
    _state = {
        base_dir = nil,
        mount_point = nil,
        fs_type = nil,
        is_ram_backed = false,
        active_session = nil,
        stats_cache = nil,
        stats_ts = nil,
        stats_dir = nil,
    }
end

RamBuffer.ensureDir = ensureDir

return RamBuffer
