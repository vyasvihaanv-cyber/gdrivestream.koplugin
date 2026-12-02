-- Fast, non-blocking Wi-Fi / network connectivity helper for Google Drive Stream.
-- Avoids false "not connected to Wi-Fi" prompts on Kindle/e-ink devices where
-- KOReader's default `NetworkMgr:isOnline()` (blocking DNS to dns.msftncsi.com)
-- or stale KOReader Wi-Fi toggle flags fail even while OS Wi-Fi is active.

local ok_ui_net, DefaultNetworkMgr = pcall(require, "ui/network/manager")
local ok_dev, DefaultDevice = pcall(require, "device")
local ok_lfs, lfs = pcall(require, "libs/libkoreader-lfs")
local ok_socket, default_socket = pcall(require, "socket")

local GdsNetwork = {}

local _cached_online_at = 0

local function trim(s)
    return (tostring(s or ""):gsub("^%s+", ""):gsub("%s+$", ""))
end

local function readSmall(path)
    local fh = io.open(path, "r")
    if not fh then
        return nil
    end
    local s = fh:read(64)
    fh:close()
    return s
end

local function defaultCapture(cmd)
    local p = io.popen(cmd .. " 2>/dev/null", "r")
    if not p then
        return nil
    end
    local out = p:read("*a")
    p:close()
    return out
end

local function isUsableIp(ip)
    return type(ip) == "string"
        and ip:match("^%d+%.%d+%.%d+%.%d+$") ~= nil
        and ip ~= "0.0.0.0"
        and not ip:match("^127%.")
        and not ip:match("^169%.254%.")
end

function GdsNetwork.invalidateCache()
    _cached_online_at = 0
end

--- Non-blocking local routing table check via UDP socket (sends zero packets).
function GdsNetwork.probeRouteIp(opts)
    opts = opts or {}
    local sock = opts.socket
    if sock == nil then
        sock = ok_socket and default_socket or nil
    end
    if not sock or (not sock.udp4 and not sock.udp) then
        return nil
    end
    for _, host in ipairs({ "1.1.1.1", "8.8.8.8" }) do
        local ok, ip = pcall(function()
            local udp = sock.udp4 and sock.udp4() or sock.udp()
            if not udp then
                return nil
            end
            udp:settimeout(0)
            udp:setpeername(host, 80)
            local local_ip = udp:getsockname()
            udp:close()
            return local_ip
        end)
        if ok and isUsableIp(ip) then
            return ip
        end
    end
    return nil
end

--- Check Linux sysfs interface link state (`/sys/class/net/<iface>/operstate`).
function GdsNetwork.hasUpInterface(opts)
    opts = opts or {}
    local sys_dir = opts.sys_net_dir or "/sys/class/net"
    local read_fn = opts.read_fn or readSmall
    local candidates = opts.interfaces
    if not candidates then
        candidates = {}
        local seen = {}
        if ok_lfs and lfs and lfs.dir then
            local ok_dir, iter, dir_obj = pcall(lfs.dir, sys_dir)
            if ok_dir and iter then
                for entry in iter, dir_obj do
                    if entry ~= "." and entry ~= ".." and entry ~= "lo" then
                        seen[entry] = true
                        table.insert(candidates, entry)
                    end
                end
            end
        end
        for _, fallback in ipairs({ "wlan0", "mlan0", "wlp1s0", "eth0", "usb0" }) do
            if not seen[fallback] then
                table.insert(candidates, fallback)
            end
        end
    end

    for _, iface in ipairs(candidates) do
        if iface ~= "lo" then
            local op = trim(read_fn(sys_dir .. "/" .. iface .. "/operstate") or ""):lower()
            if op == "up" then
                return true, iface
            end
            if op == "unknown" then
                local carrier = trim(read_fn(sys_dir .. "/" .. iface .. "/carrier") or "")
                if carrier == "1" then
                    return true, iface
                end
            end
        end
    end
    return false
end

--- Fast, accurate connectivity check that honors real Kindle/Linux Wi-Fi state.
function GdsNetwork.isOnline(opts)
    opts = opts or {}
    local custom = (opts.network_mgr ~= nil) or (opts.socket ~= nil) or (opts.sys_net_dir ~= nil)
        or (opts.read_fn ~= nil) or (opts.capture_fn ~= nil) or (opts.device ~= nil) or (opts.no_cache == true)
    local now = (opts.now_fn and opts.now_fn()) or os.time()
    if not custom and _cached_online_at > 0 and (now - _cached_online_at) < 2 then
        return true
    end

    local nm = opts.network_mgr
    if nm == nil and not opts.no_network_mgr then
        nm = ok_ui_net and DefaultNetworkMgr or nil
    end

    local function confirm()
        if not custom then
            _cached_online_at = now
        end
        return true
    end

    -- 1. Non-blocking KOReader link-state checks (avoid blocking DNS when link is known up)
    if nm then
        if nm.isConnected then
            local ok, connected = pcall(function() return nm:isConnected() end)
            if ok and connected then
                return confirm()
            end
        end
    end

    -- 2. Non-blocking kernel routing-table lookup (0 packets, detects OS-managed Wi-Fi)
    if opts.socket ~= false and GdsNetwork.probeRouteIp(opts) then
        return confirm()
    end

    -- 3. Linux sysfs interface operstate check (wlan0/mlan0/etc.)
    if opts.sys_net_dir ~= false and GdsNetwork.hasUpInterface(opts) then
        return confirm()
    end

    -- 4. Kindle LIPC Wi-Fi daemon state (`cmState == CONNECTED`)
    local dev = opts.device
    if dev == nil then
        dev = ok_dev and DefaultDevice or nil
    end
    if dev and dev.isKindle and dev:isKindle() then
        local capture = opts.capture_fn or defaultCapture
        local st = trim(capture("lipc-get-prop com.lab126.wifid cmState") or ""):upper()
        if st == "CONNECTED" then
            return confirm()
        end
    end

    -- 5. Fallback to KOReader's own online check if available
    if nm and nm.isOnline then
        local ok, online = pcall(function() return nm:isOnline() end)
        if ok and online then
            return confirm()
        end
    end

    return false
end

--- Run `fn()` immediately if Wi-Fi/network is connected; otherwise delegate to KOReader's prompt.
function GdsNetwork.runWhenOnline(fn, opts)
    if not fn then
        return
    end
    opts = opts or {}
    if GdsNetwork.isOnline(opts) then
        fn()
        return
    end
    local nm = opts.network_mgr
    if nm == nil and not opts.no_network_mgr then
        nm = ok_ui_net and DefaultNetworkMgr or nil
    end
    if nm and nm.runWhenOnline then
        nm:runWhenOnline(fn)
    else
        fn()
    end
end

return GdsNetwork
