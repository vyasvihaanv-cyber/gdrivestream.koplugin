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

--- Search the standard Kindle/Kobo locations for KinAMP's KOReader launcher script.
-- Returns launcher_path, install_dir (or nil).
function KinAMP.findInstall(opts)
    opts = opts or {}
    local exists_file = opts.file_exists_fn or fileExists
    local exists_dir = opts.dir_exists_fn or dirExists
    local candidates = opts.dirs
    if not candidates then
        candidates = {}
        local env_dir = trim(os.getenv("KINAMP_DIR") or "")
        if env_dir ~= "" then
            table.insert(candidates, env_dir)
        end
        if ok_ds and DataStorage and DataStorage.getDataDir then
            local ok, dd = pcall(function() return DataStorage:getDataDir() end)
            if ok and dd and dd ~= "" then
                table.insert(candidates, dd .. "/kinamp")
            end
        end
        table.insert(candidates, "/mnt/us/KinAMP")
        table.insert(candidates, "/mnt/onboard/.adds/kinamp")
        table.insert(candidates, "/mnt/onboard/KinAMP")
    end

    for _, raw_dir in ipairs(candidates) do
        local dir = raw_dir:gsub("/+$", "")
        if exists_dir(dir) then
            for _, script in ipairs({ "startkinamp_koreader.sh", "startkinamp_kobo.sh" }) do
                local full = dir .. "/" .. script
                if exists_file(full) then
                    return full, dir
                end
            end
        end
    end
    return nil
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
    local launcher, dir = KinAMP.findInstall(opts)
    if launcher then
        return true, launcher, dir
    end
    return false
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

function KinAMP.defaultLaunch(launcher)
    if not launcher or launcher == "" then
        return false
    end
    local cmd = string.format("nohup %s --idle >/dev/null 2>&1 &", shellQuote(launcher))
    logger.info("GDriveStream: Starting KinAMP daemon:", cmd)
    return os.execute(cmd) == 0
end

local function defaultBind(host, port)
    local sock = ok_socket and socket
    if not sock then
        local ok, s = pcall(require, "socket")
        if ok then
            sock = s
        end
    end
    if not sock or not sock.bind then
        return nil, "LuaSocket is unavailable"
    end
    local s, err = sock.bind(host, port)
    if not s and port == 0 then
        for p = 18765, 18785 do
            s, err = sock.bind(host, p)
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

    if not H.is_running() then
        local launcher = opts.launcher or KinAMP.findInstall(opts)
        if not launcher then
            server:close()
            return nil, "KinAMP daemon is not running and no startkinamp script was found"
        end
        H.launch(launcher)
    end

    local safe_title = tostring(opts.title or "Audiobook"):gsub("[\r\n]", " ")
    local resp_header = string.format(
        "HTTP/1.0 200 OK\r\nContent-Type: %s\r\nicy-name: %s\r\nConnection: close\r\n\r\n",
        mime, safe_title
    )

    local h = {
        mode = "http",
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
        radio_sent = false,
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

    function h:write(data)
        if not self.client then
            return nil, "KinAMP stream socket is not open"
        end
        local last, serr, partial = self.client:send(data, 1, #data)
        if last then
            return last
        elseif serr == "timeout" then
            return tonumber(partial) or 0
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
        local st = H.read_status()
        if not st or st.state ~= "paused" then
            H.send("pause")
        end
    end

    function h:resume()
        H.send("play")
    end

    function h:get_volume()
        local st = H.read_status()
        return st and st.vol or nil
    end

    function h:set_volume(pct)
        pct = math.max(0, math.min(100, math.floor((tonumber(pct) or 100) + 0.5)))
        return H.send("vol " .. tostring(pct))
    end

    function h:kill()
        if self.killed then
            return
        end
        self.killed = true
        closeSockets()
        if self.radio_sent and not self.taken_over then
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
        local launcher = opts.launcher or KinAMP.findInstall(opts)
        if not launcher then
            os.remove(m3u_path)
            RamBuffer.purgePath(ram_path)
            return nil, "KinAMP daemon is not running and no startkinamp script was found"
        end
        H.launch(launcher)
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
        local st = H.read_status()
        return st and st.vol or nil
    end

    function h:set_volume(pct)
        pct = math.max(0, math.min(100, math.floor((tonumber(pct) or 100) + 0.5)))
        return H.send("vol " .. tostring(pct))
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

return KinAMP
