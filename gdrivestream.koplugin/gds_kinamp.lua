-- KinAMP backend driver for Google Drive Stream (gdrivestream.koplugin).
--
-- On Kindle, KinAMP-minimal owns the GStreamer `mixersink` + Bluetooth keepalive
-- pipeline and accepts newline commands over `/tmp/kinamp_cmd` while reporting
-- decoded playback position in `/tmp/kinamp_status`.
--
-- Two zero-flash-storage transport modes:
--   1. Loopback HTTP proxy (127.0.0.1:<ephemeral>) for MP3, OGG, FLAC, WAV, AAC:
--      Drive Range chunks -> RAM queue -> TCP socket -> KinAMP-minimal.
--      Audio bytes never touch flash or even a temporary file, regardless of book size.
--   2. RAM-tmpfs playback for M4B/M4A (only when the file fits inside the verified
--      RAM tmpfs limit; otherwise refused before downloading). MP4/M4B requires
--      random-access container seeking, which KinAMP only supports on local paths.

local logger = require("logger")
local RamBuffer = require("gds_ram_buffer")

local ok_ds, DataStorage = pcall(require, "datastorage")
local ok_lfs, lfs = pcall(require, "libs/libkoreader-lfs")
local ok_socket, socket = pcall(require, "socket")

local KinAMP = {}

KinAMP.STREAM_MIME = {
    mp3  = "audio/mpeg",
    aac  = "audio/aac",
    ogg  = "audio/ogg",
    oga  = "audio/ogg",
    flac = "audio/flac",
    wav  = "audio/wav",
}

KinAMP.FILE_EXTS = {
    m4b = true,
    m4a = true,
    mp4 = true,
}

local O_WRONLY, O_NONBLOCK = 1, 2048
local SIGPIPE = 13

local function shellQuote(s)
    return "'" .. tostring(s):gsub("'", "'\\''") .. "'"
end

local function trim(s)
    return (tostring(s or ""):gsub("^%s+", ""):gsub("%s+$", ""))
end

local function fileExists(path)
    if not path or path == "" then
        return false
    end
    if ok_lfs and lfs and lfs.attributes then
        return lfs.attributes(path, "mode") == "file"
    end
    local f = io.open(path, "rb")
    if f then
        f:close()
        return true
    end
    return false
end

local function dirExists(path)
    if not path or path == "" then
        return false
    end
    if ok_lfs and lfs and lfs.attributes then
        return lfs.attributes(path, "mode") == "directory"
    end
    return false
end

local _ffi_cache = nil
local function getFfi()
    if _ffi_cache ~= nil then
        return _ffi_cache
    end
    local ok, ffi = pcall(require, "ffi")
    if not ok then
        _ffi_cache = false
        return false
    end
    for _, d in ipairs({
        "int open(const char *pathname, int flags, ...);",
        "int close(int fd);",
        "long write(int fd, const void *buf, unsigned long count);",
        "void (*signal(int signum, void (*handler)(int)))(int);",
    }) do
        pcall(ffi.cdef, d)
    end
    pcall(function()
        ffi.C.signal(SIGPIPE, ffi.cast("void (*)(int)", 1))
    end)
    _ffi_cache = ffi
    return ffi
end

function KinAMP.getRuntimeDir(override)
    local d = trim(override or os.getenv("KINAMP_RUNTIME_DIR") or "")
    if d == "" then
        d = "/tmp"
    end
    d = d:gsub("/+$", "")
    return d == "" and "/" or d
end

function KinAMP.getCmdFifo(runtime_dir)
    return KinAMP.getRuntimeDir(runtime_dir) .. "/kinamp_cmd"
end

function KinAMP.getStatusFile(runtime_dir)
    return KinAMP.getRuntimeDir(runtime_dir) .. "/kinamp_status"
end

local function readSmallFile(path)
    local f = io.open(path, "r")
    if not f then
        return nil
    end
    local s = f:read(8192)
    f:close()
    return s
end

local function addUnique(list, seen, path)
    if type(path) ~= "string" or path == "" then
        return
    end
    local clean = path:gsub("/+$", "")
    if clean == "" then
        clean = "/"
    end
    if not seen[clean] then
        seen[clean] = true
        table.insert(list, clean)
    end
end

local function scanMatchingDirs(parent, list, seen)
    if not (ok_lfs and lfs and lfs.dir and dirExists(parent)) then
        return
    end
    local ok, iter, dobj = pcall(lfs.dir, parent)
    if not ok then
        return
    end
    for entry in iter, dobj do
        if entry ~= "." and entry ~= ".." and entry:lower():find("kinamp", 1, true) then
            local full = parent:gsub("/+$", "") .. "/" .. entry
            if dirExists(full) then
                addUnique(list, seen, full)
                addUnique(list, seen, full .. "/KinAMP")
                addUnique(list, seen, full .. "/kinamp")
            end
        end
    end
end

local function expandCandidateDir(d, list, seen, data_dir)
    if type(d) ~= "string" then
        return
    end
    local clean = trim(d):gsub("/+$", "")
    if clean == "" then
        return
    end
    addUnique(list, seen, clean)
    if clean:sub(1, 1) == "/" and not clean:match("^/mnt/") then
        addUnique(list, seen, "/mnt/us" .. clean)
        addUnique(list, seen, "/mnt/onboard" .. clean)
        if clean:match("^/koreader/?") and data_dir and data_dir ~= "." then
            addUnique(list, seen, data_dir .. clean:sub(#"/koreader" + 1))
        end
    end
    addUnique(list, seen, clean .. "/KinAMP")
    addUnique(list, seen, clean .. "/kinamp")
    if clean:sub(1, 1) == "/" and not clean:match("^/mnt/") then
        addUnique(list, seen, "/mnt/us" .. clean .. "/KinAMP")
        addUnique(list, seen, "/mnt/us" .. clean .. "/kinamp")
    end
end

local _plugin_dir = nil
local _install_cache = nil
local _neg_install_at = 0
local _neg_install_diag = nil

function KinAMP.setPluginDir(dir)
    if type(dir) == "string" and dir ~= "" then
        local clean = dir:gsub("/+$", "")
        if clean ~= _plugin_dir then
            _plugin_dir = clean
            _install_cache = nil
            _neg_install_at = 0
            _neg_install_diag = nil
        end
    end
end

function KinAMP.getPluginDir()
    return _plugin_dir
end

function KinAMP.invalidateInstallCache()
    _install_cache = nil
    _neg_install_at = 0
    _neg_install_diag = nil
end

--- Search built-in plugin bin/, standard, KUAL, KOReader, and nested locations for KinAMP.
-- Supports both KinAMP 3.x (startkinamp_koreader.sh with --daemon) and direct
-- KinAMP-minimal binaries when the KOReader launcher script is absent.
-- Returns descriptor { launcher, dir, binary, mode ("daemon"|"oneshot"), cmd_fn } or nil, diag.
function KinAMP.findInstall(opts)
    opts = opts or {}
    local use_cache = (not opts.dirs) and (not opts.file_exists_fn) and (not opts.dir_exists_fn) and (not opts.plugin_dir)
    if use_cache then
        if _install_cache and _install_cache.launcher and fileExists(_install_cache.launcher) then
            return _install_cache, {}
        end
        if _neg_install_at > 0 and (os.time() - _neg_install_at) < 30 then
            return nil, _neg_install_diag or {}
        end
    end
    local exists_file = opts.file_exists_fn or fileExists
    local exists_dir = opts.dir_exists_fn or dirExists
    local candidates = {}
    local seen = {}

    local data_dir = nil
    if ok_ds and DataStorage and DataStorage.getDataDir then
        local ok, dd = pcall(function() return DataStorage:getDataDir() end)
        if ok and dd and dd ~= "" then
            data_dir = dd:gsub("/+$", "")
        end
    end

    if opts.dirs then
        for _, d in ipairs(opts.dirs) do
            expandCandidateDir(d, candidates, seen, data_dir)
        end
    else
        local pdir = opts.plugin_dir or _plugin_dir
        if type(pdir) == "string" and pdir ~= "" then
            local clean_p = pdir:gsub("/+$", "")
            addUnique(candidates, seen, clean_p .. "/bin")
            addUnique(candidates, seen, clean_p .. "/bin/KinAMP")
            addUnique(candidates, seen, clean_p .. "/bin/kinamp")
            addUnique(candidates, seen, clean_p .. "/KinAMP")
            addUnique(candidates, seen, clean_p .. "/kinamp")
        end
        local env_dir = trim(os.getenv("KINAMP_DIR") or "")
        if env_dir ~= "" then
            expandCandidateDir(env_dir, candidates, seen, data_dir)
        end
        if data_dir and data_dir ~= "" then
            addUnique(candidates, seen, data_dir .. "/kinamp")
            addUnique(candidates, seen, data_dir .. "/KinAMP")
            addUnique(candidates, seen, data_dir .. "/plugins/kinamp.koplugin")
            addUnique(candidates, seen, data_dir .. "/plugins/kinamp.koplugin/kinamp")
            addUnique(candidates, seen, data_dir .. "/plugins/kinamp.koplugin/KinAMP")
            if data_dir ~= "." then
                local parent = data_dir:match("^(.+)/[^/]+$")
                if parent then
                    addUnique(candidates, seen, parent .. "/KinAMP")
                    addUnique(candidates, seen, parent .. "/kinamp")
                end
            end
        end
        for _, fixed in ipairs({
            "/mnt/us/KinAMP",
            "/mnt/us/kinamp",
            "/mnt/us/koreader/kinamp",
            "/mnt/us/koreader/KinAMP",
            "/mnt/us/koreader/plugins/kinamp.koplugin",
            "/mnt/us/koreader/plugins/kinamp.koplugin/kinamp",
            "/mnt/us/koreader/plugins/kinamp.koplugin/KinAMP",
            "/mnt/us/extensions/KinAMP",
            "/mnt/us/extensions/kinamp",
            "/mnt/us/apps/KinAMP",
            "/mnt/onboard/.adds/kinamp",
            "/mnt/onboard/KinAMP",
        }) do
            addUnique(candidates, seen, fixed)
        end
        scanMatchingDirs("/mnt/us", candidates, seen)
        scanMatchingDirs("/mnt/us/extensions", candidates, seen)
        scanMatchingDirs("/mnt/us/koreader/plugins", candidates, seen)
        if data_dir and data_dir ~= "." then
            scanMatchingDirs(data_dir, candidates, seen)
            scanMatchingDirs(data_dir .. "/plugins", candidates, seen)
        end
    end

    local diag = { checked = candidates, gui_only_dir = nil, plugin_only_dir = nil }

    local minimal_bins = {
        { bin = "KinAMP-minimal-gst",   lib = "libs_hf" },
        { bin = "KinAMP-minimal",       lib = "libs_hf" },
        { bin = "KinAMP-minimal-pw2",   lib = "libs_pw2" },
        { bin = "KinAMP-minimal-armel", lib = "libs_pw2" },
    }
    local function hasMinimalBinary(d)
        for _, b in ipairs(minimal_bins) do
            if exists_file(d .. "/" .. b.bin) then
                return true
            end
        end
        return false
    end

    for _, dir in ipairs(candidates) do
        if exists_dir(dir) then
            for _, script in ipairs({ "startkinamp_koreader.sh", "startkinamp_kobo.sh" }) do
                local full = dir .. "/" .. script
                if exists_file(full) then
                    local body = readSmallFile(full) or ""
                    local hardcoded_missing = (script == "startkinamp_koreader.sh")
                        and body:find("KINAMP_DIR=/mnt/us/KinAMP", 1, true)
                        and dir ~= "/mnt/us/KinAMP"
                        and not exists_dir("/mnt/us/KinAMP")
                        and hasMinimalBinary(dir)
                    if not hardcoded_missing then
                        local is_v2 = (script == "startkinamp_koreader.sh") and not body:find("--daemon", 1, true)
                        local info = {
                            launcher = full,
                            dir = dir,
                            mode = is_v2 and "oneshot" or "daemon",
                        }
                        if use_cache then
                            _install_cache = info
                        end
                        return info, diag
                    end
                end
            end

            -- Fallback: no usable launcher script, check for KinAMP-minimal* binary directly
            for _, b in ipairs(minimal_bins) do
                local bpath = dir .. "/" .. b.bin
                if exists_file(bpath) then
                    -- Prefer matching armhf vs soft-float when both binaries sit side by side
                    local is_hf = exists_file("/lib/ld-linux-armhf.so.3")
                    local pick = b
                    if not is_hf and exists_file(dir .. "/KinAMP-minimal-pw2") then
                        pick = { bin = "KinAMP-minimal-pw2", lib = "libs_pw2" }
                    elseif not is_hf and exists_file(dir .. "/KinAMP-minimal-armel") then
                        pick = { bin = "KinAMP-minimal-armel", lib = "libs_pw2" }
                    elseif pick.bin == "KinAMP-minimal-gst" and exists_file(dir .. "/KinAMP-minimal") then
                        local has_gst010 = exists_file("/usr/lib/libgstreamer-0.10.so.0")
                            or exists_file("/lib/libgstreamer-0.10.so.0")
                        local has_gst10 = exists_file("/usr/lib/libgstreamer-1.0.so.0")
                            or exists_file("/lib/libgstreamer-1.0.so.0")
                            or exists_file("/usr/lib/arm-linux-gnueabihf/libgstreamer-1.0.so.0")
                        if has_gst010 and not has_gst10 then
                            pick = { bin = "KinAMP-minimal", lib = "libs_hf" }
                        end
                    end
                    local info = {
                        launcher = dir .. "/" .. pick.bin,
                        dir = dir,
                        binary = pick.bin,
                        libdir = pick.lib,
                        mode = "daemon",
                    }
                    if use_cache then
                        _install_cache = info
                    end
                    return info, diag
                end
            end

            if exists_file(dir .. "/startkinamp.sh") or exists_file(dir .. "/KinAMP")
                or exists_file(dir .. "/KinAMP-pw2") or exists_file(dir .. "/KinAMP-gst")
                or exists_file(dir .. "/KinAMP-armel") then
                diag.gui_only_dir = diag.gui_only_dir or dir
            end
            if exists_file(dir .. "/kinamp_config.lua") or exists_file(dir .. "/kinamp_backend.lua") then
                diag.plugin_only_dir = diag.plugin_only_dir or dir
            end
        end
    end
    if use_cache then
        _neg_install_at = os.time()
        _neg_install_diag = diag
    end
    return nil, diag
end

--- Write one or more newline-terminated commands atomically to `/tmp/kinamp_cmd`.
function KinAMP.send(runtime_dir, ...)
    local cmds = { ... }
    if #cmds == 0 then
        return false
    end
    local ffi = getFfi()
    if not ffi then
        return false
    end
    local fifo = KinAMP.getCmdFifo(runtime_dir)
    local fd = ffi.C.open(fifo, O_WRONLY + O_NONBLOCK)
    if fd < 0 then
        return false
    end
    local payload = table.concat(cmds, "\n") .. "\n"
    local written = tonumber(ffi.C.write(fd, payload, #payload))
    ffi.C.close(fd)
    return written ~= nil and written == #payload
end

--- Check whether a KinAMP-minimal daemon currently holds the read end of kinamp_cmd.
function KinAMP.isRunning(runtime_dir)
    local ffi = getFfi()
    if not ffi then
        return false
    end
    local fd = ffi.C.open(KinAMP.getCmdFifo(runtime_dir), O_WRONLY + O_NONBLOCK)
    if fd < 0 then
        return false
    end
    ffi.C.close(fd)
    return true
end

function KinAMP.isAvailable(opts)
    opts = opts or {}
    local running_fn = opts.is_running_fn or KinAMP.isRunning
    if running_fn(opts.runtime_dir) then
        return true, "running"
    end
    local info, diag = KinAMP.findInstall(opts)
    if info then
        return true, info.launcher, info.dir, info
    end
    return false, nil, nil, diag
end

function KinAMP.supportsExt(ext)
    ext = tostring(ext or ""):lower()
    return KinAMP.STREAM_MIME[ext] ~= nil or KinAMP.FILE_EXTS[ext] == true
end

function KinAMP.isStreamExt(ext)
    return KinAMP.STREAM_MIME[tostring(ext or ""):lower()] ~= nil
end

--- Safely parse `/tmp/kinamp_status` (returns table or nil).
function KinAMP.readStatus(runtime_dir)
    local ok, content = pcall(function()
        local fh = io.open(KinAMP.getStatusFile(runtime_dir), "r")
        if not fh then
            return nil
        end
        local data = fh:read("*a")
        fh:close()
        return data
    end)
    if not ok or not content or content == "" then
        return nil
    end
    local st = {}
    for line in content:gmatch("[^\r\n]+") do
        local k, v = line:match("^([%w_]+)=(.*)$")
        if k then
            st[k] = v
        end
    end
    st.pid = tonumber(st.pid)
    st.index = tonumber(st.index)
    st.count = tonumber(st.count)
    st.pos = tonumber(st.pos)
    st.dur = tonumber(st.dur)
    st.vol = tonumber(st.vol)
    return st
end

function KinAMP.defaultLaunch(install, extra_args)
    if not install then
        return false
    end
    local args = extra_args or "--idle"
    local cmd
    if type(install) == "string" then
        if install == "" then
            return false
        end
        cmd = string.format("nohup sh %s %s >/dev/null 2>&1 &", shellQuote(install), args)
    elseif install.binary and install.dir then
        local lib = install.libdir and ("LD_LIBRARY_PATH=" .. shellQuote(install.libdir .. "/") .. " ") or ""
        local dargs = (extra_args and extra_args ~= "") and ("--daemon " .. extra_args) or "--daemon --idle"
        cmd = string.format("cd %s && %snohup ./%s %s >/dev/null 2>&1 &",
            shellQuote(install.dir), lib, install.binary, dargs)
    elseif install.launcher then
        cmd = string.format("nohup sh %s %s >/dev/null 2>&1 &", shellQuote(install.launcher), args)
    else
        return false
    end
    logger.info("GDriveStream: Starting KinAMP:", cmd)
    return os.execute(cmd) == 0
end

local function bindIpv4(sock, host, port)
    local ctor = sock.tcp4 or sock.tcp
    if ctor then
        local s, cerr = ctor()
        if s then
            pcall(function() s:setoption("reuseaddr", true) end)
            local ok, berr = s:bind(host, port)
            if ok then
                local lok, lerr = s:listen(16)
                if lok then
                    return s
                end
                pcall(function() s:close() end)
                return nil, lerr
            end
            pcall(function() s:close() end)
            return nil, berr
        end
        if not sock.bind then
            return nil, cerr
        end
    end
    if sock.bind then
        return sock.bind(host, port)
    end
    return nil, "LuaSocket is unavailable"
end

local function defaultBind(host, port)
    local sock = ok_socket and socket
    if not sock then
        local ok, s = pcall(require, "socket")
        if ok then
            sock = s
        end
    end
    if not sock or (not sock.bind and not sock.tcp4 and not sock.tcp) then
        return nil, "LuaSocket is unavailable"
    end
    local s, err = bindIpv4(sock, host, port)
    if not s and port == 0 then
        for p = 18765, 18785 do
            s, err = bindIpv4(sock, host, p)
            if s then
                break
            end
        end
    end
    return s, err
end

local function makeHelpers(opts)
    local rdir = KinAMP.getRuntimeDir(opts.runtime_dir)
    return {
        rdir = rdir,
        is_running = opts.is_running_fn or function() return KinAMP.isRunning(rdir) end,
        send = opts.send_fn or function(...) return KinAMP.send(rdir, ...) end,
        read_status = opts.read_status_fn or function() return KinAMP.readStatus(rdir) end,
        launch = opts.launch_fn or KinAMP.defaultLaunch,
        bind = opts.bind_fn or defaultBind,
        now = opts.now_fn or os.time,
    }
end

local _token_seq = 0
local function nextToken()
    _token_seq = _token_seq + 1
    return string.format("%d_%d", os.time(), _token_seq)
end

---------------------------------------------------------------------------
-- Mode 1: Loopback HTTP proxy session (zero files on disk or tmpfs)
---------------------------------------------------------------------------

--- Create an audio handle backed by KinAMP-minimal playing `http://127.0.0.1:<port>/s/<tok>.<ext>`.
function KinAMP.createHttpSession(opts)
    opts = opts or {}
    local ext = tostring(opts.ext or "mp3"):lower()
    local mime = KinAMP.STREAM_MIME[ext]
    if not mime then
        return nil, "KinAMP cannot HTTP-stream ." .. ext
    end

    local H = makeHelpers(opts)
    local server, berr = H.bind("127.0.0.1", 0)
    if not server then
        return nil, "Cannot open loopback HTTP proxy for KinAMP: " .. tostring(berr)
    end
    server:settimeout(0)
    local _, port = server:getsockname()
    if not port then
        server:close()
        return nil, "Could not inspect bound loopback port"
    end

    local token = nextToken()
    local url_path = string.format("/s/%s.%s", token, ext)
    local url = string.format("http://127.0.0.1:%d%s", tonumber(port), url_path)

    local oneshot = false
    if not H.is_running() then
        local install = opts.install or opts.launcher or KinAMP.findInstall(opts)
        if not install then
            server:close()
            return nil, "KinAMP is not running and no KinAMP install was found (checked /mnt/us/KinAMP, koreader/kinamp, /mnt/us/extensions/KinAMP)"
        end
        if type(install) == "table" and install.mode == "oneshot" then
            oneshot = true
            H.launch(install, "--radio " .. shellQuote(url))
        else
            H.launch(install)
        end
    end

    local safe_title = tostring(opts.title or "Audiobook"):gsub("[\r\n]", " ")
    local resp_header = string.format(
        "HTTP/1.0 200 OK\r\nContent-Type: %s\r\nicy-name: %s\r\nConnection: close\r\n\r\n",
        mime, safe_title
    )

    local h = {
        mode = "http",
        supports_offset_write = true,
        oneshot = oneshot,
        url = url,
        url_path = url_path,
        pipe_size = 32768,
        connect_timeout = 12,
        server = server,
        client = nil,
        req_buf = "",
        req_done = false,
        hdr_pos = 1,
        ready = false,
        radio_sent = oneshot,
        saw_active = false,
        eof_at = nil,
        finished_eos = false,
        taken_over = false,
        killed = false,
        last_status = nil,
    }

    local function closeSockets()
        if h.client then
            pcall(function() h.client:close() end)
            h.client = nil
        end
        if h.server then
            pcall(function() h.server:close() end)
            h.server = nil
        end
    end

    local function closeClientOnly()
        if h.client then
            pcall(function() h.client:close() end)
            h.client = nil
        end
    end

    function h:open()
        if self.ready then
            return true
        end
        if not self.radio_sent then
            if not H.send("radio " .. self.url) then
                return false -- daemon still starting up
            end
            self.radio_sent = true
        end

        if not self.client then
            if not self.server then
                return nil, "Loopback server closed"
            end
            local c = self.server:accept()
            if not c then
                return false
            end
            c:settimeout(0)
            self.client = c
            self.req_buf = ""
            self.req_done = false
            self.hdr_pos = 1
        end

        if not self.req_done then
            for _ = 1, 8 do
                local chunk, rerr, partial = self.client:receive(4096)
                local got = chunk or partial
                if got and #got > 0 then
                    self.req_buf = self.req_buf .. got
                    if #self.req_buf > 16384 then
                        closeClientOnly()
                        return false
                    end
                end
                local hdr_end = self.req_buf:find("\r\n\r\n", 1, true) or self.req_buf:find("\n\n", 1, true)
                if hdr_end then
                    local req_line = self.req_buf:match("^([^\r\n]+)") or ""
                    local req_path = req_line:match("^GET%s+([^%s?]+)")
                    if req_path ~= self.url_path then
                        pcall(function() self.client:send("HTTP/1.0 404 Not Found\r\nConnection: close\r\n\r\n") end)
                        closeClientOnly()
                        return false
                    end
                    self.req_done = true
                    break
                end
                if rerr == "closed" then
                    closeClientOnly()
                    return false
                end
                if not chunk then
                    return false
                end
            end
            if not self.req_done then
                return false
            end
        end

        local last, serr, partial = self.client:send(resp_header, self.hdr_pos)
        if last then
            self.ready = true
            if self.server then
                pcall(function() self.server:close() end)
                self.server = nil
            end
            return true
        elseif serr == "timeout" then
            self.hdr_pos = (tonumber(partial) or (self.hdr_pos - 1)) + 1
            return false
        end
        closeSockets()
        return nil, "KinAMP closed connection before audio started (" .. tostring(serr) .. ")"
    end

    function h:write(data, start_pos)
        if not self.client then
            return nil, "KinAMP stream socket is not open"
        end
        local s = start_pos or 1
        local last, serr, partial = self.client:send(data, s, #data)
        if last then
            return last - s + 1
        elseif serr == "timeout" then
            local sent_to = tonumber(partial)
            if not sent_to or sent_to < s then
                return 0
            end
            return sent_to - s + 1
        end
        return nil, "KinAMP stopped reading audio stream (" .. tostring(serr) .. ")"
    end

    function h:finish_input()
        closeSockets()
        self.eof_at = H.now()
    end

    function h:alive()
        if self.killed then
            return false
        end
        if self.oneshot then
            local now = os.time()
            local running = self._pg_running
            if running == nil or self._pg_at ~= now then
                running = (os.execute("pgrep -f KinAMP-minimal >/dev/null 2>&1") == 0)
                self._pg_running, self._pg_at = running, now
            end
            if not running and self.eof_at then
                self.finished_eos = true
            end
            return running
        end
        local st = H.read_status()
        if st then
            if st.path == self.url then
                self.last_status = st
                if st.state == "playing" or st.state == "paused" then
                    self.saw_active = true
                end
            elseif self.saw_active and st.path ~= "" and st.path ~= self.url
                and (st.state == "playing" or st.state == "paused") then
                self.taken_over = true
                return false
            end
        end

        if self.eof_at then
            if st and st.state == "stopped" then
                self.finished_eos = true
                return false
            end
            if self.taken_over then
                return false
            end
            if not self.saw_active and (H.now() - self.eof_at >= 2) then
                self.finished_eos = true
                return false
            end
            return true
        end

        if self.saw_active and st and st.state == "stopped" then
            return false
        end
        if self.radio_sent and not H.is_running() then
            return false
        end
        return true
    end

    function h:position_seconds()
        local st = self.last_status or H.read_status()
        if st and st.path == self.url and st.pos and st.pos >= 0 then
            self.last_status = st
            return st.pos
        end
        return nil
    end

    function h:pause()
        if self.oneshot then
            os.execute("pkill -STOP -f KinAMP-minimal 2>/dev/null")
            return
        end
        local st = H.read_status()
        if not st or st.state ~= "paused" then
            H.send("pause")
        end
    end

    function h:resume()
        if self.oneshot then
            os.execute("pkill -CONT -f KinAMP-minimal 2>/dev/null")
            return
        end
        H.send("play")
    end

    function h:get_volume()
        if self.last_status and self.last_status.vol ~= nil then
            return self.last_status.vol
        end
        local st = H.read_status()
        if st and st.path == self.url then
            self.last_status = st
        end
        return st and st.vol or nil
    end

    function h:set_volume(pct)
        if self.oneshot then
            return nil, "Volume control requires KinAMP 3.0+"
        end
        pct = math.max(0, math.min(100, math.floor((tonumber(pct) or 100) + 0.5)))
        local ok, err = H.send("vol " .. tostring(pct))
        if ok and self.last_status then
            self.last_status.vol = pct
        end
        return ok, err
    end

    function h:kill()
        if self.killed then
            return
        end
        self.killed = true
        closeSockets()
        if self.oneshot then
            os.execute("pkill -CONT -f KinAMP-minimal 2>/dev/null; pkill -f KinAMP-minimal 2>/dev/null")
        elseif self.radio_sent and not self.taken_over then
            H.send("stop")
        end
    end

    return h
end

---------------------------------------------------------------------------
-- Mode 2: RAM-tmpfs local file session (for small M4B/M4A chapters)
---------------------------------------------------------------------------

--- Play a local RAM-tmpfs file via KinAMP (`load <m3u>` + `index 0` + optional `seek`).
function KinAMP.createRamFileSession(opts)
    opts = opts or {}
    local H = makeHelpers(opts)
    local ram_path = opts.ram_path
    local m3u_path = opts.dir .. "/kinamp_book.m3u"

    local f, ferr = io.open(m3u_path, "w")
    if not f then
        return nil, "Cannot write RAM playlist: " .. tostring(ferr)
    end
    f:write(ram_path .. "\n")
    f:close()

    if not H.is_running() then
        local install = opts.install or opts.launcher or KinAMP.findInstall(opts)
        if not install then
            os.remove(m3u_path)
            RamBuffer.purgePath(ram_path)
            return nil, "KinAMP is not running and no KinAMP install was found"
        end
        if type(install) == "table" and install.mode == "oneshot" then
            os.remove(m3u_path)
            RamBuffer.purgePath(ram_path)
            return nil, "Playing M4B/M4A via KinAMP requires KinAMP 3.0+ (with daemon/FIFO support)."
        end
        H.launch(install)
    end

    local h = {
        mode = "ram_file",
        ram_path = ram_path,
        m3u_path = m3u_path,
        connect_timeout = 12,
        started = false,
        saw_active = false,
        killed = false,
        taken_over = false,
        finished_eos = false,
        seek_sec = math.max(0, math.floor(tonumber(opts.ss) or 0)),
        last_status = nil,
    }

    function h:open()
        if self.started then
            return true
        end
        local cmds = { "load " .. m3u_path, "index 0" }
        if self.seek_sec > 0 then
            table.insert(cmds, "seek " .. tostring(self.seek_sec))
        end
        if not H.send(unpack(cmds)) then
            return false
        end
        self.started = true
        return true
    end

    function h:write()
        return 0
    end

    function h:finish_input()
    end

    function h:seek_in_place(seconds)
        seconds = math.max(0, math.floor(tonumber(seconds) or 0))
        if H.send("seek " .. tostring(seconds)) then
            self.seek_sec = seconds
            return true
        end
        return nil, "KinAMP is not responding"
    end

    function h:alive()
        if self.killed then
            return false
        end
        local st = H.read_status()
        if st then
            if st.path == ram_path then
                self.last_status = st
                if st.state == "playing" or st.state == "paused" then
                    self.saw_active = true
                elseif self.saw_active and st.state == "stopped" then
                    self.finished_eos = true
                    return false
                end
            elseif self.saw_active and st.path ~= "" and st.path ~= ram_path
                and (st.state == "playing" or st.state == "paused") then
                self.taken_over = true
                return false
            end
        end
        if self.started and not H.is_running() then
            return false
        end
        return true
    end

    function h:position_seconds()
        local st = self.last_status or H.read_status()
        if st and st.path == ram_path and st.pos and st.pos >= 0 then
            self.last_status = st
            return st.pos
        end
        return nil
    end

    function h:duration_seconds()
        local st = self.last_status or H.read_status()
        if st and st.path == ram_path and st.dur and st.dur > 0 then
            return st.dur
        end
        return nil
    end

    function h:pause()
        local st = H.read_status()
        if not st or st.state ~= "paused" then
            H.send("pause")
        end
    end

    function h:resume()
        H.send("play")
    end

    function h:get_volume()
        if self.last_status and self.last_status.vol ~= nil then
            return self.last_status.vol
        end
        local st = H.read_status()
        if st and st.path == ram_path then
            self.last_status = st
        end
        return st and st.vol or nil
    end

    function h:set_volume(pct)
        pct = math.max(0, math.min(100, math.floor((tonumber(pct) or 100) + 0.5)))
        local ok, err = H.send("vol " .. tostring(pct))
        if ok and self.last_status then
            self.last_status.vol = pct
        end
        return ok, err
    end

    function h:kill()
        if self.killed then
            return
        end
        self.killed = true
        if self.started and not self.taken_over then
            H.send("stop")
        end
        os.remove(m3u_path)
        RamBuffer.purgePath(ram_path)
    end

    return h
end

KinAMP.KINDLE_ENGINE_URL = "https://github.com/kbarni/KinAMP/releases/download/3.0.0/kinamp.zip"
KinAMP.KOBO_ENGINE_URL = "https://github.com/kbarni/KinAMP/releases/download/3.0.0/kinamp-kobo.zip"

local function copyEngineTree(src, dst)
    if ok_lfs and lfs and lfs.mkdir then
        lfs.mkdir(dst)
    else
        os.execute("mkdir -p " .. shellQuote(dst))
    end
    local count = 0
    for entry in lfs.dir(src) do
        if entry ~= "." and entry ~= ".." then
            local s = src .. "/" .. entry
            local d = dst .. "/" .. entry
            local mode = lfs.attributes(s, "mode")
            if mode == "directory" then
                local sub_ok, sub_n = copyEngineTree(s, d)
                if not sub_ok then return false, sub_n end
                count = count + (tonumber(sub_n) or 0)
            elseif mode == "file" then
                local in_fh = io.open(s, "rb")
                local out_fh = in_fh and io.open(d, "wb")
                if not out_fh then
                    if in_fh then in_fh:close() end
                    return false, "Cannot copy audio engine file: " .. tostring(d)
                end
                while true do
                    local chunk = in_fh:read(32768)
                    if not chunk or #chunk == 0 then break end
                    out_fh:write(chunk)
                end
                in_fh:close()
                out_fh:close()
                count = count + 1
            end
        end
    end
    return true, count
end

local function findEngineDirInStage(stage_dir)
    local checks = {
        stage_dir .. "/KinAMP",
        stage_dir .. "/kinamp",
        stage_dir .. "/koreader/kinamp",
        stage_dir .. "/koreader/plugins/kinamp.koplugin/kinamp",
        stage_dir .. "/koreader/plugins/kinamp.koplugin/KinAMP",
        stage_dir,
    }
    if ok_lfs and lfs and lfs.dir and dirExists(stage_dir) then
        for entry in lfs.dir(stage_dir) do
            if entry ~= "." and entry ~= ".." then
                local sub = stage_dir .. "/" .. entry
                if dirExists(sub) then
                    table.insert(checks, sub .. "/KinAMP")
                    table.insert(checks, sub .. "/kinamp")
                    table.insert(checks, sub)
                end
            end
        end
    end
    local bins = { "KinAMP-minimal-gst", "KinAMP-minimal", "KinAMP-minimal-pw2", "KinAMP-minimal-armel", "startkinamp_koreader.sh", "startkinamp_kobo.sh" }
    for _, d in ipairs(checks) do
        if dirExists(d) then
            for _, b in ipairs(bins) do
                if fileExists(d .. "/" .. b) then
                    return d
                end
            end
        end
    end
    return nil
end

--- Download & install the lightweight KinAMP-minimal audio engine directly into `<plugin_dir>/bin/`.
function KinAMP.installBuiltinEngine(plugin_dir, opts)
    opts = opts or {}
    local pdir = trim(plugin_dir or _plugin_dir or ""):gsub("/+$", "")
    if pdir == "" or pdir == "/" or not dirExists(pdir) then
        return nil, "Invalid plugin directory: " .. tostring(pdir)
    end
    local Updater = require("gds_updater")
    local upd = Updater:new{
        config = opts.config,
        api = opts.api,
        http_request = opts.http_request,
        plugin_dir = pdir,
        extract_fn = opts.extract_fn,
        temp_dir = opts.temp_dir,
    }
    local zip_url = opts.zip_url
    if not zip_url or zip_url == "" then
        local ok_dev, Dev = pcall(require, "device")
        if ok_dev and Dev and Dev.isKobo and Dev:isKobo() then
            zip_url = KinAMP.KOBO_ENGINE_URL
        else
            zip_url = KinAMP.KINDLE_ENGINE_URL
        end
    end

    local tmp_root = upd:_pickTempRoot()
    local stamp = tostring(os.time()) .. "_" .. tostring(math.random(1000, 9999))
    local zip_path = tmp_root .. "/gds_audio_engine_" .. stamp .. ".zip"
    local stage_dir = tmp_root .. "/gds_audio_stage_" .. stamp
    local dest_bin = pdir .. "/bin"

    local function cleanTmp()
        os.remove(zip_path)
        os.execute("rm -rf " .. shellQuote(stage_dir) .. " >/dev/null 2>&1")
    end

    local dl_ok, dl_err = upd:_downloadToFile(zip_url, zip_path)
    if not dl_ok then
        cleanTmp()
        return nil, "Failed to download audio engine: " .. tostring(dl_err)
    end

    local ext_ok, ext_err = upd:_extractZip(zip_path, stage_dir)
    if not ext_ok then
        cleanTmp()
        return nil, "Failed to extract audio engine archive: " .. tostring(ext_err)
    end

    local src_dir = findEngineDirInStage(stage_dir)
    if not src_dir then
        cleanTmp()
        return nil, "Archive did not contain KinAMP-minimal audio engine binaries"
    end

    local cp_ok, cp_err = copyEngineTree(src_dir, dest_bin)
    cleanTmp()
    if not cp_ok then
        return nil, tostring(cp_err)
    end

    -- Ensure binaries and helper scripts inside bin/ are executable
    for _, b in ipairs({ "KinAMP-minimal-gst", "KinAMP-minimal", "KinAMP-minimal-pw2", "KinAMP-minimal-armel", "startkinamp_koreader.sh", "startkinamp_kobo.sh" }) do
        if fileExists(dest_bin .. "/" .. b) then
            os.execute("chmod +x " .. shellQuote(dest_bin .. "/" .. b) .. " >/dev/null 2>&1")
        end
    end

    KinAMP.setPluginDir(pdir)
    KinAMP.invalidateInstallCache()
    local found = KinAMP.findInstall({ dirs = { dest_bin } })
    if not found then
        return nil, "Audio engine copied to " .. dest_bin .. " but could not be verified"
    end
    logger.info("GDriveStream: Installed built-in audio engine at", dest_bin)
    return {
        ok = true,
        dir = dest_bin,
        install = found,
        files_copied = tonumber(cp_err) or 0,
    }
end

return KinAMP
