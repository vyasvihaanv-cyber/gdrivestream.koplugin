-- Audiobook streaming engine for Google Drive Stream (gdrivestream.koplugin).
--
-- Zero-storage design:
--   * Audio is pulled from Google Drive with small HTTP Range requests (alt=media)
--     into a bounded in-memory read-ahead queue (Lua strings, never a file).
--   * The queue is pumped into an external player's stdin through a named pipe (FIFO)
--     that lives in the verified RAM tmpfs directory. A FIFO has no data blocks: bytes
--     pass kernel pipe memory only, so nothing is ever written to flash.
--   * Only a few numbers (track, position, speed) are persisted, via Config.
--
-- KOReader on Kindle has no audio decoder or output of its own. Playback therefore needs
-- (a) a jailbroken Kindle, (b) a Bluetooth audio route, and (c) a player binary that can
-- read audio from stdin (mpg123, mplayer, sox/play or ffplay), or a custom command.

local logger = require("logger")
local KinAMP = require("gds_kinamp")
local RamBuffer = require("gds_ram_buffer")
local Tags = require("gds_tags")

local ok_bt, Bluetooth = pcall(require, "gds_bluetooth")
local ok_bit, bit = pcall(require, "bit")
local ok_ui, UIManager = pcall(require, "ui/uimanager")
local ok_lfs, lfs = pcall(require, "libs/libkoreader-lfs")

local Audio = {}
Audio.__index = Audio

local TICK_SECONDS = 0.25
local CONNECT_TIMEOUT = 10
local PIPE_DEFAULT_BYTES = 65536
local SAVE_INTERVAL = 60
local MAX_FETCH_FAILURES = 6
local AUDIO_SUBDIR = "_audio"

-- Formats whose byte stream can be entered at any offset (frame-based, self-synchronizing).
Audio.BYTE_SEEKABLE = { mp3 = true, aac = true, ogg = true, oga = true, opus = true }

local EXTRA_PATH = "/usr/local/bin:/mnt/us/bin:/opt/bin:/mnt/us/koreader/bin"

local function shellQuote(s)
    return "'" .. tostring(s):gsub("'", "'\\''") .. "'"
end

local function trim(s)
    return (tostring(s or ""):gsub("^%s+", ""):gsub("%s+$", ""))
end

local function clamp(v, lo, hi)
    if v < lo then
        return lo
    elseif v > hi then
        return hi
    end
    return v
end

function Audio.formatTime(seconds)
    seconds = math.max(0, math.floor(tonumber(seconds) or 0))
    local h = math.floor(seconds / 3600)
    local m = math.floor((seconds % 3600) / 60)
    local s = seconds % 60
    if h > 0 then
        return string.format("%d:%02d:%02d", h, m, s)
    end
    return string.format("%d:%02d", m, s)
end

--- Short relative label for a unix timestamp ("5m ago"); "" when unknown.
function Audio.formatRelativeTime(epoch, now)
    epoch = tonumber(epoch)
    if not epoch or epoch <= 0 then
        return ""
    end
    local diff = math.max(0, (now or os.time()) - epoch)
    if diff < 60 then
        return "just now"
    elseif diff < 3600 then
        return string.format("%dm ago", math.floor(diff / 60))
    elseif diff < 86400 then
        return string.format("%dh ago", math.floor(diff / 3600))
    elseif diff < 7 * 86400 then
        return string.format("%dd ago", math.floor(diff / 86400))
    elseif diff < 30 * 86400 then
        return string.format("%dw ago", math.floor(diff / (7 * 86400)))
    elseif diff < 365 * 86400 then
        return string.format("%dmo ago", math.floor(diff / (30 * 86400)))
    end
    return string.format("%dy ago", math.floor(diff / (365 * 86400)))
end

---------------------------------------------------------------------------
-- Format sniffing (bitrate / duration estimates from the first chunk)
---------------------------------------------------------------------------

local function u32be(data, pos)
    local a, b, c, d = data:byte(pos, pos + 3)
    if not d then
        return nil
    end
    return a * 16777216 + b * 65536 + c * 256 + d
end

local MP3_BITRATES = {
    mpeg1_l3 = { 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320 },
    mpeg1_l2 = { 32, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 384 },
    mpeg2_l = { 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160 },
}
local MP3_SAMPLE_RATES = {
    [3] = { 44100, 48000, 32000 }, -- MPEG1
    [2] = { 22050, 24000, 16000 }, -- MPEG2
    [0] = { 11025, 12000, 8000 },  -- MPEG2.5
}

local function parseMp3Header(data, i)
    if not ok_bit then
        return nil
    end
    local b1, b2, b3 = data:byte(i, i + 2)
    if not b3 or b1 ~= 0xFF or bit.band(b2, 0xE0) ~= 0xE0 then
        return nil
    end
    local version = bit.rshift(bit.band(b2, 0x18), 3)
    local layer = bit.rshift(bit.band(b2, 0x06), 1)
    if version == 1 or (layer ~= 1 and layer ~= 2) then
        return nil -- reserved version, or Layer I / reserved layer
    end
    local br_idx = bit.rshift(b3, 4)
    local sr_idx = bit.band(bit.rshift(b3, 2), 3)
    if br_idx == 0 or br_idx == 15 or sr_idx == 3 then
        return nil
    end
    local table_key
    if version == 3 then
        table_key = (layer == 1) and "mpeg1_l3" or "mpeg1_l2"
    else
        table_key = "mpeg2_l"
    end
    local kbps = MP3_BITRATES[table_key][br_idx]
    local sr = MP3_SAMPLE_RATES[version][sr_idx + 1]
    local pad = bit.band(bit.rshift(b3, 1), 1)
    local coef = 144
    local spf = 1152
    if layer == 1 and version ~= 3 then
        coef = 72
        spf = 576
    end
    return {
        kbps = kbps,
        sample_rate = sr,
        frame_len = math.floor(coef * kbps * 1000 / sr) + pad,
        samples_per_frame = spf,
    }
end

--- Detect an average bitrate (kbps) from the first bytes of a file.
-- Returns kbps (number) and a short source tag, or nil if it cannot be determined.
function Audio.detectBitrate(data, ext, total_size)
    if type(data) ~= "string" or #data < 16 then
        return nil
    end
    ext = tostring(ext or ""):lower()

    if ext == "mp3" and ok_bit then
        local start = 1
        if data:sub(1, 3) == "ID3" then
            local s1, s2, s3, s4 = data:byte(7, 10)
            if s4 then
                local tag_size = s1 * 2097152 + s2 * 16384 + s3 * 128 + s4
                start = 10 + tag_size + 1
                if bit.band(data:byte(6) or 0, 0x10) ~= 0 then
                    start = start + 10
                end
            end
        end
        local limit = math.min(#data - 4, start + 8192)
        for i = start, limit do
            local hdr = parseMp3Header(data, i)
            if hdr then
                local nxt = i + hdr.frame_len
                local confirmed = (nxt + 3 > #data) or (parseMp3Header(data, nxt) ~= nil)
                if confirmed then
                    -- VBR: Xing/Info header contains the frame count -> exact average bitrate
                    local frame = data:sub(i, math.min(#data, i + hdr.frame_len))
                    local xp = frame:find("Xing", 1, true) or frame:find("Info", 1, true)
                    if xp and total_size and total_size > 0 and bit.band(u32be(frame, xp + 4) or 0, 1) ~= 0 then
                        local frames = u32be(frame, xp + 8)
                        if frames and frames > 0 then
                            local secs = frames * hdr.samples_per_frame / hdr.sample_rate
                            if secs > 1 then
                                return math.max(8, math.floor(total_size * 8 / secs / 1000 + 0.5)), "xing"
                            end
                        end
                    end
                    return hdr.kbps, "cbr"
                end
            end
        end
        return nil
    end

    if ext == "m4b" or ext == "m4a" then
        local p = data:find("mvhd", 1, true)
        if p and total_size and total_size > 0 then
            local base = p + 4
            local version = data:byte(base)
            local timescale, duration
            if version == 0 then
                timescale, duration = u32be(data, base + 12), u32be(data, base + 16)
            elseif version == 1 then
                local hi, lo = u32be(data, base + 24), u32be(data, base + 28)
                timescale = u32be(data, base + 20)
                duration = hi and lo and (hi * 4294967296 + lo) or nil
            end
            if timescale and duration and timescale > 0 and duration > 0 then
                local secs = duration / timescale
                return math.max(8, math.floor(total_size * 8 / secs / 1000 + 0.5)), "mvhd"
            end
        end
        return nil
    end

    if ext == "wav" and data:sub(1, 4) == "RIFF" then
        local a, b, c, d = data:byte(29, 32)
        if d then
            local byte_rate = a + b * 256 + c * 65536 + d * 16777216
            if byte_rate > 0 then
                return math.floor(byte_rate * 8 / 1000 + 0.5), "wav"
            end
        end
    end
    return nil
end

---------------------------------------------------------------------------
-- Player command construction / detection
---------------------------------------------------------------------------

local function fmtSpeed(speed)
    return string.format("%.2f", tonumber(speed) or 1)
end

-- Candidate players, in preference order. Each reads the audio from stdin.
--   formats: nil = any container, or a set of extensions
--   speed_ok: honours a playback speed factor
--   ss_ok: can skip the first N seconds of a non-seekable stream (decode-and-discard)
Audio.PLAYERS = {
    {
        name = "mpg123", bin = "mpg123", formats = { mp3 = true }, speed_ok = false, ss_ok = false,
        build = function(o)
            return shellQuote(o.bin) .. " -q -"
        end,
    },
    {
        name = "mplayer", bin = "mplayer", speed_ok = true, ss_ok = true,
        build = function(o)
            local c = shellQuote(o.bin) .. " -really-quiet -novideo -cache 2048"
            if (o.ss or 0) > 0 then
                c = c .. " -ss " .. tostring(o.ss)
            end
            if math.abs((o.speed or 1) - 1) > 0.01 then
                c = c .. " -af scaletempo -speed " .. fmtSpeed(o.speed)
            end
            return c .. " -"
        end,
    },
    {
        name = "sox", bin = "play", speed_ok = true, ss_ok = true,
        build = function(o)
            local c = shellQuote(o.bin) .. " -q"
            local sox_types = { mp3 = "mp3", ogg = "ogg", flac = "flac", wav = "wav" }
            if sox_types[o.ext or ""] then
                c = c .. " -t " .. sox_types[o.ext]
            end
            c = c .. " -"
            if (o.ss or 0) > 0 then
                c = c .. " trim " .. tostring(o.ss)
            end
            if math.abs((o.speed or 1) - 1) > 0.01 then
                c = c .. " tempo " .. fmtSpeed(o.speed)
            end
            return c
        end,
    },
    {
        name = "ffplay", bin = "ffplay", speed_ok = true, ss_ok = false,
        build = function(o)
            local c = shellQuote(o.bin) .. " -nodisp -autoexit -loglevel quiet"
            if math.abs((o.speed or 1) - 1) > 0.01 then
                c = c .. " -af atempo=" .. fmtSpeed(o.speed)
            end
            return c .. " -i -"
        end,
    },
    {
        name = "gstreamer", bin = "gst-launch-1.0", speed_ok = false, ss_ok = false,
        probe = (function()
            local _gst_probe_cache = {}
            return function(path)
                local key = tostring(path or "")
                local cached = _gst_probe_cache[key]
                if cached ~= nil then
                    if cached == false then
                        return false
                    end
                    return cached[1], cached[2]
                end
                local cmd = "PATH=\"$PATH:" .. EXTRA_PATH .. "\" sh -c 'gst-inspect-1.0 decodebin >/dev/null 2>&1 && { gst-inspect-1.0 mixersink >/dev/null 2>&1 && echo mixer || echo auto; }' 2>/dev/null"
                local p = io.popen(cmd, "r")
                if not p then
                    _gst_probe_cache[key] = false
                    return false
                end
                local out = trim(p:read("*a"))
                p:close()
                if out ~= "mixer" and out ~= "auto" then
                    _gst_probe_cache[key] = false
                    return false
                end
                local sink = (out == "mixer") and "mixersink" or "autoaudiosink"
                _gst_probe_cache[key] = { true, sink }
                return true, sink
            end
        end)(),
        build = function(o)
            local sink = o.gst_sink or "autoaudiosink"
            return shellQuote(o.bin) .. " -q fdsrc fd=0 ! decodebin ! audioconvert ! audioresample ! " .. sink
        end,
    },
}

local _which_cache = {}

--- Locate an executable via `command -v` (extra Kindle-ish dirs appended to PATH).
function Audio.defaultWhich(name)
    if not name:match("^[%w_%.%-]+$") then
        return nil
    end
    local cached = _which_cache[name]
    if cached ~= nil then
        return cached ~= false and cached or nil
    end
    local p = io.popen("PATH=\"$PATH:" .. EXTRA_PATH .. "\" command -v " .. name .. " 2>/dev/null", "r")
    if not p then
        _which_cache[name] = false
        return nil
    end
    local out = trim(p:read("*a"))
    p:close()
    if out ~= "" and out:sub(1, 1) == "/" then
        _which_cache[name] = out
        return out
    end
    _which_cache[name] = false
    return nil
end

local function kinampDiagMessage(dir, diag)
    if type(diag) == "table" and diag.plugin_only_dir then
        return "Found kinamp.koplugin UI at " .. diag.plugin_only_dir
            .. " (Lua frontend only — no KinAMP-minimal binary). Unzip full kinamp.zip so KinAMP/ is at /mnt/us/KinAMP (or /mnt/us/koreader/kinamp)."
    end
    if type(diag) == "table" and diag.gui_only_dir then
        return "Found GUI-only KinAMP at " .. diag.gui_only_dir
            .. " (no KinAMP-minimal daemon binary). Install KinAMP 3.0+."
    end
    return "No KinAMP player binary found at " .. tostring(dir)
        .. " (missing KinAMP-minimal / startkinamp_koreader.sh). Unzip full kinamp.zip so KinAMP/ is at /mnt/us/KinAMP."
end

--- Choose a player for `ext`. Returns spec or nil, error.
function Audio.selectPlayer(custom_cmd, ext, which_fn, kinamp_opts)
    ext = tostring(ext or ""):lower()
    custom_cmd = trim(custom_cmd)

    local function makeKinampSpec(custom_dir)
        return {
            name = "kinamp",
            kinamp = true,
            kinamp_dirs = custom_dir and { custom_dir } or nil,
            speed_ok = false,
            vol_ok = true,
            ss_ok = KinAMP.FILE_EXTS[ext] == true,
        }
    end

    local kinamp_dir_override = custom_cmd:match("^[Kk][Ii][Nn][Aa][Mm][Pp]:(.+)$")
    if kinamp_dir_override then
        local dir = trim(kinamp_dir_override)
        local found, diag = KinAMP.findInstall({ dirs = { dir } })
        if not found then
            return nil, kinampDiagMessage(dir, diag)
        end
        if not KinAMP.supportsExt(ext) then
            return nil, "KinAMP does not support ." .. ext .. " streams (use MP3, OGG, FLAC, WAV, AAC, or M4B/M4A)."
        end
        return makeKinampSpec(found.dir)
    end

    local looks_like_path = not custom_cmd:find("%s") and (
        custom_cmd:sub(1, 1) == "/"
        or custom_cmd:find("/", 1, true) ~= nil
        or custom_cmd:lower():match("%.koplugin$") ~= nil
    )
    if looks_like_path then
        local normalized = (custom_cmd:sub(1, 1) == "/") and custom_cmd or ("/" .. custom_cmd)
        local found, diag = KinAMP.findInstall({ dirs = { custom_cmd, normalized } })
        if found then
            if not KinAMP.supportsExt(ext) then
                return nil, "KinAMP does not support ." .. ext .. " streams (use MP3, OGG, FLAC, WAV, AAC, or M4B/M4A)."
            end
            return makeKinampSpec(found.dir)
        end
        local is_dir = ok_lfs and lfs and lfs.attributes and (
            lfs.attributes(custom_cmd, "mode") == "directory"
            or lfs.attributes(normalized, "mode") == "directory"
            or lfs.attributes("/mnt/us" .. normalized, "mode") == "directory"
        )
        if is_dir or (type(diag) == "table" and (diag.plugin_only_dir or diag.gui_only_dir))
            or custom_cmd:lower():match("%.koplugin/?$") or custom_cmd:lower():find("kinamp", 1, true) then
            return nil, kinampDiagMessage(custom_cmd, diag)
        end
    end

    if custom_cmd:lower() == "kinamp" then
        if not KinAMP.supportsExt(ext) then
            return nil, "KinAMP does not support ." .. ext .. " streams (use MP3, OGG, FLAC, WAV, AAC, or M4B/M4A)."
        end
        return makeKinampSpec(nil)
    end

    if custom_cmd ~= "" then
        return {
            name = "custom",
            custom = true,
            speed_ok = custom_cmd:find("{speed}", 1, true) ~= nil,
            ss_ok = custom_cmd:find("{ss}", 1, true) ~= nil,
            build = function(o)
                local c = custom_cmd
                c = c:gsub("{ext}", function() return ext end)
                c = c:gsub("{speed}", function() return fmtSpeed(o.speed) end)
                c = c:gsub("{ss}", function() return tostring(o.ss or 0) end)
                return c
            end,
        }
    end

    -- Auto-detect: prefer KinAMP when installed/running on Kindle, except for formats
    -- KinAMP cannot decode (e.g. .opus), where CLI players still get a chance.
    local k_ok, k_where, k_dir, k_extra
    if kinamp_opts ~= false then
        k_ok, k_where, k_dir, k_extra = KinAMP.isAvailable(kinamp_opts)
        if KinAMP.supportsExt(ext) and k_ok then
            return makeKinampSpec()
        end
    end

    which_fn = which_fn or Audio.defaultWhich
    for _, p in ipairs(Audio.PLAYERS) do
        if (not p.formats) or p.formats[ext] then
            local path = which_fn(p.bin)
            if path then
                local ok_probe, gst_sink = true, nil
                if p.probe then
                    ok_probe, gst_sink = p.probe(path)
                end
                if ok_probe then
                    return {
                        name = p.name, bin = path, build = p.build,
                        speed_ok = p.speed_ok, ss_ok = p.ss_ok, gst_sink = gst_sink,
                    }
                end
            end
        end
    end

    if ext == "opus" and k_ok then
        return nil, "KinAMP cannot decode .opus streams. Convert to MP3/OGG/AAC, or install mplayer/ffplay."
    end
    if type(k_extra) == "table" and (k_extra.plugin_only_dir or k_extra.gui_only_dir) then
        return nil, kinampDiagMessage(k_extra.plugin_only_dir or k_extra.gui_only_dir, k_extra)
    end
    return nil, "No audio player found (checked plugin bin/, KinAMP, mpg123, mplayer, sox/play, ffplay, gstreamer). "
        .. "Tap 'Install Built-in Audio Engine' in Audiobook Settings."
end

---------------------------------------------------------------------------
-- Default process/FIFO backend (LuaJIT FFI, non-blocking, no disk writes)
---------------------------------------------------------------------------

local O_WRONLY, O_NONBLOCK = 1, 2048
local EAGAIN, EPIPE, ENXIO = 11, 32, 6
local F_SETPIPE_SZ = 1031
local SIGTERM, SIGCONT, SIGSTOP, SIGPIPE = 15, 18, 19, 13

local _ffi_ready = nil
local function ffiSetup()
    if _ffi_ready ~= nil then
        return _ffi_ready
    end
    local ok, ffi = pcall(require, "ffi")
    if not ok then
        _ffi_ready = false
        return false
    end
    -- KOReader may already declare some of these; ignore redefinition errors.
    local decls = {
        "int open(const char *pathname, int flags, ...);",
        "int close(int fd);",
        "long write(int fd, const void *buf, unsigned long count);",
        "int kill(int pid, int sig);",
        "int fcntl(int fd, int cmd, ...);",
        "void (*signal(int signum, void (*handler)(int)))(int);",
    }
    for _, d in ipairs(decls) do
        pcall(ffi.cdef, d)
    end
    -- A write to a FIFO whose reader died must yield EPIPE, not kill KOReader with SIGPIPE.
    pcall(function()
        ffi.C.signal(SIGPIPE, ffi.cast("void (*)(int)", 1))
    end)
    _ffi_ready = ffi
    return ffi
end

local function readPid(pid_file)
    local fh = io.open(pid_file, "r")
    if not fh then
        return nil
    end
    local pid = tonumber(trim(fh:read("*a") or ""))
    fh:close()
    return pid
end

local function procState(pid)
    if not pid then
        return nil
    end
    local fh = io.open("/proc/" .. tostring(pid) .. "/stat", "r")
    if not fh then
        return nil
    end
    local stat = fh:read("*a") or ""
    fh:close()
    return stat:match("^%d+ %b() (%a)")
end

local function signalPid(ffi, pid, sig)
    if not pid or pid <= 1 then
        return
    end
    local ok = ffi and pcall(function()
        return ffi.C.kill(pid, sig)
    end)
    if not ok then
        local names = { [SIGTERM] = "TERM", [SIGCONT] = "CONT", [SIGSTOP] = "STOP" }
        os.execute("kill -" .. (names[sig] or "TERM") .. " " .. tostring(pid) .. " 2>/dev/null")
    end
end

--- Launch `spec.cmd` reading stdin from a FIFO in `spec.dir`. Returns a handle or nil, err.
-- handle:open() -> true | false (reader not up yet) | nil, err
-- handle:write(str) -> bytes accepted (0 = pipe full) | nil, err
-- handle:finish_input(), handle:alive(), handle:pause(), handle:resume(), handle:kill()
function Audio.defaultSpawn(spec)
    local ffi = ffiSetup()
    if not ffi then
        return nil, "LuaJIT FFI is unavailable; cannot stream audio"
    end
    local dir = spec.dir
    local fifo = dir .. "/audio.fifo"
    local pid_file = dir .. "/player.pid"
    os.remove(fifo)
    os.remove(pid_file)
    -- Do not trust os.execute()'s return value: it is a number in Lua 5.1
    -- but true in Lua 5.2+, so verify the FIFO actually exists instead.
    local function fifoExists(path)
        if ok_lfs and lfs and lfs.attributes then
            return lfs.attributes(path) ~= nil
        end
        local p = io.popen("test -p " .. shellQuote(path) .. " && echo yes 2>/dev/null", "r")
        if not p then
            return false
        end
        local out = p:read("*a")
        p:close()
        return out:find("yes", 1, true) ~= nil
    end
    os.execute("mkfifo -m 600 " .. shellQuote(fifo) .. " 2>/dev/null")
    if not fifoExists(fifo) then
        os.execute("mkfifo " .. shellQuote(fifo) .. " 2>/dev/null")
    end
    if not fifoExists(fifo) then
        return nil, "Could not create RAM FIFO (mkfifo missing?)"
    end

    local script = "echo $$ > " .. shellQuote(pid_file) .. "; exec >/dev/null 2>&1; exec "
        .. spec.cmd .. " < " .. shellQuote(fifo)
    os.execute("sh -c " .. shellQuote(script) .. " &")

    local h = { fd = -1, pipe_size = PIPE_DEFAULT_BYTES, fifo = fifo, pid_file = pid_file, supports_offset_write = true }

    function h:pid()
        self._pid = self._pid or readPid(pid_file)
        return self._pid
    end

    function h:open()
        if self.fd >= 0 then
            return true
        end
        local fd = ffi.C.open(fifo, O_WRONLY + O_NONBLOCK)
        if fd < 0 then
            local e = ffi.errno()
            if e == ENXIO then
                return false
            end
            return nil, "Cannot open audio FIFO (errno " .. tostring(e) .. ")"
        end
        self.fd = fd
        local ok_sz, sz = pcall(function()
            return tonumber(ffi.C.fcntl(fd, F_SETPIPE_SZ, ffi.cast("int", 1048576)))
        end)
        if ok_sz and sz and sz > 0 then
            self.pipe_size = sz
        end
        return true
    end

    function h:write(data, start_pos)
        if self.fd < 0 then
            return nil, "FIFO not open"
        end
        local s = start_pos or 1
        local len = #data - s + 1
        if len <= 0 then
            return 0
        end
        local ptr = (s == 1) and data or (ffi.cast("const uint8_t *", data) + (s - 1))
        local n = tonumber(ffi.C.write(self.fd, ptr, len))
        if n >= 0 then
            return n
        end
        local e = ffi.errno()
        if e == EAGAIN then
            return 0
        elseif e == EPIPE then
            return nil, "Player closed the audio stream"
        end
        return nil, "Audio pipe write error (errno " .. tostring(e) .. ")"
    end

    function h:finish_input()
        if self.fd >= 0 then
            ffi.C.close(self.fd)
            self.fd = -1
        end
    end

    function h:alive()
        local st = procState(self:pid())
        return st ~= nil and st ~= "Z" and st ~= "X"
    end

    function h:pause()
        signalPid(ffi, self:pid(), SIGSTOP)
    end

    function h:resume()
        signalPid(ffi, self:pid(), SIGCONT)
    end

    function h:kill()
        self:finish_input()
        local pid = self:pid()
        signalPid(ffi, pid, SIGCONT)
        signalPid(ffi, pid, SIGTERM)
        os.remove(fifo)
        os.remove(pid_file)
    end

    return h
end

--- Kill any player left behind by a crashed KOReader (pid files live in RAM only).
function Audio.killStale()
    local ffi = ffiSetup()
    for _, cand in ipairs({ "/tmp", "/dev/shm", "/var/tmp" }) do
        local pid_file = cand .. "/gdrivestream_ram/" .. AUDIO_SUBDIR .. "/player.pid"
        local pid = readPid(pid_file)
        if pid and pid > 1 and procState(pid) then
            local comm = ""
            local fh = io.open("/proc/" .. tostring(pid) .. "/comm", "r")
            if fh then
                comm = (fh:read("*a") or ""):lower()
                fh:close()
            end
            if not comm:find("reader", 1, true) and not comm:find("koreader", 1, true)
                and not comm:find("luajit", 1, true) then
                signalPid(ffi, pid, SIGCONT)
                signalPid(ffi, pid, SIGTERM)
            end
        end
        os.remove(pid_file)
        os.remove(cand .. "/gdrivestream_ram/" .. AUDIO_SUBDIR .. "/audio.fifo")
    end
end

---------------------------------------------------------------------------
-- Engine
---------------------------------------------------------------------------

--- opts: config, api, scheduler ({scheduleIn, unschedule}), spawn_fn, which_fn, now_fn,
--        notify(kind, message), audio_dir (override, tests)
function Audio:new(opts)
    opts = opts or {}
    if opts.plugin_dir and opts.plugin_dir ~= "" then
        KinAMP.setPluginDir(opts.plugin_dir)
    end
    local o = {
        config = opts.config,
        api = opts.api,
        progress = opts.progress,
        bt_opts = opts.bt_opts,
        plugin_dir = opts.plugin_dir,
        scheduler = opts.scheduler or (ok_ui and UIManager) or nil,
        spawn_fn = opts.spawn_fn or Audio.defaultSpawn,
        which_fn = opts.which_fn,
        kinamp_opts = opts.kinamp_opts,
        now_fn = opts.now_fn or os.time,
        notify = opts.notify,
        audio_dir = opts.audio_dir,
        state = "idle", -- idle | buffering | playing | paused | error | finished
        tracks = {},
        index = 0,
        queue = {},
        queue_head = 1,
        queue_tail = 0,
        queue_head_pos = 1,
        queue_bytes = 0,
        prefetched_next = nil,
        speed = tonumber(opts.config and opts.config:get("audio_speed")) or 1.0,
    }
    setmetatable(o, self)
    o._tick_fn = function()
        o:_tick()
    end
    o._bt_poll_fn = function()
        o:_btPausedTick()
    end
    o._sleep_fn = function()
        o:_onSleepTimer()
    end
    return o
end

local _instance = nil

--- Singleton shared by every plugin instance (FileManager / ReaderUI reload the plugin).
function Audio.getInstance(config, api, opts)
    opts = opts or {}
    if opts.plugin_dir and opts.plugin_dir ~= "" then
        KinAMP.setPluginDir(opts.plugin_dir)
    end
    if not _instance then
        _instance = Audio:new({
            config = config,
            api = api,
            progress = opts.progress,
            bt_opts = opts.bt_opts,
            plugin_dir = opts.plugin_dir,
            notify = opts.notify,
        })
    else
        _instance.config = config
        _instance.api = api
        if opts.progress ~= nil then
            _instance.progress = opts.progress
        end
        if opts.bt_opts ~= nil then
            _instance.bt_opts = opts.bt_opts
        end
        if opts.plugin_dir and opts.plugin_dir ~= "" then
            _instance.plugin_dir = opts.plugin_dir
        end
    end
    return _instance
end

function Audio.peekInstance()
    return _instance
end

function Audio:isActive()
    return self.state == "buffering" or self.state == "playing" or self.state == "paused"
end

function Audio:_cfg(key, default)
    local v = self.config and tonumber(self.config:get(key))
    if v == nil then
        return default
    end
    return v
end

function Audio:_emit(kind, msg)
    if self.notify then
        pcall(self.notify, kind, msg)
    end
end

function Audio:_schedule(delay, fn)
    if self.scheduler and self.scheduler.scheduleIn then
        self.scheduler:scheduleIn(delay, fn)
    end
end

function Audio:_unschedule(fn)
    if self.scheduler and self.scheduler.unschedule then
        self.scheduler:unschedule(fn)
    end
end

function Audio:_audioDir()
    local dir = self.audio_dir
    if not dir then
        local strict = not self.config or self.config:get("strict_ram_only") ~= false
        local base, _, err = RamBuffer.getBaseDir(strict)
        if not base then
            return nil, err
        end
        dir = base .. "/" .. AUDIO_SUBDIR
    end
    if self._dir_verified ~= dir then
        if ok_lfs and lfs then
            local attr = lfs.attributes(dir)
            if not attr then
                lfs.mkdir(dir)
            end
        else
            os.execute("mkdir -p " .. shellQuote(dir))
        end
        self._dir_verified = dir
    end
    return dir
end

function Audio:_bytesPerSec(track)
    local kbps = track and track.bitrate_kbps or self:_cfg("audio_bitrate_kbps", 64)
    if kbps <= 0 then
        kbps = 64
    end
    return kbps * 125
end

function Audio:_chunkBytes()
    return clamp(math.floor(self:_cfg("audio_chunk_kb", 256)), 32, 2048) * 1024
end

function Audio:_bufferBytes()
    return clamp(math.floor(self:_cfg("audio_buffer_kb", 2048)), 256, 16384) * 1024
end

function Audio:currentTrack()
    return self.tracks[self.index]
end

function Audio:getPositionBytes()
    local track = self:currentTrack()
    if not track or not self:isActive() then
        return 0
    end
    local lag = (self.handle and self.handle.pipe_size) or PIPE_DEFAULT_BYTES
    local pos = math.max(self.pos_floor or 0, (self.sent_offset or 0) - lag)
    if track.size and track.size > 0 then
        pos = math.min(pos, track.size)
    end
    return pos
end

function Audio:getPositionSeconds()
    local track = self:currentTrack()
    if not track then
        return 0
    end
    if self.handle and self.handle.position_seconds and self:isActive() then
        local decoded = self.handle:position_seconds()
        if decoded ~= nil then
            return (self.stream_start_sec or 0) + decoded
        end
    end
    return self:getPositionBytes() / self:_bytesPerSec(track)
end

function Audio:getTotalSeconds()
    local track = self:currentTrack()
    if not track then
        return nil
    end
    if self.handle and self.handle.duration_seconds then
        local d = self.handle:duration_seconds()
        if d and d > 0 then
            return d
        end
    end
    if not track.size or track.size <= 0 then
        return nil
    end
    return track.size / self:_bytesPerSec(track)
end

--- Speed-adjusted remaining seconds in track and (if known) current chapter.
function Audio.computeEta(pos_seconds, total_seconds, speed, chapter_end_seconds)
    speed = tonumber(speed) or 1.0
    if speed <= 0 then speed = 1.0 end
    local pos = tonumber(pos_seconds) or 0
    local rem_track = nil
    if total_seconds and total_seconds > 0 then
        rem_track = math.max(0, (total_seconds - pos) / speed)
    end
    local rem_chapter = nil
    if chapter_end_seconds and chapter_end_seconds > 0 then
        rem_chapter = math.max(0, (chapter_end_seconds - pos) / speed)
    end
    return rem_track, rem_chapter
end

function Audio:getCurrentChapterInfo()
    local chapters = self:getChapters()
    if #chapters == 0 then
        return nil
    end
    local pos = self:getPositionSeconds()
    local idx = Tags.chapterAt(chapters, pos) or 1
    local ch = chapters[idx]
    local next_ch = chapters[idx + 1]
    local total = self:getTotalSeconds()
    local end_sec = next_ch and next_ch.start or total
    local title = (ch.title and ch.title ~= "") and ch.title or ("Chapter " .. tostring(idx))
    return {
        index = idx,
        count = #chapters,
        title = title,
        start_seconds = ch.start,
        end_seconds = end_sec,
    }
end

function Audio:getStatus()
    local track = self:currentTrack()
    local pos_s = self:getPositionSeconds()
    local tot_s = self:getTotalSeconds()
    local ch_info = self:getCurrentChapterInfo()
    local rem_track, rem_ch = Audio.computeEta(pos_s, tot_s, self.speed, ch_info and ch_info.end_seconds or nil)
    return {
        state = self.state,
        title = self.title,
        track_name = track and track.name or nil,
        track_index = self.index,
        track_count = #self.tracks,
        pos_seconds = pos_s,
        total_seconds = tot_s,
        remaining_seconds = rem_track,
        chapter_index = ch_info and ch_info.index or nil,
        chapter_count = ch_info and ch_info.count or nil,
        chapter_title = ch_info and ch_info.title or nil,
        chapter_remaining_seconds = rem_ch,
        buffer_bytes = self.queue_bytes,
        speed = self.speed,
        player_name = self.player_spec and self.player_spec.name or nil,
        speed_ok = self.player_spec and self.player_spec.speed_ok or false,
        vol_ok = self.player_spec and self.player_spec.vol_ok or false,
        volume = self:getVolume(),
        seekable = self:canSeek(),
        sleep_at = self.sleep_at,
        sleep_track = self.sleep_end_of_track and true or nil,
        sleep_chapter = self.sleep_end_of_chapter and true or nil,
        error = self.last_error,
        notice = self.notice,
    }
end

function Audio:canSeek()
    local track = self:currentTrack()
    if not track then
        return false
    end
    if track.seek_mode == "bytes" then
        return true
    end
    return self.player_spec ~= nil and self.player_spec.ss_ok == true
end

function Audio:playerSupportsSpeed()
    if self.player_spec then
        return self.player_spec.speed_ok == true
    end
    local custom = trim(self.config and self.config:get("audio_player_cmd") or "")
    if custom ~= "" then
        return custom:find("{speed}", 1, true) ~= nil
    end
    return true
end

---------------------------------------------------------------------------
-- Progress persistence (a handful of numbers per audiobook)
---------------------------------------------------------------------------

function Audio:_saveProgress(sync_cloud)
    if not self.key or not self.config or not self:currentTrack() then
        return
    end
    local track = self:currentTrack()
    local pos_s = math.floor(self:getPositionSeconds())
    local save_sig = tostring(self.key) .. "|" .. tostring(track.id) .. "|" .. tostring(self.index)
        .. "|" .. tostring(#self.tracks) .. "|" .. tostring(pos_s) .. "|" .. tostring(self.speed)
    if not sync_cloud and self._last_saved_sig == save_sig then
        self.last_save = self.now_fn()
        return
    end
    local tot_s = self:getTotalSeconds()
    local rec = {
        kind = self.kind or "file",
        folder_id = self.folder_id,
        title = self.title,
        track_id = track.id,
        track_name = track.name,
        track_index = self.index,
        track_count = #self.tracks,
        pos_seconds = pos_s,
        pos_bytes = math.floor(self:getPositionBytes()),
        duration_seconds = (tot_s and tot_s > 0) and math.floor(tot_s) or nil,
        speed = self.speed,
        device = "kindle",
        updated_at = self.now_fn(),
    }
    local stat_sec = math.floor(self._stat_acc or 0)
    if stat_sec > 0 and self.config.recordListeningSeconds then
        self._stat_acc = (self._stat_acc or 0) - stat_sec
        pcall(function() self.config:recordListeningSeconds(stat_sec, nil, true) end)
    end
    self.config:saveAudioProgress(self.key, rec)
    self._last_saved_sig = save_sig
    if sync_cloud and self.progress and self.progress.syncAudioProgress then
        pcall(function()
            self.progress:syncAudioProgress(self.key, rec)
        end)
    end
    self.last_save = self.now_fn()
end

function Audio:_clearProgress()
    if self.key and self.config then
        self.config:clearAudioProgress(self.key)
    end
end

---------------------------------------------------------------------------
-- Stream lifecycle
---------------------------------------------------------------------------

function Audio:_resetQueue()
    self.queue = {}
    self.queue_head = 1
    self.queue_tail = 0
    self.queue_head_pos = 1
    self.queue_bytes = 0
end

function Audio:_queueEmpty()
    return (self.queue_head or 1) > (self.queue_tail or 0)
end

function Audio:_enqueue(data)
    if not data or #data == 0 then
        return
    end
    self.queue_tail = (self.queue_tail or 0) + 1
    self.queue[self.queue_tail] = data
    self.queue_bytes = (self.queue_bytes or 0) + #data
end

function Audio:_teardownStream(keep_prefetch)
    self:_unschedule(self._tick_fn)
    if self.handle then
        pcall(function()
            self.handle:kill()
        end)
        self.handle = nil
    end
    self:_resetQueue()
    if not keep_prefetch then
        self.prefetched_next = nil
    end
    self.connected = false
    self.eof_sent = false
    self.fetch_done = false
    collectgarbage("step", 200)
end

function Audio:_allowStandby()
    if self.wake_locked and ok_ui and UIManager and UIManager.allowStandby then
        pcall(function()
            UIManager:allowStandby()
        end)
    end
    self.wake_locked = false
end

function Audio:_preventStandby()
    if not self.wake_locked and ok_ui and UIManager and UIManager.preventStandby then
        pcall(function()
            UIManager:preventStandby()
        end)
        self.wake_locked = true
    end
end

function Audio:_fail(msg)
    logger.warn("GDriveStream audio error:", msg)
    pcall(function()
        self.resume_seconds = self:getPositionSeconds()
        self:_saveProgress()
    end)
    self:_teardownStream()
    self:_allowStandby()
    self.state = "error"
    self.last_error = tostring(msg)
    self:_emit("error", self.last_error)
    return nil, self.last_error
end

--- Bytes of the next audio file to keep in RAM (0 disables). Default 2 MB.
function Audio:_prefetchTarget()
    local kb = tonumber(self:_cfg("audio_prefetch_kb", 2048)) or 0
    return math.max(0, math.floor(kb * 1024))
end

--- True while the next track's head is still being collected (tick faster).
function Audio:_prefetchPending()
    local p = self.prefetched_next
    return p ~= nil and not p.complete
end

--- Join incremental parts into `data` once the prefetch is done / consumed.
local function finalizePrefetch(p)
    if p and p.parts then
        p.data = table.concat(p.parts)
        p.parts = nil
    end
    return p
end
Audio._finalizePrefetch = finalizePrefetch

--- Fetch one more chunk of the NEXT audio file into RAM (called from the tick when the
-- current file is fully queued). Keeps at most `_prefetchTarget()` bytes; never touches flash.
function Audio:_prefetchNextStep()
    local target = self:_prefetchTarget()
    local nt = self.tracks[self.index + 1]
    if target <= 0 or not nt or nt.info_ready or KinAMP.FILE_EXTS[tostring(nt.ext or ""):lower()] then
        return
    end
    local p = self.prefetched_next
    if p and p.id ~= nt.id then
        self.prefetched_next = nil
        p = nil
    end
    if p and p.complete then
        return
    end
    if not p then
        p = { id = nt.id, parts = {}, bytes = 0 }
        self.prefetched_next = p
    end
    local want = math.min(self:_chunkBytes(), target - p.bytes)
    local res = self.api:fetchRange(nt, p.bytes, want)
    if res and res.data and #res.data > 0 then
        p.parts[#p.parts + 1] = res.data
        p.bytes = p.bytes + #res.data
        p.total = p.total or res.total
        if res.eof then
            p.eof = true
        end
        if p.eof or p.bytes >= target then
            p.complete = true
            finalizePrefetch(p)
        end
    else
        -- Offline / empty: stop here with what we have (do not hammer the network)
        p.complete = true
        finalizePrefetch(p)
        p.data = p.data or ""
    end
end

--- Fetch the head of a track once: file size, bitrate/duration estimate, first chunk.
function Audio:_ensureTrackInfo(track)
    if track.info_ready then
        return true
    end
    local res, err
    if self.prefetched_next and self.prefetched_next.id == track.id then
        res = finalizePrefetch(self.prefetched_next)
        res.data = res.data or ""
        self.prefetched_next = nil
    else
        res, err = self.api:fetchRange(track, 0, self:_chunkBytes())
        if not res then
            return nil, err
        end
    end
    if res.total and res.total > 0 then
        track.size = res.total
    end
    local kbps = Audio.detectBitrate(res.data, track.ext, track.size)
    track.bitrate_kbps = kbps
    track.bitrate_known = kbps ~= nil
    track.seek_mode = Audio.BYTE_SEEKABLE[track.ext or ""] and "bytes" or "player"
    track._head = res.data
    track._head_eof = res.eof
    track.info_ready = true
    return true
end

--- (Re)start streaming `self.index` from `opts.start_seconds` or `opts.start_byte`.
function Audio:_startStream(index, opts)
    opts = opts or {}
    self:_teardownStream(opts.keep_prefetch)
    local track = self.tracks[index]
    if not track then
        return self:_fail("No such track")
    end
    self.index = index
    self.state = "buffering"
    self.last_error = nil
    self.notice = nil

    local spec, perr = Audio.selectPlayer(
        self.config and self.config:get("audio_player_cmd"),
        track.ext,
        self.which_fn,
        self.kinamp_opts
    )
    if not spec then
        return self:_fail(perr)
    end
    self.player_spec = spec

    local dir, derr = self:_audioDir()
    if not dir then
        return self:_fail(derr or "No RAM directory for audio")
    end

    -- KinAMP playing MP4/M4B/M4A: requires a local file path (no HTTP MP4 streaming).
    -- Allowed ONLY when the file fits strictly in verified RAM tmpfs; never touches flash.
    if spec.kinamp and KinAMP.FILE_EXTS[tostring(track.ext or ""):lower()] then
        if (not track.size or track.size <= 0) and self.api and self.api.getFileMetadata then
            local fresh = self.api:getFileMetadata(track.id)
            if fresh and fresh.size and fresh.size > 0 then
                track.size = fresh.size
            end
        end
        if not track.size or track.size <= 0 then
            return self:_fail("Cannot stream ." .. tostring(track.ext)
                .. " via KinAMP because its file size is unknown (MP4 containers require a known RAM-tmpfs fit).")
        end
        local ok_space, max_allowed, space_err = RamBuffer.checkSpaceForBook(track.size, self.config)
        if not ok_space then
            return self:_fail(string.format(
                "KinAMP cannot chunk-stream .%s over HTTP (MP4 containers require random-access).\n\n%s\n\n"
                .. "For zero-limit audiobook streaming, use MP3/OGG/FLAC/WAV/AAC, or split M4B files to fit in RAM.",
                tostring(track.ext), tostring(space_err)
            ))
        end
        local ram_path = dir .. "/kinamp_track." .. tostring(track.ext):lower()
        local sok, stream_err = self.api:streamFileToRam(track, ram_path, max_allowed)
        if not sok then
            RamBuffer.purgePath(ram_path)
            return self:_fail("Could not load audio track into RAM: " .. tostring(stream_err))
        end
        track.seek_mode = "player"
        track.info_ready = true
        local ss = math.max(0, math.floor(tonumber(opts.start_seconds) or 0))
        local kopts = {}
        if type(self.kinamp_opts) == "table" then
            for k, v in pairs(self.kinamp_opts) do kopts[k] = v end
        end
        kopts.dirs = kopts.dirs or spec.kinamp_dirs
        kopts.dir = dir
        kopts.ram_path = ram_path
        kopts.ss = ss
        local handle, herr = KinAMP.createRamFileSession(kopts)
        if not handle then
            RamBuffer.purgePath(ram_path)
            return self:_fail(herr)
        end
        self.handle = handle
        self.stream_start = 0
        self.stream_start_sec = 0
        self.pos_floor = ss * self:_bytesPerSec(track)
        self.sent_offset = 0
        self.fetch_offset = 0
        self.fetch_done = true
        self.fail_count = 0
        self.next_fetch_at = 0
        self.started_at = self.now_fn()
        self.last_save = self.now_fn()
        self:_preventStandby()
        self:_schedule(TICK_SECONDS, self._tick_fn)
        return true
    end

    local ok_info, info_err = self:_ensureTrackInfo(track)
    if not ok_info then
        return self:_fail(info_err)
    end

    local bps = self:_bytesPerSec(track)
    local start_byte = opts.start_byte or 0
    if opts.start_seconds then
        start_byte = math.floor(opts.start_seconds * bps)
    end
    local max_byte = math.max(0, (track.size or 0) - 1)
    start_byte = clamp(math.floor(start_byte), 0, max_byte)

    local ss = 0
    if track.seek_mode ~= "bytes" and start_byte > 0 then
        if spec.ss_ok then
            ss = math.floor(start_byte / bps)
            start_byte = 0
        else
            start_byte = 0
            self.notice = "This player cannot skip inside ." .. tostring(track.ext)
                .. " streams; playing from the start."
        end
    end

    local handle, serr
    if spec.kinamp then
        local kopts = {}
        if type(self.kinamp_opts) == "table" then
            for k, v in pairs(self.kinamp_opts) do kopts[k] = v end
        end
        kopts.dirs = kopts.dirs or spec.kinamp_dirs
        kopts.ext = track.ext
        kopts.title = self.title or track.name
        handle, serr = KinAMP.createHttpSession(kopts)
    else
        local cmd = spec.build({
            bin = spec.bin, ss = ss, speed = self.speed, ext = track.ext, gst_sink = spec.gst_sink,
        })
        handle, serr = self.spawn_fn({ cmd = cmd, dir = dir })
    end
    if not handle then
        return self:_fail(serr or "Could not start audio player")
    end
    self.handle = handle

    self.stream_start = start_byte
    self.stream_start_sec = (ss > 0) and ss or (start_byte / bps)
    self.pos_floor = (ss > 0) and (ss * bps) or start_byte
    self.sent_offset = start_byte
    self.fetch_offset = start_byte
    self.fail_count = 0
    self.next_fetch_at = 0
    self.started_at = self.now_fn()
    self.last_save = self.now_fn()

    if start_byte == 0 and track._head and #track._head > 0 then
        self:_enqueue(track._head)
        self.fetch_offset = #track._head
        if track._head_eof then
            self.fetch_done = true
        end
    end
    track._head = nil
    track._head_eof = nil

    self:_preventStandby()
    self:_schedule(TICK_SECONDS, self._tick_fn)
    return true
end

function Audio:_onTrackFinished()
    local finished_track = self:currentTrack()
    if finished_track and finished_track.id and self.config and self.config.markAudioFinished then
        self.config:markAudioFinished(finished_track.id)
    end
    if self.sleep_end_of_track then
        -- "Sleep at end of track": stop here but leave the next track ready to resume.
        self.sleep_end_of_track = false
        local nxt = math.min(self.index + 1, #self.tracks)
        self:_teardownStream(true)
        self.index = nxt
        self.resume_seconds = 0
        self:_saveProgress(true)
        self:_allowStandby()
        self.state = "idle"
        self:_emit("info", "Sleep timer: stopped at end of track.")
        return
    end
    if self.index < #self.tracks then
        local nxt = self.index + 1
        self:_teardownStream(true)
        self.index = nxt
        self:_saveProgress(true)
        return self:_startStream(nxt, { start_byte = 0, keep_prefetch = true })
    end
    if self.key and self.config and self.config.markAudioFinished then
        self.config:markAudioFinished(self.key)
    end
    if self.key and self.progress and self.progress.syncAudioProgress and self.config and self.config:get("sync_progress_to_drive") then
        pcall(function()
            self.progress:syncAudioProgress(self.key, {
                kind = self.kind or "file",
                folder_id = self.folder_id,
                title = self.title,
                track_id = finished_track and finished_track.id or nil,
                track_name = finished_track and finished_track.name or nil,
                track_index = self.index,
                track_count = #self.tracks,
                pos_seconds = 0,
                speed = self.speed,
                finished = true,
                device = "kindle",
                updated_at = self.now_fn(),
            })
        end)
    end
    self:_clearProgress()
    self:_teardownStream()
    self:_allowStandby()
    self.state = "finished"
    self:_emit("finished", self.title)
end

function Audio:_nextTickDelay(handle, pipe_full)
    if not self.connected or self.state == "buffering" then
        return TICK_SECONDS
    end
    if handle and handle.mode == "ram_file" then
        return 1.0
    end
    if self:_prefetchPending() and self.fetch_done then
        return 0.5
    end
    if self.state == "playing" and (pipe_full or self.fetch_done) then
        local buf = self:_bufferBytes()
        if not self.fetch_done and self.queue_bytes >= math.floor(buf / 4) then
            -- Player pipe holds ~1MB (minutes of audio) and the queue is deep: wake rarely.
            return 2.0
        end
        if self.fetch_done or self.queue_bytes >= math.floor(buf / 2) then
            return 1.0
        end
        return 0.5
    end
    return TICK_SECONDS
end

function Audio:_tick()
    if self.state ~= "buffering" and self.state ~= "playing" then
        return
    end
    if self.sleep_end_of_chapter then
        local ch = self:getCurrentChapterInfo()
        if not ch or not ch.end_seconds then
            self.sleep_end_of_chapter = false
            self:_emit("info", "Sleep timer: no chapters in this track.")
        elseif self:getPositionSeconds() >= ch.end_seconds - 0.5 then
            self.sleep_end_of_chapter = false
            self:pause()
            self:_emit("info", "Sleep timer: end of chapter, paused.")
            return
        end
    end
    local handle, track = self.handle, self:currentTrack()
    if not handle or not track then
        return
    end
    local now = self.now_fn()
    if self.state == "playing" then
        if self._stat_tick_at and now > self._stat_tick_at then
            local dt = now - self._stat_tick_at
            if dt > 0 and dt <= 10 then
                self._stat_acc = (self._stat_acc or 0) + dt
            end
        end
        self._stat_tick_at = now
    else
        self._stat_tick_at = nil
    end

    -- 1. Wait for the player to open its end of the FIFO / HTTP loopback
    if not self.connected then
        local ok, err = handle:open()
        if ok == nil then
            return self:_fail(err)
        elseif ok then
            self.connected = true
            if handle.mode == "ram_file" then
                self.state = "playing"
            end
        elseif now - self.started_at > (handle.connect_timeout or CONNECT_TIMEOUT) then
            return self:_fail("Audio player did not start. Check KinAMP / player command in Audiobook Settings.")
        end
    end

    -- 2. Player vanished or finished?
    if self.connected and not handle:alive() then
        if handle.taken_over then
            self:stop(true)
            return
        end
        if self.eof_sent or handle.finished_eos then
            return self:_onTrackFinished()
        end
        if self.player_spec and self.player_spec.kinamp then
            return self:_fail("KinAMP exited unexpectedly while streaming ." .. tostring(track.ext or "?")
                .. " (check KinAMP installation / Bluetooth output)")
        end
        return self:_fail("Audio player exited unexpectedly (unsupported format or bad command?)")
    end

    -- 3. Top up the RAM read-ahead buffer with one Range chunk
    if handle.mode ~= "ram_file" and not self.fetch_done and self.queue_bytes < self:_bufferBytes() and now >= self.next_fetch_at then
        local res, err = self.api:fetchRange(track, self.fetch_offset, self:_chunkBytes())
        if res then
            self.fail_count = 0
            if #res.data > 0 then
                self:_enqueue(res.data)
                self.fetch_offset = self.fetch_offset + #res.data
            end
            if res.total and (not track.size or track.size == 0) then
                track.size = res.total
            end
            if res.eof then
                self.fetch_done = true
            end
        else
            self.fail_count = self.fail_count + 1
            self.next_fetch_at = now + math.min(2 ^ self.fail_count, 15)
            if self.fail_count >= MAX_FETCH_FAILURES and self.queue_bytes == 0 then
                return self:_fail("Network problem while streaming: " .. tostring(err))
            end
        end
    elseif handle.mode ~= "ram_file" and self.connected and self.fetch_done
        and self.index < #self.tracks and now >= self.next_fetch_at then
        self:_prefetchNextStep()
    end

    -- 4. Feed the player as much as its pipe / socket accepts (non-blocking, zero-copy cursor)
    local pipe_full = false
    if self.connected and handle.mode ~= "ram_file" then
        local iterations = 0
        while not self:_queueEmpty() and iterations < 64 do
            iterations = iterations + 1
            local chunk = self.queue[self.queue_head]
            local pos = self.queue_head_pos or 1
            local n, werr
            if handle.supports_offset_write then
                n, werr = handle:write(chunk, pos)
            else
                local slice = (pos == 1) and chunk or chunk:sub(pos)
                n, werr = handle:write(slice)
            end
            if n == nil then
                if self.eof_sent then
                    break
                end
                return self:_fail(werr)
            end
            if n == 0 then
                pipe_full = true
                break
            end
            self.sent_offset = self.sent_offset + n
            self.queue_bytes = self.queue_bytes - n
            pos = pos + n
            if pos > #chunk then
                self.queue[self.queue_head] = nil
                self.queue_head = self.queue_head + 1
                self.queue_head_pos = 1
            else
                self.queue_head_pos = pos
            end
            if self.state == "buffering" then
                self.state = "playing"
            end
        end
        if self:_queueEmpty() then
            self.queue = {}
            self.queue_head = 1
            self.queue_tail = 0
            self.queue_head_pos = 1
        end
        if self.fetch_done and self:_queueEmpty() and not self.eof_sent then
            handle:finish_input()
            self.eof_sent = true
            if self.state == "buffering" then
                self.state = "playing"
            end
        end
    end

    self:pollBluetoothButtons()
    self:checkBluetoothDisconnect(now)

    if now - (self.last_save or now) >= SAVE_INTERVAL then
        self:_saveProgress()
    end

    if self.state == "buffering" or self.state == "playing" then
        self:_schedule(self:_nextTickDelay(handle, pipe_full), self._tick_fn)
    end
end

--- Auto-pause if Bluetooth headphones were connected during playback and drop out.
function Audio:checkBluetoothDisconnect(now)
    if self.config and self.config:get("audio_bt_autopause") == false then
        return false
    end
    if not ok_bt or not Bluetooth or self.state ~= "playing" then
        return false
    end
    now = now or self.now_fn()
    if self._bt_check_at and (now - self._bt_check_at) < 4 then
        return false
    end
    self._bt_check_at = now
    local ok_st, bst = pcall(Bluetooth.getStatus, self.bt_opts)
    if not ok_st or type(bst) ~= "table" or not bst.supported then
        return false
    end
    if bst.connected then
        self._bt_was_connected = true
        return false
    end
    if self._bt_was_connected then
        self._bt_was_connected = false
        self:pause()
        self:_emit("info", "Bluetooth headphones disconnected: playback paused.")
        return true
    end
    return false
end

function Audio:handleAvrcpAction(action)
    if action == "toggle" then
        return self:togglePause()
    elseif action == "pause" then
        if self.state ~= "paused" then
            return self:pause()
        end
        return false
    elseif action == "play" then
        if self.state == "paused" then
            return self:resume()
        end
        return false
    elseif action == "next" then
        local ok = self:skipTrack(1)
        if not ok then
            return self:seekRelative(self:_cfg("audio_skip_seconds", 30))
        end
        return ok
    elseif action == "prev" then
        local ok = self:skipTrack(-1)
        if not ok then
            return self:seekRelative(-self:_cfg("audio_skip_seconds", 30))
        end
        return ok
    end
    return false
end

function Audio:pollBluetoothButtons()
    if not self.bt_watcher or not self.bt_watcher.poll then
        return 0
    end
    if self.config and self.config:get("audio_bt_avrcp") == false then
        return 0
    end
    local actions = self.bt_watcher:poll()
    local handled = 0
    for _, act in ipairs(actions or {}) do
        handled = handled + 1
        self:handleAvrcpAction(act)
    end
    return handled
end

function Audio:_btPausedTick()
    if self.state ~= "paused" or not self.bt_watcher then
        return
    end
    self:pollBluetoothButtons()
    if self.state == "paused" and self.bt_watcher then
        self:_schedule(1.0, self._bt_poll_fn)
    end
end

function Audio:_stopBluetoothWatcher()
    self:_unschedule(self._bt_poll_fn)
    if self.bt_watcher and self.bt_watcher.stop then
        pcall(function() self.bt_watcher:stop() end)
    end
    self.bt_watcher = nil
end

---------------------------------------------------------------------------
-- Public controls
---------------------------------------------------------------------------

--- Start playing `tracks` (array of normalized Drive items) at `index`.
-- opts: key (progress key), kind ("file"|"folder"), folder_id, title,
--       start_seconds / start_byte, rewind (seconds to rewind when resuming)
function Audio:play(tracks, index, opts)
    opts = opts or {}
    if type(tracks) ~= "table" or #tracks == 0 then
        return nil, "No audio tracks to play"
    end
    if self:isActive() then
        self:stop(true)
    end
    self.tracks = tracks
    self.key = opts.key or tracks[1].id
    self.kind = opts.kind or (#tracks > 1 and "folder" or "file")
    self.folder_id = opts.folder_id
    self.title = opts.title or tracks[1].name
    self.speed = tonumber(opts.speed) or tonumber(self.config and self.config:get("audio_speed")) or 1.0
    self._bt_was_connected = false
    self._bt_check_at = 0

    if ok_bt and Bluetooth then
        pcall(function()
            Bluetooth.ensureConnectedForAudio(self.config, self.bt_opts)
        end)
        if not self.config or self.config:get("audio_bt_avrcp") ~= false then
            local ok_w, watcher = pcall(function()
                local wopts = {}
                if type(self.bt_opts) == "table" then
                    for k, v in pairs(self.bt_opts) do wopts[k] = v end
                end
                wopts.dir = wopts.dir or self:_audioDir()
                return Bluetooth.createAvrcpWatcher(wopts)
            end)
            if ok_w then
                self.bt_watcher = watcher
            end
        end
    end

    local start_seconds = opts.start_seconds
    if start_seconds and opts.rewind then
        start_seconds = math.max(0, start_seconds - opts.rewind)
    end
    return self:_startStream(clamp(index or 1, 1, #tracks), {
        start_seconds = start_seconds,
        start_byte = opts.start_byte,
    })
end

function Audio:pause()
    if self.state ~= "playing" and self.state ~= "buffering" then
        return false
    end
    if self.handle then
        self.handle:pause()
    end
    self.state = "paused"
    self.paused_at = self.now_fn()
    self:_unschedule(self._tick_fn)
    self:_saveProgress(true)
    if self.bt_watcher and (not self.config or self.config:get("audio_bt_avrcp") ~= false) then
        self:_schedule(1.0, self._bt_poll_fn)
    end
    return true
end

--- Seconds to rewind when resuming after `paused_for` seconds of pause.
function Audio.smartRewindSeconds(paused_for)
    paused_for = tonumber(paused_for) or 0
    if paused_for < 30 then
        return 0
    elseif paused_for < 300 then
        return 5
    elseif paused_for < 3600 then
        return 10
    end
    return 20
end

function Audio:resume()
    if self.state == "paused" and self.handle then
        self:_unschedule(self._bt_poll_fn)
        self.handle:resume()
        self.state = "playing"
        self:_schedule(TICK_SECONDS, self._tick_fn)
        local back = Audio.smartRewindSeconds(self.paused_at and (self.now_fn() - self.paused_at) or 0)
        self.paused_at = nil
        if back > 0 and (not self.config or self.config:get("audio_smart_rewind") ~= false) then
            pcall(function()
                if self:canSeek() and self:getPositionSeconds() > back then
                    self:seekRelative(-back)
                end
            end)
        end
        return true
    end
    if (self.state == "error" or self.state == "finished" or self.state == "idle") and self:currentTrack() then
        return self:_startStream(self.index, { start_seconds = self.resume_seconds or 0 })
    end
    return false
end

function Audio:togglePause()
    if self.state == "paused" then
        return self:resume()
    end
    return self:pause()
end

--- Stop playback, kill the player, free the buffers. Optionally keep the position.
function Audio:stop(save)
    if save and self:isActive() then
        self:_saveProgress(true)
    end
    if self:currentTrack() then
        self.resume_seconds = self:getPositionSeconds()
    end
    self:_unschedule(self._sleep_fn)
    self:_stopBluetoothWatcher()
    self.sleep_at = nil
    self.sleep_end_of_track = false
    self:_teardownStream()
    self:_allowStandby()
    self.state = "idle"
end

function Audio:seekTo(seconds)
    local track = self:currentTrack()
    if not track or not self:isActive() then
        return nil, "Nothing is playing"
    end
    if not self:canSeek() then
        return nil, "Seeking is not supported for ." .. tostring(track.ext)
            .. " with this player (MP3 files, or the mplayer/sox players, can seek)."
    end
    local total = self:getTotalSeconds()
    seconds = math.max(0, seconds)
    if total then
        seconds = math.min(seconds, math.max(0, total - 1))
    end
    local was_paused = self.state == "paused"
    if self.handle and self.handle.seek_in_place then
        local ok, err = self.handle:seek_in_place(seconds)
        if ok then
            self.pos_floor = seconds * self:_bytesPerSec(track)
            if was_paused then
                self.handle:pause()
            end
        end
        return ok, err
    end
    local ok, err = self:_startStream(self.index, { start_seconds = seconds })
    if ok and was_paused then
        self:pause()
    end
    return ok, err
end

function Audio:seekRelative(delta_seconds)
    return self:seekTo(self:getPositionSeconds() + delta_seconds)
end

function Audio:skipTrack(delta)
    if not self:isActive() and self.state ~= "error" then
        return nil, "Nothing is playing"
    end
    local target = self.index + delta
    if target < 1 or target > #self.tracks then
        return nil, delta > 0 and "Already on the last track" or "Already on the first track"
    end
    self:_teardownStream(delta == 1)
    self.index = target
    self:_saveProgress(true)
    return self:_startStream(target, { start_byte = 0, keep_prefetch = delta == 1 })
end

function Audio:jumpToTrack(index)
    if index < 1 or index > #self.tracks then
        return nil, "No such track"
    end
    self:_teardownStream()
    self.index = index
    self:_saveProgress(true)
    return self:_startStream(index, { start_byte = 0 })
end

function Audio:moveTrack(from, to)
    if type(self.tracks) ~= "table" or #self.tracks < 2 then
        return nil, "Not enough tracks"
    end
    local f = math.max(1, math.min(from, #self.tracks))
    local t = math.max(1, math.min(to, #self.tracks))
    if f == t then
        return true
    end

    local cur_track = self:currentTrack()
    local item = table.remove(self.tracks, f)
    table.insert(self.tracks, t, item)

    if cur_track then
        for i, tr in ipairs(self.tracks) do
            if tr == cur_track or (tr.id and tr.id == cur_track.id) then
                self.index = i
                break
            end
        end
    else
        self.index = math.max(1, math.min(self.index, #self.tracks))
    end
    self:_saveProgress(true)
    return true
end

--- Save a bookmark at the current position. Returns bookmark table or nil, err.
function Audio:addBookmark(name)
    local track = self:currentTrack()
    if not self.key or not self.config or not track then
        return nil, "Nothing is playing"
    end
    local pos = math.floor(self:getPositionSeconds())
    local bm = {
        track_index = self.index,
        track_name = track.name,
        pos_seconds = pos,
        name = (name and name ~= "") and name or nil,
    }
    self.config:addAudioBookmark(self.key, bm)
    if self.config:get("sync_progress_to_drive") then
        pcall(function() self:_saveProgress(true) end)
    end
    return bm
end

function Audio:getBookmarks()
    if not self.key or not self.config then
        return {}
    end
    return self.config:getAudioBookmarks(self.key)
end

--- Rename/annotate bookmark `idx` (1-based, in getBookmarks() order).
function Audio:updateBookmarkNote(idx, note)
    if not self.key or not self.config or not self.config.updateAudioBookmark then
        return nil, "Nothing is playing"
    end
    note = tostring(note or ""):match("^%s*(.-)%s*$")
    local ok = self.config:updateAudioBookmark(self.key, idx, { name = note ~= "" and note or nil })
    if not ok then
        return nil, "Bookmark not found"
    end
    if self.config:get("sync_progress_to_drive") then
        pcall(function() self:_saveProgress(true) end)
    end
    return true
end

--- Jump to a saved bookmark (may switch track).
function Audio:jumpToBookmark(bm)
    if type(bm) ~= "table" or not bm.track_index or bm.track_index < 1 or bm.track_index > #self.tracks then
        return nil, "Bookmark is no longer valid for this audiobook"
    end
    if bm.track_index == self.index then
        return self:seekTo(tonumber(bm.pos_seconds) or 0)
    end
    self:_teardownStream()
    self.index = bm.track_index
    self:_saveProgress(true)
    return self:_startStream(bm.track_index, { start_seconds = tonumber(bm.pos_seconds) or 0 })
end

---------------------------------------------------------------------------
-- Embedded metadata: chapters and cover art (read lazily, cached on the track)
---------------------------------------------------------------------------

--- Read chapters + cover for `track` (defaults to the current one). Memory/RAM only.
-- Returns track.meta = { chapters = {...}, cover_path = string|nil }.
function Audio:loadTrackMeta(track)
    track = track or self:currentTrack()
    if not track then
        return nil
    end
    if track.meta then
        return track.meta
    end
    local ext = tostring(track.ext or ""):lower()
    local meta = { chapters = {} }
    if Tags.CHAPTER_EXTS[ext] and self.api and self.api.fetchRange then
        local api = self.api
        local function fetch(off, len)
            local res = api:fetchRange(track, off, len)
            return res and res.data or nil
        end
        local ok, out = pcall(Tags.load, ext, track._head, track.size, fetch)
        if ok and type(out) == "table" then
            meta.chapters = out.chapters or {}
            if out.cover and out.cover.data then
                local dir = self:_audioDir()
                if dir then
                    local suffix = out.cover.mime == "image/png" and ".png" or ".jpg"
                    local safe = tostring(track.id or "t"):gsub("[^%w_%-]", "")
                    local path = dir .. "/cover_" .. safe .. suffix
                    local fh = io.open(path, "wb")
                    if fh then
                        fh:write(out.cover.data)
                        fh:close()
                        meta.cover_path = path
                    end
                end
            end
        end
    end
    track.meta = meta
    return meta
end

function Audio:getChapters()
    local track = self:currentTrack()
    if not track or not track.meta then
        return {}
    end
    return track.meta.chapters or {}
end

function Audio:getCoverPath()
    local track = self:currentTrack()
    local p = track and track.meta and track.meta.cover_path
    if p and ok_lfs and lfs and not lfs.attributes(p) then
        return nil
    end
    return p
end

function Audio:currentChapterIndex()
    return Tags.chapterAt(self:getChapters(), self:getPositionSeconds())
end

--- Jump to the previous/next chapter (delta = -1 / +1). Previous restarts the
-- current chapter first when more than 5 s into it.
function Audio:skipChapter(delta)
    local chapters = self:getChapters()
    if #chapters == 0 then
        return nil, "No chapters in this file"
    end
    local pos = self:getPositionSeconds()
    local idx = Tags.chapterAt(chapters, pos) or 1
    local target
    if delta < 0 then
        if pos - chapters[idx].start > 5 or idx == 1 then
            target = idx
        else
            target = idx - 1
        end
    else
        target = idx + 1
    end
    if target > #chapters then
        return nil, "Already in the last chapter"
    end
    return self:seekTo(chapters[target].start)
end

function Audio:getVolume()
    if self.handle and self.handle.get_volume then
        return self.handle:get_volume()
    end
    return nil
end

function Audio:setVolume(pct)
    if self.handle and self.handle.set_volume then
        return self.handle:set_volume(pct)
    end
    return nil, "Volume control is only supported with KinAMP"
end

function Audio:setSpeed(speed)
    speed = clamp(tonumber(speed) or 1.0, 0.5, 2.0)
    self.speed = speed
    if self.config then
        self.config:set("audio_speed", speed)
    end
    if self:isActive() then
        if not (self.player_spec and self.player_spec.speed_ok) then
            return nil, "The current player does not support speed changes (try mplayer or sox)."
        end
        local pos = self:getPositionSeconds()
        local was_paused = self.state == "paused"
        local ok, err = self:_startStream(self.index, { start_seconds = pos })
        if ok and was_paused then
            self:pause()
        end
        return ok, err
    end
    return true
end

function Audio:setSleepTimer(minutes)
    self:_unschedule(self._sleep_fn)
    self.sleep_at = nil
    self.sleep_end_of_track = false
    self.sleep_end_of_chapter = false
    if minutes == "track" then
        self.sleep_end_of_track = true
        return
    end
    if minutes == "chapter" then
        self.sleep_end_of_chapter = true
        return
    end
    minutes = tonumber(minutes) or 0
    if minutes > 0 then
        self.sleep_at = self.now_fn() + minutes * 60
        self:_schedule(minutes * 60, self._sleep_fn)
    end
end

function Audio:cycleSleepTimer()
    local chapters = self.getChapters and self:getChapters() or {}
    local opts = (#chapters > 0) and { 0, 15, 30, 45, 60, "track", "chapter" } or { 0, 15, 30, 45, 60, "track" }
    local cur = 0
    if self.sleep_end_of_chapter then
        cur = "chapter"
    elseif self.sleep_end_of_track then
        cur = "track"
    elseif self.sleep_at then
        cur = math.max(1, math.ceil((self.sleep_at - self.now_fn()) / 60))
    end
    local idx = 1
    for i, v in ipairs(opts) do
        if v == cur or (type(cur) == "number" and cur > 0 and type(v) == "number" and v > 0 and cur <= v) then
            idx = i
            break
        end
    end
    local nxt = opts[(idx % #opts) + 1]
    self:setSleepTimer(nxt)
    return nxt
end

function Audio:_onSleepTimer()
    self.sleep_at = nil
    if self:isActive() then
        self:pause()
        self:_emit("info", "Sleep timer: audiobook paused.")
    end
end

--- Called from RamBuffer.purgeAll() and on exit: stop playback and kill stray players.
function Audio.purgeHook()
    if _instance then
        _instance:stop(true)
    end
    Audio.killStale()
end

RamBuffer.addPurgeHook(Audio.purgeHook)

function Audio._resetForTests()
    if _instance then
        _instance:stop(false)
    end
    _instance = nil
end

return Audio
