-- On-device Tier 1 readiness & hardware diagnostics for KOReader.
-- Verifies software/hardware state without leaking secrets (tokens/passwords).

local Config = require("gds_config")
local RamBuffer = require("gds_ram_buffer")
local GdsNetwork = require("gds_network")
local _ = require("gettext")

local ok_icons, Icons = pcall(require, "gds_icons")
local ok_audio, Audio = pcall(require, "gds_audio")
local ok_bt, Bluetooth = pcall(require, "gds_bluetooth")
local ok_lfs, lfs = pcall(require, "libs/libkoreader-lfs")
local ok_ds, DataStorage = pcall(require, "datastorage")

local Diagnostics = {}

local function fileReadable(path)
    if type(path) ~= "string" or path == "" then
        return false
    end
    local fh = io.open(path, "rb")
    if fh then
        fh:close()
        return true
    end
    return false
end

function Diagnostics.collect(opts)
    opts = opts or {}
    local cfg = opts.config
    local plugin_dir = opts.plugin_dir or ""
    local checks = {}

    local function add(id, label, ok, detail)
        table.insert(checks, {
            id = id,
            label = label,
            ok = ok == true,
            detail = tostring(detail or ""),
        })
    end

    -- 1. /tmp tmpfs RAM verification
    local strict_ram = cfg and (cfg:get("strict_ram_only") ~= false) or true
    local base_dir, is_ram, fs_info = RamBuffer.getBaseDir(strict_ram)
    local ram_line = RamBuffer.getStatusLine(cfg)
    add(
        "ram_tmpfs",
        _("RAM tmpfs (/tmp) zero-storage buffer"),
        base_dir ~= nil,
        base_dir and string.format("%s (%s) · %s", tostring(base_dir), tostring(fs_info or (is_ram and "tmpfs" or "ephemeral")), ram_line)
            or tostring(fs_info or _("Unavailable or non-tmpfs: strict RAM mode refuses streaming."))
    )

    -- 2. Cloud credentials / profile configuration (redacted)
    local configured = cfg and cfg.hasAnyConfiguredProfile and cfg:hasAnyConfiguredProfile()
        or (cfg and cfg.isConfigured and cfg:isConfigured())
    local prov = (cfg and cfg.getProvider and cfg:getProvider()) or Config.PROVIDERS.GDRIVE
    local prov_name = Config.getProviderDisplayName(prov)
    local auth_mode = cfg and cfg:get("auth_mode") or "oauth"
    local sync_on = cfg and cfg:get("sync_progress_to_drive") == true
    add(
        "cloud_auth",
        _("Cloud account & sync configuration"),
        configured == true,
        string.format("%s (%s) · AppData sync: %s", prov_name, tostring(auth_mode), sync_on and "ON" or "OFF")
    )

    -- 3. Wi-Fi / Network reachability
    local online = (opts.is_online ~= nil) and (opts.is_online == true) or GdsNetwork.isOnline()
    add(
        "network_wifi",
        _("Device network / Wi-Fi state"),
        online == true,
        online and _("Online (ready for streaming & companion sync)") or _("Offline (Wi-Fi disconnected)")
    )

    -- 4. Audiobook player (KinAMP / CLI)
    local player_spec = opts.player_spec
    if player_spec == nil and ok_audio and Audio and Audio.detectPlayer then
        local ok_p, spec = pcall(function() return Audio.detectPlayer(cfg, nil, { plugin_dir = plugin_dir }) end)
        if ok_p then
            player_spec = spec
        end
    end
    add(
        "audio_player",
        _("Audiobook player engine"),
        player_spec ~= nil,
        player_spec and string.format("%s (speed: %s)", tostring(player_spec.name or player_spec.cmd or "detected"), player_spec.speed_ok and "yes" or "no")
            or _("No player detected (install KinAMP or mpg123/mplayer/sox/ffplay)")
    )

    -- 5. Bluetooth route (LIPC)
    local bt_ok, bt_desc = false, _("Unavailable on this device")
    if opts.bt_status then
        local bst = opts.bt_status
        bt_ok = bst.supported == true
        bt_desc = bst.connected and (_("Connected: ") .. tostring(bst.device_name or "Bluetooth"))
            or (bst.enabled and _("Enabled (idle)") or (bst.supported and _("Supported (currently OFF)") or _("Not supported")))
    elseif ok_bt and Bluetooth and Bluetooth.getStatus then
        local ok_b, bst = pcall(Bluetooth.getStatus)
        if ok_b and type(bst) == "table" then
            bt_ok = bst.supported == true
            bt_desc = bst.connected and (_("Connected: ") .. tostring(bst.device_name or "Bluetooth"))
                or (bst.enabled and _("Enabled (idle)") or (bst.supported and _("Supported (currently OFF)") or _("Not supported")))
        end
    end
    add("bluetooth", _("Bluetooth audio telemetry (LIPC)"), bt_ok, bt_desc)

    -- 6. Plugin assets (Material icons, PWA mirror, Foliate)
    local icon_ok = ok_icons and Icons and Icons.exists and Icons.exists("headphones") == true
    local phtml_ok = plugin_dir ~= "" and fileReadable(plugin_dir .. "/phone_player.html")
    add(
        "plugin_assets",
        _("Bundled UI icons & companion PWA assets"),
        icon_ok and phtml_ok,
        string.format("SVG icons: %s · companion HTML: %s", icon_ok and "OK" or "missing (text fallback active)", phtml_ok and "OK" or "not checked")
    )

    local ok_count = 0
    for _, c in ipairs(checks) do
        if c.ok then
            ok_count = ok_count + 1
        end
    end

    local lines = {
        "# GDriveStream Self-Diagnostics (Redacted)",
        string.format("Score: %d / %d checks ready", ok_count, #checks),
        "",
    }
    for _, c in ipairs(checks) do
        lines[#lines + 1] = string.format("- [%s] **%s** — %s", c.ok and "OK" or "WARN", c.label, c.detail)
    end
    lines[#lines + 1] = ""
    lines[#lines + 1] = "_Note: No tokens, passwords, or private keys are included in this report._"

    return {
        checks = checks,
        ok_count = ok_count,
        total = #checks,
        report_text = table.concat(lines, "\n"),
    }
end

function Diagnostics.saveReport(report_text, target_path)
    local path = target_path
    if not path or path == "" then
        local dir = (ok_ds and DataStorage and DataStorage.getSettingsDir and DataStorage:getSettingsDir()) or nil
        if dir and dir ~= "" then
            path = dir .. "/gdrivestream_diagnostics.md"
        end
    end
    if not path or path == "" then
        return nil, "No settings directory available"
    end
    local fh, err = io.open(path, "wb")
    if not fh then
        return nil, err or "Failed to open diagnostics file"
    end
    fh:write(tostring(report_text or ""))
    fh:close()
    return path
end

return Diagnostics
