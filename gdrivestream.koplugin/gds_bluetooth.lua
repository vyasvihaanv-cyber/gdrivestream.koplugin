-- Kindle Bluetooth controls & AVRCP headset button integration
-- via `com.lab126.btfd` LIPC service for Google Drive Stream (gdrivestream.koplugin).
-- Works cleanly on jailbroken Kindles (gracefully no-ops / disabled on non-Kindle devices).

local ButtonDialog = require("ui/widget/buttondialog")
local InfoMessage = require("ui/widget/infomessage")
local UIManager = require("ui/uimanager")
local logger = require("logger")
local _ = require("gettext")

local ok_lfs, lfs = pcall(require, "libs/libkoreader-lfs")

local Bluetooth = {}

local function shellQuote(s)
    return "'" .. tostring(s):gsub("'", "'\\''") .. "'"
end

local function trim(s)
    return (tostring(s or ""):gsub("^%s+", ""):gsub("%s+$", ""))
end

local function defaultRunCapture(cmd)
    local p = io.popen(cmd .. " 2>/dev/null", "r")
    if not p then
        return nil
    end
    local out = p:read("*a")
    p:close()
    return out
end

local function defaultExec(cmd)
    local rc = os.execute(cmd .. " >/dev/null 2>&1")
    return rc == 0 or rc == true
end

local _supported_cache = nil
local _paired_cache = nil
local _paired_cached_at = 0
local _status_cache = nil
local _status_cached_at = 0

function Bluetooth.invalidateCache()
    _status_cache = nil
    _status_cached_at = 0
    _paired_cache = nil
    _paired_cached_at = 0
end

function Bluetooth.isSupported(opts)
    opts = opts or {}
    if opts.supported ~= nil then
        return opts.supported == true
    end
    if not opts.capture_fn and _supported_cache ~= nil then
        return _supported_cache
    end
    local capture = opts.capture_fn or defaultRunCapture
    local p = capture("command -v lipc-get-prop")
    local ok = type(p) == "string" and trim(p) ~= ""
    if not opts.capture_fn then
        _supported_cache = ok
    end
    return ok
end

function Bluetooth.parsePairedList(raw)
    if type(raw) ~= "string" or trim(raw) == "" then
        return {}
    end
    local devices = {}
    local seen = {}
    for line in raw:gmatch("[^\r\n]+") do
        local mac = line:match("([%x][%x]:[%x][%x]:[%x][%x]:[%x][%x]:[%x][%x]:[%x][%x])")
        if mac then
            local name = trim(line:gsub(mac:gsub(":", "%%:"), "")):gsub("^[=:%-|>%s]+", ""):gsub("[%|,;]+$", "")
            if name == "" then
                name = mac
            end
            if not seen[mac] then
                seen[mac] = true
                table.insert(devices, { mac = mac, name = name })
            end
        end
    end
    return devices
end

function Bluetooth.getStatus(opts)
    opts = opts or {}
    if not Bluetooth.isSupported(opts) then
        return {
            supported = false,
            enabled = false,
            connected = false,
            device_name = "",
            paired = {},
        }
    end
    local now = os.time()
    local use_cache = (not opts.capture_fn) and (not opts.no_cache) and (not opts.refresh_paired)
    if use_cache and _status_cache and (now - _status_cached_at) < 3 then
        return _status_cache
    end

    local capture = opts.capture_fn or defaultRunCapture
    local state_raw, dev_raw
    if not opts.capture_fn then
        -- Single shell fork instead of separate calls for BTstate and BTconnectedDevName
        local combined = capture("lipc-get-prop com.lab126.btfd BTstate; printf '\\n---\\n'; lipc-get-prop com.lab126.btfd BTconnectedDevName") or ""
        local part1, part2 = combined:match("^(.-)\n%-%-%-\n(.*)$")
        if part1 then
            state_raw = trim(part1)
            dev_raw = trim(part2)
        else
            state_raw = trim(capture("lipc-get-prop com.lab126.btfd BTstate") or "")
            dev_raw = trim(capture("lipc-get-prop com.lab126.btfd BTconnectedDevName") or "")
        end
    else
        state_raw = trim(capture("lipc-get-prop com.lab126.btfd BTstate") or "")
        dev_raw = trim(capture("lipc-get-prop com.lab126.btfd BTconnectedDevName") or "")
    end

    local enabled = (tonumber(state_raw) or 0) > 0
    if dev_raw == "none" or dev_raw == "(null)" or dev_raw == "null" then
        dev_raw = ""
    end

    local paired
    if not opts.capture_fn and not opts.refresh_paired and _paired_cache and (now - _paired_cached_at) < 60 then
        paired = _paired_cache
    else
        local paired_raw = capture("lipc-get-prop com.lab126.btfd ListPaired") or ""
        paired = Bluetooth.parsePairedList(paired_raw)
        if not opts.capture_fn then
            _paired_cache = paired
            _paired_cached_at = now
        end
    end

    local st = {
        supported = true,
        enabled = enabled,
        connected = dev_raw ~= "",
        device_name = dev_raw,
        paired = paired,
    }
    if not opts.capture_fn then
        _status_cache = st
        _status_cached_at = now
    end
    return st
end

function Bluetooth.setEnabled(on, opts)
    opts = opts or {}
    if not Bluetooth.isSupported(opts) then
        return false, "Kindle Bluetooth service is unavailable on this device"
    end
    Bluetooth.invalidateCache()
    local exec = opts.exec_fn or defaultExec
    local val = on and "1:1" or "0:1"
    local ok = exec("lipc-set-prop -s com.lab126.btfd BTenable " .. val)
    return ok, ok and nil or "Failed to toggle Kindle Bluetooth"
end

function Bluetooth.connect(target_mac, opts)
    opts = opts or {}
    if not Bluetooth.isSupported(opts) then
        return false, "Kindle Bluetooth service is unavailable on this device"
    end
    local exec = opts.exec_fn or defaultExec
    local st = Bluetooth.getStatus(opts)
    Bluetooth.invalidateCache()
    if not st.enabled then
        Bluetooth.setEnabled(true, opts)
    end
    local mac = trim(target_mac or "")
    if mac == "" and st.paired and st.paired[1] then
        mac = st.paired[1].mac
    end
    if mac ~= "" then
        local ok = exec("lipc-set-prop -s com.lab126.btfd Connect " .. shellQuote(mac))
        if ok then
            return true
        end
    end
    local ok2 = exec("lipc-set-prop -s com.lab126.btfd ensureBTconnection " .. shellQuote(mac ~= "" and mac or "1"))
    return ok2, ok2 and nil or "Could not trigger Bluetooth connection (pair headphones in Kindle Settings first)"
end

function Bluetooth.disconnect(target_mac, opts)
    opts = opts or {}
    if not Bluetooth.isSupported(opts) then
        return false
    end
    local exec = opts.exec_fn or defaultExec
    local st = Bluetooth.getStatus(opts)
    Bluetooth.invalidateCache()
    local mac = trim(target_mac or "")
    if mac ~= "" then
        return exec("lipc-set-prop -s com.lab126.btfd Disconnect " .. shellQuote(mac))
    end
    if st.paired and st.paired[1] then
        return exec("lipc-set-prop -s com.lab126.btfd Disconnect " .. shellQuote(st.paired[1].mac))
    end
    return false
end

--- Automatically ensure Bluetooth audio route is up when user enabled `audio_bt_autoconnect`.
function Bluetooth.ensureConnectedForAudio(config, opts)
    opts = opts or {}
    if config and config:get("audio_bt_autoconnect") == false then
        return false, "disabled"
    end
    local st = Bluetooth.getStatus(opts)
    if not st.supported then
        return false, "unsupported"
    end
    if st.connected then
        return true, st.device_name
    end
    local pref = config and trim(config:get("audio_bt_device") or "") or ""
    if pref ~= "" or #st.paired > 0 or not st.enabled then
        local ok = Bluetooth.connect(pref, opts)
        return ok, pref
    end
    return false, "no_paired_device"
end

--- Parse one line from `lipc-wait-event com.lab126.btfd BTavrcpCommand`.
function Bluetooth.parseAvrcpLine(line)
    local s = trim(line):lower()
    if s == "" then
        return nil
    end
    if s:find("next", 1, true) or s:find("forward", 1, true) or s:find("0x4b", 1, true) then
        return "next"
    end
    if s:find("prev", 1, true) or s:find("backward", 1, true) or s:find("0x4c", 1, true) then
        return "prev"
    end
    if s:find("btavrcpcommand", 1, true) or s == "1" or s == "0" or s:find("play", 1, true) or s:find("pause", 1, true) then
        return "toggle"
    end
    return "toggle"
end

--- Start a non-blocking single-shot `lipc-wait-event` loop in RAM for headset AVRCP buttons.
function Bluetooth.createAvrcpWatcher(opts)
    opts = opts or {}
    if not Bluetooth.isSupported(opts) and not opts.events_file then
        return nil
    end
    local dir = opts.dir or "/tmp/gdrivestream_ram/_audio"
    local events_file = opts.events_file or (dir .. "/bt_avrcp.events")
    local pid_file = opts.pid_file or (dir .. "/bt_avrcp.pid")

    if opts.spawn_watcher ~= false then
        os.execute("mkdir -p " .. shellQuote(dir) .. " >/dev/null 2>&1")
        os.remove(events_file)
        os.remove(pid_file)
        local fh = io.open(events_file, "wb")
        if fh then fh:close() end
        local script = string.format(
            "sh -c 'echo $$ > %s; trap \"exit 0\" TERM INT; while true; do lipc-wait-event com.lab126.btfd BTavrcpCommand >> %s 2>/dev/null || sleep 2; done' >/dev/null 2>&1 &",
            shellQuote(pid_file), shellQuote(events_file)
        )
        os.execute(script)
    end

    local watcher = {
        events_file = events_file,
        pid_file = pid_file,
        offset = 0,
        stopped = false,
    }

    function watcher:poll()
        if self.stopped then
            return {}
        end
        local fh = io.open(self.events_file, "rb")
        if not fh then
            return {}
        end
        local sz = fh:seek("end") or 0
        if sz <= self.offset then
            fh:close()
            return {}
        end
        fh:seek("set", self.offset)
        local chunk = fh:read(sz - self.offset) or ""
        fh:close()
        self.offset = sz

        local actions = {}
        for line in chunk:gmatch("[^\r\n]+") do
            local act = Bluetooth.parseAvrcpLine(line)
            if act then
                table.insert(actions, act)
            end
        end
        return actions
    end

    function watcher:stop()
        if self.stopped then
            return
        end
        self.stopped = true
        local pf = io.open(self.pid_file, "r")
        if pf then
            local pid = tonumber(pf:read("*a") or "")
            pf:close()
            if pid and pid > 1 then
                os.execute("kill -TERM " .. tostring(math.floor(pid)) .. " >/dev/null 2>&1")
            end
        end
        os.remove(self.pid_file)
        os.remove(self.events_file)
    end

    return watcher
end

function Bluetooth.showMenu(config, opts)
    opts = opts or {}
    local st = Bluetooth.getStatus(opts)
    local autoconnect = not config or config:get("audio_bt_autoconnect") ~= false
    local avrcp = not config or config:get("audio_bt_avrcp") ~= false

    local status_str
    if not st.supported then
        status_str = _("Kindle Bluetooth LIPC daemon is not available on this device.\n(Pair/connect Bluetooth from your OS settings.)")
    elseif st.connected then
        status_str = string.format(_("Bluetooth: ON\nConnected: %s"), st.device_name)
    elseif st.enabled then
        status_str = _("Bluetooth: ON (not connected to headphones)")
    else
        status_str = _("Bluetooth: OFF")
    end

    local buttons = {}
    if st.supported then
        table.insert(buttons, {
            {
                text = st.enabled and _("Turn Bluetooth OFF") or _("Turn Bluetooth ON"),
                callback = function()
                    Bluetooth.setEnabled(not st.enabled, opts)
                    if opts.on_change then opts.on_change() end
                    Bluetooth.showMenu(config, opts)
                end,
            },
            {
                text = _("Reconnect Audio"),
                callback = function()
                    local pref = config and config:get("audio_bt_device") or ""
                    local ok, err = Bluetooth.connect(pref, opts)
                    if opts.on_change then opts.on_change() end
                    UIManager:show(InfoMessage:new{
                        text = ok and _("Connecting Bluetooth audio…") or tostring(err),
                        timeout = 2,
                    })
                end,
            },
        })
        for _, dev in ipairs(st.paired or {}) do
            local is_cur = st.device_name ~= "" and dev.name == st.device_name
            table.insert(buttons, {
                {
                    text = (is_cur and "✓ " or "🎧 ") .. dev.name,
                    callback = function()
                        if config then
                            config:set("audio_bt_device", dev.mac)
                        end
                        if is_cur then
                            Bluetooth.disconnect(dev.mac, opts)
                        else
                            Bluetooth.connect(dev.mac, opts)
                        end
                        if opts.on_change then opts.on_change() end
                        Bluetooth.showMenu(config, opts)
                    end,
                },
            })
        end
    end

    if config then
        table.insert(buttons, {
            {
                text = _("Auto-connect BT on Play: ") .. (autoconnect and _("ON") or _("OFF")),
                callback = function()
                    config:set("audio_bt_autoconnect", not autoconnect)
                    Bluetooth.showMenu(config, opts)
                end,
            },
        })
        table.insert(buttons, {
            {
                text = _("Headset AVRCP Buttons: ") .. (avrcp and _("ON") or _("OFF")),
                callback = function()
                    config:set("audio_bt_avrcp", not avrcp)
                    Bluetooth.showMenu(config, opts)
                end,
            },
        })
    end

    local dlg
    dlg = ButtonDialog:new{
        title = _("Bluetooth Audio Controls\n\n") .. status_str,
        buttons = buttons,
    }
    UIManager:show(dlg)
    return dlg
end

return Bluetooth
