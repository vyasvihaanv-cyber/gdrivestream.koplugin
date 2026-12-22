-- Audiobook sleep screen overlay ("Playing audio") shown over KOReader's
-- default wallpaper, with backlight shutoff and unlock via Power button
-- or 4 corner buttons pressed in order (1 -> 2 -> 3 -> 4). All audio
-- features (swipe seek, two-finger pause, keep-awake, hall-sensor pause)
-- are unchanged -- only the backdrop is KOReader's screensaver image.

local Blitbuffer = require("ffi/blitbuffer")
local CenterContainer = require("ui/widget/container/centercontainer")
local Device = require("device")
local Font = require("ui/font")
local FrameContainer = require("ui/widget/container/framecontainer")
local Geom = require("ui/geometry")
local GestureRange = require("ui/gesturerange")
local HorizontalGroup = require("ui/widget/horizontalgroup")
local HorizontalSpan = require("ui/widget/horizontalspan")
local InputContainer = require("ui/widget/container/inputcontainer")
local Size = require("ui/size")
local TextBoxWidget = require("ui/widget/textboxwidget")
local TextWidget = require("ui/widget/textwidget")
local UIManager = require("ui/uimanager")
local VerticalGroup = require("ui/widget/verticalgroup")
local VerticalSpan = require("ui/widget/verticalspan")
local logger = require("logger")
local _ = require("gettext")

-- Icons & shared e-ink theme tokens
local ok_icons, Icons = pcall(require, "gds_icons")
if not ok_icons then Icons = nil end
local ok_theme, GdsTheme = pcall(require, "gds_theme")
if not ok_theme then GdsTheme = nil end

local Screen = Device.screen

local AudioSleepScreen = InputContainer:extend{
    name = "gdrivestream_audio_sleep_screen",
    covers_fullscreen = true,
    is_always_active = true,
}

AudioSleepScreen.CORNER_NAMES = {
    "Top-Left",
    "Top-Right",
    "Bottom-Right",
    "Bottom-Left",
}

AudioSleepScreen.SEQUENCE_TIMEOUT = 10
AudioSleepScreen.KEEPALIVE_INTERVAL = 45
AudioSleepScreen.active_instance = nil

local function defaultHintText()
    return _("Magnetic cover sleep paused while locked.\nUnlock: press Power or tap corners 1 -> 2 -> 3 -> 4.")
end

-- KOReader default wallpaper resolution, mirroring upstream
-- frontend/ui/screensaver.lua: honour the configured screensaver_type
-- (cover / document_cover / random_image from screensaver_dir) and fall
-- back to KOReader's bundled resources/koreader.png exactly as upstream.

local _plugin_dir_cache = nil
local function sleepPluginDir()
    if _plugin_dir_cache and _plugin_dir_cache ~= "" then
        return _plugin_dir_cache
    end
    local src = (debug.getinfo(1, "S").source or ""):gsub("^@", ""):gsub("\\", "/")
    _plugin_dir_cache = src:match("^(.*)[/\\][^/\\]+$") or ""
    return _plugin_dir_cache
end

local function readerSettings()
    return rawget(_G, "G_reader_settings")
end

local function readSsSetting(settings, key, default)
    if settings and settings.readSetting then
        local ok, v = pcall(function() return settings:readSetting(key) end)
        if ok and v ~= nil then
            return v
        end
    end
    return default
end

local function ssSettingIsTrue(settings, key)
    if settings and settings.isTrue then
        local ok, v = pcall(function() return settings:isTrue(key) end)
        return ok and v == true
    end
    return false
end

local function ssSettingIsFalse(settings, key)
    if settings and settings.isFalse then
        local ok, v = pcall(function() return settings:isFalse(key) end)
        return ok and v == true
    end
    return false
end

local function ssFileExists(path)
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

local IMAGE_EXTENSIONS = {
    png = true, jpg = true, jpeg = true, gif = true, bmp = true,
    webp = true, svg = true, tif = true, tiff = true,
}

local function isImagePath(path)
    if type(path) ~= "string" then
        return false
    end
    local ext = path:match("%.([^./\\]+)$")
    return ext ~= nil and IMAGE_EXTENSIONS[ext:lower()] == true
end

local function listSsImages(dir)
    local files = {}
    if type(dir) ~= "string" or dir == "" then
        return files
    end
    local ok_lfs, lfs = pcall(require, "libs/libkoreader-lfs")
    if not (ok_lfs and lfs and lfs.dir) then
        return files
    end
    local ok_iter, iter, state, init = pcall(lfs.dir, dir)
    if not (ok_iter and iter) then
        return files
    end
    local prefix = (dir:sub(-1) == "/") and dir or (dir .. "/")
    local ok_loop = pcall(function()
        for entry in iter, state, init do
            if type(entry) == "string" and entry ~= "." and entry ~= ".."
                and not entry:match("^%._") and isImagePath(entry) then
                table.insert(files, prefix .. entry)
            end
        end
    end)
    if not ok_loop then
        return {}
    end
    table.sort(files)
    return files
end

local function pickSsRandomImage(dir, settings)
    local files = listSsImages(dir)
    if #files == 0 then
        return nil
    end
    if ssSettingIsTrue(settings, "screensaver_cycle_images_alphabetically") then
        local idx = (tonumber(readSsSetting(settings, "screensaver_cycle_index", 0)) or 0) + 1
        if idx > #files then
            idx = 1
        end
        if settings and settings.saveSetting then
            pcall(function() settings:saveSetting("screensaver_cycle_index", idx) end)
        end
        return files[idx]
    end
    return files[math.random(#files)]
end

local function ssCoverImage(path)
    -- Book cover Blitbuffer via the running UI's bookinfo, like upstream.
    local ui = nil
    local ok_r, readerui = pcall(require, "apps/reader/readerui")
    if ok_r and readerui and readerui.instance then
        ui = readerui.instance
    end
    if not ui then
        local ok_f, fm = pcall(require, "apps/filemanager/filemanager")
        if ok_f and fm and fm.instance then
            ui = fm.instance
        end
    end
    if ui and ui.bookinfo and ui.bookinfo.getCoverImage then
        local ok_c, bb = pcall(function() return ui.bookinfo:getCoverImage(ui.document, path) end)
        if ok_c and bb then
            return bb
        end
    end
    return nil
end

--- Resolve KOReader's default sleep-screen wallpaper.
--- @return path string|nil, image Blitbuffer|nil (one of the two)
function AudioSleepScreen.resolveWallpaper(opts)
    opts = opts or {}
    local settings = opts.settings or readerSettings()
    local exists = opts.file_exists or ssFileExists

    if opts.wallpaper_file and opts.wallpaper_file ~= "" and exists(opts.wallpaper_file) then
        return opts.wallpaper_file
    end

    local stype = readSsSetting(settings, "screensaver_type", "disable")
    local path
    if stype == "document_cover" then
        local p = readSsSetting(settings, "screensaver_document_cover")
        if p and exists(p) then
            if isImagePath(p) then
                path = p
            else
                local bb = ssCoverImage(p)
                if bb then
                    return nil, bb
                end
            end
        end
    elseif stype == "cover" then
        local lastfile = readSsSetting(settings, "lastfile")
        if lastfile and exists(lastfile) then
            if isImagePath(lastfile) then
                path = lastfile
            else
                local bb = ssCoverImage(lastfile)
                if bb then
                    return nil, bb
                end
            end
        end
    end
    if not path and (stype == "random_image" or stype == "cover" or stype == "document_cover") then
        local dir = readSsSetting(settings, "screensaver_dir")
        path = pickSsRandomImage(dir, settings)
    end
    if path then
        return path
    end

    -- KOReader's own ultimate fallback image (see upstream screensaver.lua).
    local candidates = { "resources/koreader.png" }
    local pdir = opts.plugin_dir or sleepPluginDir()
    if pdir and pdir ~= "" then
        table.insert(candidates, pdir .. "/../../resources/koreader.png")
    end
    for _, c in ipairs(candidates) do
        if exists(c) then
            return c
        end
    end
    return nil
end

--- Map screen coordinates `(x, y)` into corner index 1..4 (clockwise from top-left) or nil.
function AudioSleepScreen.detectCorner(x, y, sw, sh, hit_w, hit_h)
    if type(x) ~= "number" or type(y) ~= "number" or not sw or not sh then
        return nil
    end
    hit_w = hit_w or math.max(96, math.floor(sw * 0.22))
    hit_h = hit_h or math.max(96, math.floor(sh * 0.18))
    local left = x <= hit_w
    local right = x >= (sw - hit_w)
    local top = y <= hit_h
    local bottom = y >= (sh - hit_h)
    if top and left then
        return 1
    elseif top and right then
        return 2
    elseif bottom and right then
        return 3
    elseif bottom and left then
        return 4
    end
    return nil
end

function AudioSleepScreen:_getPowerD()
    local dev = self.device or Device
    if self.power_device ~= nil then
        return self.power_device
    end
    if dev and dev.getPowerDevice then
        local ok, pd = pcall(function() return dev:getPowerDevice() end)
        if ok and pd then
            return pd
        end
    end
    return dev and dev.powerd or nil
end

function AudioSleepScreen:_scale(n)
    local scr = self.screen or Screen
    if GdsTheme and GdsTheme.scale then
        return GdsTheme.scale(n, scr)
    end
    if scr and scr.scaleBySize then
        local ok, v = pcall(function() return scr:scaleBySize(n) end)
        if ok and type(v) == "number" then
            return v
        end
    end
    return n
end

function AudioSleepScreen:_makeIcon(name, size, opts)
    if not Icons then
        return nil
    end
    local ok, widget = pcall(Icons.make, name, size, opts)
    if ok and widget then
        return widget
    end
    return nil
end

--- Corner unlock buttons: Material numbered icons (filter_1..filter_4) with a
--- plain number fallback when icons are unavailable.
function AudioSleepScreen:_makeCornerButton(label, size)
    local bs = (Size and Size.border and Size.border.window) or 2
    local inner = math.max(GdsTheme and GdsTheme.minTapSize(self.screen or Screen) or 44, size - 2 * bs)
    local icon = self:_makeIcon("filter_" .. tostring(label), math.floor(inner * 0.72), {
        fallback = tostring(label),
        fallback_face = "cfont",
        fallback_size = 22,
    })
    local content = icon or TextWidget:new{
        text = label,
        face = GdsTheme and GdsTheme.face("corner", 22) or Font:getFace("cfont", 22),
        fgcolor = Blitbuffer.COLOR_BLACK,
    }
    return FrameContainer:new{
        width = inner,
        height = inner,
        bordersize = bs,
        padding = 0,
        margin = 0,
        color = Blitbuffer.COLOR_BLACK,
        background = Blitbuffer.COLOR_WHITE,
        [1] = CenterContainer:new{
            dimen = Geom:new{ w = inner, h = inner },
            [1] = content,
        },
    }
end

--- Build a horizontal "icon + label" row, e.g. clock + 14:32.
function AudioSleepScreen:_makeIconLabelRow(icon_name, text, icon_size, font_size)
    local label = TextWidget:new{
        text = tostring(text),
        face = GdsTheme and GdsTheme.face("body", font_size or 18) or Font:getFace("smallinfofont", font_size or 18),
        fgcolor = Blitbuffer.COLOR_BLACK,
    }
    local icon = self:_makeIcon(icon_name, icon_size or 20)
    if not icon then
        return label
    end
    return HorizontalGroup:new{
        align = "center",
        icon,
        HorizontalSpan:new{ width = self:_scale(4) },
        label,
    }
end

--- Full-screen KOReader default wallpaper widget (screensaver image),
--- or nil when no wallpaper resolves / ImageWidget is unavailable, in
--- which case the caller keeps the previous plain-white layout.
function AudioSleepScreen:_makeWallpaperWidget()
    local settings = self.reader_settings or readerSettings()
    local path, bb = AudioSleepScreen.resolveWallpaper({
        settings = settings,
        plugin_dir = self.plugin_dir,
        wallpaper_file = self.wallpaper_file,
    })
    self._wallpaper_path = path
    if not path and not bb then
        return nil
    end
    local ok_img, ImageWidget = pcall(require, "ui/widget/imagewidget")
    if not ok_img or not ImageWidget then
        return nil
    end
    -- Same widget settings upstream screensaver.lua uses for its image.
    local widget_settings = {
        width = self.sw,
        height = self.sh,
        scale_factor = ssSettingIsFalse(settings, "screensaver_stretch_images") and 0 or nil,
        crop_to_fit = ssSettingIsTrue(settings, "screensaver_images_crop_to_fit"),
        stretch_limit_percentage = tonumber(readSsSetting(settings, "screensaver_stretch_limit_percentage")),
    }
    if bb then
        widget_settings.image = bb
        widget_settings.image_disposable = true
    else
        widget_settings.file = path
        widget_settings.file_do_cache = false
        widget_settings.alpha = true
    end
    local ok_w, widget = pcall(function() return ImageWidget:new(widget_settings) end)
    if not (ok_w and widget) then
        return nil
    end
    if widget._bb == nil and widget.bb == nil and widget.image == nil then
        logger.dbg("GDriveStream: wallpaper image failed to render, using plain sleep screen")
        return nil
    end
    self._wallpaper_widget = widget
    -- Border fill behind the image, honouring screensaver_img_background
    -- ("black" is upstream's default for images, "white", or "none").
    local bg_setting = tostring(readSsSetting(settings, "screensaver_img_background", "black") or "black")
    local bg
    if bg_setting == "black" then
        bg = Blitbuffer.COLOR_BLACK
    elseif bg_setting == "white" then
        bg = Blitbuffer.COLOR_WHITE
    end
    if bg ~= nil then
        local ok_fc, frame = pcall(function()
            return FrameContainer:new{
                width = self.sw,
                height = self.sh,
                bordersize = 0,
                padding = 0,
                margin = 0,
                background = bg,
                [1] = widget,
            }
        end)
        if ok_fc and frame then
            return frame
        end
    end
    return widget
end

function AudioSleepScreen:init()
    self.now_fn = self.now_fn or os.time
    self.device = self.device or Device
    self.screen = self.screen or Screen
    self.sw = self.sw or (self.screen and self.screen.getWidth and self.screen:getWidth()) or 1072
    self.sh = self.sh or (self.screen and self.screen.getHeight and self.screen:getHeight()) or 1448
    self.btn_size = math.max(60, self:_scale(64))
    self.hit_w = math.max(self.btn_size + 32, math.floor(self.sw * 0.25))
    self.hit_h = math.max(self.btn_size + 32, math.floor(self.sh * 0.20))
    self.unlock_step = 0
    self.last_tap_at = 0
    self.fl_was_on = false
    self.unlocked = false
    self.evdev_fds = {}
    self._keepalive_fn = function()
        self:_keepAwakeTick()
    end
    self._evdev_poll_fn = function()
        self:_pollPowerKeyTick()
    end

    -- Text status (book / track name).
    local status_parts = {}
    if self.engine and self.engine.getStatus then
        local ok, st = pcall(function() return self.engine:getStatus() end)
        if ok and st then
            if st.title and st.title ~= "" then
                table.insert(status_parts, tostring(st.title))
            end
            if st.track_name and st.track_name ~= "" and st.track_name ~= st.title then
                local prefix = (st.track_count or 1) > 1 and string.format("[%d/%d] ", st.track_index or 1, st.track_count) or ""
                table.insert(status_parts, prefix .. tostring(st.track_name))
            end
        end
    end
    local status_line = table.concat(status_parts, "\n")

    -- Icon status (clock + battery) replaces the old "Bat 85%" text run.
    local clock_text = os.date("%H:%M")
    local battery_pct = nil
    local ok_bp, bp = pcall(function()
        local pd = self:_getPowerD()
        if pd and pd.getCapacity then
            return pd:getCapacity()
        end
        return nil
    end)
    if ok_bp and type(bp) == "number" then
        battery_pct = math.floor(bp)
    end

    local text_w = math.floor(self.sw * 0.78)
    self.title_widget = TextWidget:new{
        text = _("Playing audio"),
        face = GdsTheme and GdsTheme.face("display", 30) or Font:getFace("tfont", 30),
        fgcolor = Blitbuffer.COLOR_BLACK,
    }
    self.subtitle_widget = TextBoxWidget:new{
        text = status_line,
        face = GdsTheme and GdsTheme.face("body", 18) or Font:getFace("smallinfofont", 18),
        width = text_w,
        alignment = "center",
        fgcolor = Blitbuffer.COLOR_BLACK,
    }
    self.hint_widget = TextBoxWidget:new{
        text = defaultHintText(),
        face = GdsTheme and GdsTheme.face("caption", 16) or Font:getFace("smallinfofont", 16),
        width = text_w,
        alignment = "center",
        fgcolor = Blitbuffer.COLOR_BLACK,
    }

    -- Title row: headphone icon + "Playing audio" (title text stays for clarity).
    local title_row = self.title_widget
    local title_icon = self:_makeIcon("headphones", self:_scale(30))
    if title_icon then
        title_row = HorizontalGroup:new{
            align = "center",
            title_icon,
            HorizontalSpan:new{ width = GdsTheme and GdsTheme.space(3, self.screen or Screen) or self:_scale(12) },
            self.title_widget,
        }
    end

    -- Meta row: clock + time, battery icon + percentage.
    local meta_items = HorizontalGroup:new{ align = "center" }
    local meta_added = false
    local function add_meta(widget, gap)
        if not widget then return end
        if meta_added then
            table.insert(meta_items, HorizontalSpan:new{ width = gap or (GdsTheme and GdsTheme.space(4, self.screen or Screen) or self:_scale(16)) })
        end
        table.insert(meta_items, widget)
        meta_added = true
    end
    if clock_text and clock_text ~= "" then
        add_meta(self:_makeIconLabelRow("schedule", clock_text, self:_scale(18), 18))
    end
    if battery_pct then
        add_meta(self:_makeIconLabelRow("battery_full", string.format("%d%%", battery_pct), self:_scale(20), 18))
    end

    local b1 = self:_makeCornerButton("1", self.btn_size)
    local b2 = self:_makeCornerButton("2", self.btn_size)
    local b3 = self:_makeCornerButton("3", self.btn_size)
    local b4 = self:_makeCornerButton("4", self.btn_size)
    self._corner_boxes = { b1, b2, b3, b4 }

    local span_w = math.max(0, self.sw - 2 * self.btn_size)
    local top_row = HorizontalGroup:new{
        b1,
        HorizontalSpan:new{ width = span_w },
        b2,
    }
    local bottom_row = HorizontalGroup:new{
        b4,
        HorizontalSpan:new{ width = span_w },
        b3,
    }

    local center_h = math.max(120, self.sh - 2 * self.btn_size)
    local center_items = VerticalGroup:new{
        align = "center",
    }
    -- NOTE: cover art is no longer drawn here -- the backdrop is now
    -- KOReader's default wallpaper (below). Cover art still shows on
    -- the Now Playing screen.
    table.insert(center_items, title_row)
    local sp_3 = GdsTheme and GdsTheme.space(3, self.screen or Screen) or self:_scale(12)
    local sp_4 = GdsTheme and GdsTheme.space(4, self.screen or Screen) or self:_scale(16)
    local sp_5 = GdsTheme and GdsTheme.space(5, self.screen or Screen) or self:_scale(24)
    local sp_2 = GdsTheme and GdsTheme.space(2, self.screen or Screen) or self:_scale(8)
    if status_line ~= "" then
        table.insert(center_items, VerticalSpan:new{ width = sp_3 })
        table.insert(center_items, self.subtitle_widget)
    end
    if meta_added then
        table.insert(center_items, VerticalSpan:new{ width = sp_4 })
        table.insert(center_items, meta_items)
    end
    table.insert(center_items, VerticalSpan:new{ width = sp_5 })
    -- Hint: lock icon above the instruction text.
    local hint_icon = self:_makeIcon("lock", self:_scale(16))
    if hint_icon then
        table.insert(center_items, hint_icon)
        table.insert(center_items, VerticalSpan:new{ width = sp_2 })
    end
    table.insert(center_items, self.hint_widget)

    -- Default KOReader wallpaper behind everything; our unlock/status
    -- features stay on top, unchanged. Without a wallpaper (or without
    -- OverlapGroup) we keep the previous plain-white layout exactly.
    local wallpaper = self:_makeWallpaperWidget()
    local center_widget = center_items
    if wallpaper then
        -- White message box over the wallpaper, mirroring KOReader's
        -- default screensaver message container, so the text stays
        -- readable over any image. Corner buttons have white frames.
        local bs = (Size and Size.border and Size.border.window) or 2
        self._center_frame = FrameContainer:new{
            bordersize = bs,
            padding = self:_scale(14),
            margin = 0,
            color = Blitbuffer.COLOR_BLACK,
            background = Blitbuffer.COLOR_WHITE,
            [1] = center_items,
        }
        center_widget = self._center_frame
    end

    local center_box = CenterContainer:new{
        dimen = Geom:new{ w = self.sw, h = center_h },
        [1] = center_widget,
    }
    self.center_items = center_items
    self.center_box = center_box

    self.dimen = Geom:new{ x = 0, y = 0, w = self.sw, h = self.sh }
    local foreground = VerticalGroup:new{
        top_row,
        center_box,
        bottom_row,
    }
    local layered = false
    if wallpaper then
        local ok_ov, OverlapGroup = pcall(require, "ui/widget/overlapgroup")
        if ok_ov and OverlapGroup then
            self._wallpaper_layer = wallpaper
            self[1] = OverlapGroup:new{
                dimen = { w = self.sw, h = self.sh },
                wallpaper,
                foreground,
            }
            layered = true
        end
    end
    if not layered then
        self[1] = FrameContainer:new{
            width = self.sw,
            height = self.sh,
            bordersize = 0,
            padding = 0,
            margin = 0,
            background = Blitbuffer.COLOR_WHITE,
            [1] = foreground,
        }
    end

    local full = Geom:new{ x = 0, y = 0, w = self.sw, h = self.sh }
    self.ges_events = {
        Tap = { GestureRange:new{ ges = "tap", range = full } },
        Hold = { GestureRange:new{ ges = "hold", range = full } },
        Swipe = { GestureRange:new{ ges = "swipe", range = full } },
        Pan = { GestureRange:new{ ges = "pan", range = full } },
        DoubleTap = { GestureRange:new{ ges = "double_tap", range = full } },
        TwoFingerTap = { GestureRange:new{ ges = "two_finger_tap", range = full } },
    }
    self.key_events = {
        Power = { { "Power" } },
        PowerPress = { { "PowerPress" } },
        PowerRelease = { { "PowerRelease" } },
        SleepCoverClosed = { { "SleepCoverClosed" } },
        Back = { { "Back" } },
    }
end

local function writeSysfsFlag(path, val)
    if not path or path == "" then
        return false
    end
    local ok_util, ffiUtil = pcall(require, "ffi/util")
    if ok_util and ffiUtil and ffiUtil.writeToSysfs then
        local ok = pcall(ffiUtil.writeToSysfs, val, path)
        if ok then
            return true
        end
    end
    local fh = io.open(path, "w")
    if not fh then
        return false
    end
    fh:write(tostring(val) .. "\n")
    fh:close()
    return true
end

function AudioSleepScreen:_disableHallSensor()
    local powerd = self:_getPowerD()
    if not powerd then
        return
    end
    local has_hall = false
    if powerd.hasHallSensor then
        local ok, v = pcall(function() return powerd:hasHallSensor() end)
        has_hall = ok and v
    elseif powerd.hall_file then
        has_hall = true
    end
    if not has_hall then
        return
    end
    local enabled = true
    if powerd.isHallSensorEnabled then
        local ok, v = pcall(function() return powerd:isHallSensorEnabled() end)
        enabled = ok and v or false
    end
    if not enabled then
        return
    end
    self.hall_was_enabled = true
    self.hall_used_toggle = false
    if powerd.hall_file and writeSysfsFlag(powerd.hall_file, 0) then
        logger.dbg("GDriveStream: Temporarily paused magnetic cover sensor:", powerd.hall_file)
    elseif powerd.onToggleHallSensor then
        self.hall_used_toggle = true
        pcall(function() powerd:onToggleHallSensor(false) end)
    end
end

function AudioSleepScreen:_restoreHallSensor()
    if not self.hall_was_enabled then
        return
    end
    local powerd = self:_getPowerD()
    self.hall_was_enabled = false
    local used_toggle = self.hall_used_toggle
    self.hall_used_toggle = false
    if not powerd then
        return
    end
    if powerd.hall_file and not used_toggle and writeSysfsFlag(powerd.hall_file, 1) then
        logger.dbg("GDriveStream: Restored magnetic cover sensor:", powerd.hall_file)
    elseif powerd.onToggleHallSensor then
        pcall(function() powerd:onToggleHallSensor(true) end)
    end
end

local SLEEP_LOCK_FLAG = "/tmp/gdrivestream_sleep_lock"
local EV_KEY = 1
local POWER_KEY_CODES = {
    [116] = true, -- KEY_POWER
    [142] = true, -- KEY_SLEEP
    [205] = true, -- KEY_SUSPEND
}
local O_RDONLY = 0
local O_NONBLOCK = 2048

local function isKindleDevice(dev)
    if not dev or not dev.isKindle then
        return false
    end
    local ok, v = pcall(function() return dev:isKindle() end)
    return ok and v == true
end

local function setLipcIntProp(service, prop, val, dev)
    if type(dev) == "table" and dev._lipc_set then
        return dev._lipc_set(service, prop, val)
    end
    if not isKindleDevice(dev) then
        return false
    end
    local pd = dev.powerd
    if pd and pd.lipc_handle and pd.lipc_handle.set_int_property then
        local ok, r = pcall(function()
            return pd.lipc_handle:set_int_property(service, prop, val)
        end)
        if ok and r ~= false then
            return true
        end
    end
    local cmd = string.format("lipc-set-prop -i %s %s %d >/dev/null 2>&1", service, prop, tonumber(val) or 0)
    if os.execute(cmd) == 0 then
        return true
    end
    local has_lipc, lipc = pcall(require, "liblipclua")
    if has_lipc and lipc then
        local ok, res = pcall(function()
            local h = lipc.init("com.github.koreader.gdrivestream")
            if not h then return false end
            local r = h:set_int_property(service, prop, val)
            h:close()
            return r ~= false
        end)
        if ok and res then
            return true
        end
    end
    return false
end

local function getLipcIntProp(service, prop, dev)
    if type(dev) == "table" and dev._lipc_get then
        return dev._lipc_get(service, prop)
    end
    if not isKindleDevice(dev) then
        return nil
    end
    local pd = dev.powerd
    if pd and pd.lipc_handle and pd.lipc_handle.get_int_property then
        local ok, val = pcall(function()
            return pd.lipc_handle:get_int_property(service, prop)
        end)
        if ok and val ~= nil then
            return tonumber(val)
        end
    end
    local p = io.popen(string.format("lipc-get-prop -i %s %s 2>/dev/null", service, prop), "r")
    if p then
        local out = p:read("*a")
        p:close()
        local num = tonumber(out and out:match("%-?%d+"))
        if num ~= nil then
            return num
        end
    end
    return nil
end

function AudioSleepScreen.recoverStaleLock(flag_path, dev)
    flag_path = flag_path or SLEEP_LOCK_FLAG
    local f = io.open(flag_path, "r")
    if not f then
        return false
    end
    f:close()
    os.remove(flag_path)
    setLipcIntProp("com.lab126.powerd", "preventScreenSaver", 0, dev or Device)
    return true
end

function AudioSleepScreen:_enablePreventSuspend()
    local dev = self.device or Device
    local ok_ps, PluginShare = pcall(require, "pluginshare")
    if ok_ps and type(PluginShare) == "table" then
        self._prev_plugin_keepalive = PluginShare.keepalive
        PluginShare.keepalive = true
    end
    local prev = getLipcIntProp("com.lab126.powerd", "preventScreenSaver", dev)
    self._prev_prevent_ss = prev
    if setLipcIntProp("com.lab126.powerd", "preventScreenSaver", 1, dev) then
        -- Double-check with lipc-set-prop if property did not flip to 1
        local now_val = getLipcIntProp("com.lab126.powerd", "preventScreenSaver", dev)
        if now_val ~= nil and now_val ~= 1 and isKindleDevice(dev) and not dev._lipc_set then
            os.execute("lipc-set-prop -i com.lab126.powerd preventScreenSaver 1 >/dev/null 2>&1")
        end
        self._prevent_ss_set = true
        local f = io.open(self.lock_flag_path or SLEEP_LOCK_FLAG, "w")
        if f then
            f:write("1\n")
            f:close()
        end
    end
end

function AudioSleepScreen:_restorePreventSuspend()
    os.remove(self.lock_flag_path or SLEEP_LOCK_FLAG)
    local ok_ps, PluginShare = pcall(require, "pluginshare")
    if ok_ps and type(PluginShare) == "table" and self._prev_plugin_keepalive ~= nil or (ok_ps and type(PluginShare) == "table" and self._prevent_ss_set) then
        PluginShare.keepalive = self._prev_plugin_keepalive
        self._prev_plugin_keepalive = nil
    end
    if not self._prevent_ss_set then
        return
    end
    self._prevent_ss_set = false
    local restore_val = (self._prev_prevent_ss ~= nil) and self._prev_prevent_ss or 0
    setLipcIntProp("com.lab126.powerd", "preventScreenSaver", restore_val, self.device or Device)
end

function AudioSleepScreen:_hookIntoSS()
    if not UIManager or type(UIManager.event_handlers) ~= "table" or self._orig_into_ss then
        return
    end
    local orig = UIManager.event_handlers.IntoSS
    if type(orig) ~= "function" then
        return
    end
    self._orig_into_ss = orig
    local ss = self
    UIManager.event_handlers.IntoSS = function(input_event, ...)
        local dev = ss.device or Device
        local args_q = dev and dev.input and dev.input.fake_event_args and dev.input.fake_event_args[input_event]
        local source = args_q and args_q[#args_q] or nil
        if not ss.unlocked and (source == 2 or source == 4 or source == nil) then
            if args_q then table.remove(args_q) end
            setLipcIntProp("com.lab126.powerd", "abortSuspend", 1, dev)
            setLipcIntProp("com.lab126.powerd", "wakeUp", 1, dev)
            ss:unlock()
            return
        end
        return orig(input_event, ...)
    end
end

function AudioSleepScreen:_unhookIntoSS()
    if self._orig_into_ss and UIManager and type(UIManager.event_handlers) == "table" then
        UIManager.event_handlers.IntoSS = self._orig_into_ss
        self._orig_into_ss = nil
    end
end

local _ev_ffi = nil
local function getEvFfi()
    if _ev_ffi ~= nil then
        return _ev_ffi
    end
    local ok, ffi = pcall(require, "ffi")
    if not ok then
        _ev_ffi = false
        return false
    end
    for _, d in ipairs({
        "int open(const char *pathname, int flags, ...);",
        "int close(int fd);",
        "long read(int fd, void *buf, unsigned long count);",
        "typedef struct { long tv_sec; long tv_usec; uint16_t type; uint16_t code; int32_t value; } gds_input_event_t;",
    }) do
        pcall(ffi.cdef, d)
    end
    _ev_ffi = ffi
    return ffi
end

local function u16le(s, i)
    local b1, b2 = s:byte(i, i + 1)
    if not b2 then return 0 end
    return b1 + b2 * 256
end

local function i32le(s, i)
    local b1, b2, b3, b4 = s:byte(i, i + 3)
    if not b4 then return 0 end
    local v = b1 + b2 * 256 + b3 * 65536 + b4 * 16777216
    if v >= 2147483648 then v = v - 4294967296 end
    return v
end

--- Inspect raw Linux `struct input_event` bytes and return true if KEY_POWER/SLEEP/SUSPEND was pressed.
function AudioSleepScreen.parseInputEvents(raw, ptr_bytes)
    if type(raw) ~= "string" or #raw < 16 then
        return false
    end
    if not ptr_bytes then
        local ffi = getEvFfi()
        ptr_bytes = ffi and ffi.sizeof("long") or 4
    end
    local ev_size = (ptr_bytes == 8) and 24 or 16
    local type_off = (ptr_bytes == 8) and 17 or 9
    local pos = 1
    while pos + ev_size - 1 <= #raw do
        local ev_type = u16le(raw, pos + type_off - 1)
        local ev_code = u16le(raw, pos + type_off + 1)
        local ev_val  = i32le(raw, pos + type_off + 3)
        if ev_type == EV_KEY and POWER_KEY_CODES[ev_code] and ev_val == 1 then
            return true
        end
        pos = pos + ev_size
    end
    return false
end

function AudioSleepScreen:_openPowerKeyWatcher()
    self:_closePowerKeyWatcher()
    local ffi = getEvFfi()
    if not ffi then
        return
    end
    local paths = self.input_paths
    if not paths then
        local dev = self.device or Device
        if not isKindleDevice(dev) then
            return
        end
        paths = {}
        local seen = {}
        local ok_lfs, lfs = pcall(require, "libs/libkoreader-lfs")
        if ok_lfs and lfs and lfs.dir then
            local ok_dir, iter, dobj = pcall(lfs.dir, "/dev/input")
            if ok_dir then
                for entry in iter, dobj do
                    if entry:match("^event%d+$") then
                        local full = "/dev/input/" .. entry
                        seen[full] = true
                        table.insert(paths, full)
                    end
                end
            end
        end
        for i = 0, 15 do
            local full = "/dev/input/event" .. tostring(i)
            if not seen[full] then
                table.insert(paths, full)
            end
        end
    end
    local buf = ffi.new("char[512]")
    for _, p in ipairs(paths) do
        local fd = tonumber(ffi.C.open(p, O_RDONLY + O_NONBLOCK))
        if fd and fd >= 0 then
            -- Drain any queued old events so only new presses after locking count
            for _ = 1, 16 do
                local n = tonumber(ffi.C.read(fd, buf, 512))
                if not n or n <= 0 then
                    break
                end
            end
            table.insert(self.evdev_fds, fd)
        end
    end
end

function AudioSleepScreen:_closePowerKeyWatcher()
    local ffi = getEvFfi()
    if self.evdev_fds and ffi then
        for _, fd in ipairs(self.evdev_fds) do
            pcall(function() ffi.C.close(fd) end)
        end
    end
    self.evdev_fds = {}
end

function AudioSleepScreen:_pollPowerKeyTick()
    if self.unlocked then
        return
    end
    local ffi = getEvFfi()
    if not ffi or not self.evdev_fds or #self.evdev_fds == 0 then
        return
    end
    local buf = self._evdev_buf
    if not buf then
        buf = ffi.new("char[512]")
        self._evdev_buf = buf
    end
    local ptr_bytes = self._evdev_ptr_bytes
    if not ptr_bytes then
        ptr_bytes = ffi.sizeof("long")
        self._evdev_ptr_bytes = ptr_bytes
    end
    for _, fd in ipairs(self.evdev_fds) do
        while true do
            local n = tonumber(ffi.C.read(fd, buf, 512))
            if not n or n <= 0 then
                break
            end
            local raw = ffi.string(buf, n)
            if AudioSleepScreen.parseInputEvents(raw, ptr_bytes) then
                logger.dbg("GDriveStream: Detected hardware KEY_POWER press, unlocking sleep screen")
                self:unlock()
                return
            end
        end
    end
    if not self.unlocked and UIManager and UIManager.scheduleIn then
        UIManager:scheduleIn(0.4, self._evdev_poll_fn)
    end
end

function AudioSleepScreen:_turnOffBacklight()
    local powerd = self:_getPowerD()
    if not powerd then
        return
    end
    local has_fl = true
    local dev = self.device or Device
    if dev and dev.hasFrontlight then
        local ok, v = pcall(function() return dev:hasFrontlight() end)
        if ok then
            has_fl = v
        end
    end
    if not has_fl then
        return
    end
    if powerd.isFrontlightOn then
        local ok, on = pcall(function() return powerd:isFrontlightOn() end)
        if ok and on then
            self.fl_was_on = true
            if powerd.turnOffFrontlight then
                pcall(function() powerd:turnOffFrontlight() end)
            end
        end
    end
end

function AudioSleepScreen:_restoreBacklight()
    if not self.fl_was_on then
        return
    end
    local powerd = self:_getPowerD()
    self.fl_was_on = false
    if powerd and powerd.turnOnFrontlight then
        pcall(function() powerd:turnOnFrontlight() end)
    end
end

function AudioSleepScreen:_keepAwakeTick()
    if self.unlocked then
        return
    end
    local powerd = self:_getPowerD()
    if powerd and powerd.resetT1Timeout then
        pcall(function() powerd:resetT1Timeout() end)
        if UIManager and UIManager.scheduleIn then
            UIManager:scheduleIn(AudioSleepScreen.KEEPALIVE_INTERVAL, self._keepalive_fn)
        end
    end
end

function AudioSleepScreen:onShow()
    AudioSleepScreen.active_instance = self
    self:_turnOffBacklight()
    self:_disableHallSensor()
    self:_enablePreventSuspend()
    self:_hookIntoSS()
    self:_openPowerKeyWatcher()
    if #self.evdev_fds > 0 and UIManager and UIManager.scheduleIn then
        UIManager:scheduleIn(0.4, self._evdev_poll_fn)
    end
    local powerd = self:_getPowerD()
    if powerd and powerd.resetT1Timeout and UIManager and UIManager.scheduleIn then
        pcall(function() powerd:resetT1Timeout() end)
        UIManager:scheduleIn(AudioSleepScreen.KEEPALIVE_INTERVAL, self._keepalive_fn)
    end
    if UIManager and UIManager.setDirty then
        UIManager:setDirty(self, "full")
    end
    return true
end

function AudioSleepScreen:_setHint(msg)
    self._hint_text = msg
    if self.hint_widget and self.hint_widget.setText then
        pcall(function() self.hint_widget:setText(msg) end)
    end
    if self.center_items and self.center_items.resetLayout then
        pcall(function() self.center_items:resetLayout() end)
    end
    if self.center_box and self.center_box.resetLayout then
        pcall(function() self.center_box:resetLayout() end)
    end
    if self._center_frame and self._center_frame.resetLayout then
        pcall(function() self._center_frame:resetLayout() end)
    end
    if UIManager and UIManager.setDirty then
        UIManager:setDirty(self, "ui")
    end
end

--- Process a single corner index (`1`..`4`) or `nil` (outside corners). Returns true if unlocked.
function AudioSleepScreen:handleCornerTap(idx)
    if self.unlocked then
        return true
    end
    local now = self.now_fn()
    if self.unlock_step > 0 and (now - (self.last_tap_at or 0)) > AudioSleepScreen.SEQUENCE_TIMEOUT then
        self.unlock_step = 0
    end
    if idx == self.unlock_step + 1 then
        self.unlock_step = idx
        self.last_tap_at = now
        if self.unlock_step >= 4 then
            self:unlock()
            return true
        end
        self:_setHint(string.format(_("Unlock: %d/4 -> tap corner %d (%s)"),
            self.unlock_step, self.unlock_step + 1, AudioSleepScreen.CORNER_NAMES[self.unlock_step + 1]))
        return false
    end

    if idx == 1 then
        self.unlock_step = 1
        self.last_tap_at = now
        self:_setHint(string.format(_("Unlock: 1/4 -> tap corner 2 (%s)"), AudioSleepScreen.CORNER_NAMES[2]))
    elseif self.unlock_step > 0 then
        self.unlock_step = 0
        self.last_tap_at = 0
        self:_setHint(_("Sequence reset — press Power or tap corners 1 -> 2 -> 3 -> 4."))
    elseif idx ~= nil then
        self:_setHint(_("Start at corner 1 (Top-Left), then tap 2 -> 3 -> 4."))
    end
    return false
end

function AudioSleepScreen:onTap(_arg, ges)
    local pos = ges and ges.pos
    if pos then
        local idx = nil
        local slop = self:_scale(24)
        for i, box in ipairs(self._corner_boxes or {}) do
            local d = box and box.dimen
            if d and d.w and d.h and d.w > 0 and d.h > 0 then
                if pos.x >= d.x - slop and pos.x <= d.x + d.w + slop
                    and pos.y >= d.y - slop and pos.y <= d.y + d.h + slop then
                    idx = i
                    break
                end
            end
        end
        if not idx then
            idx = AudioSleepScreen.detectCorner(pos.x, pos.y, self.sw, self.sh, self.hit_w, self.hit_h)
        end
        self:handleCornerTap(idx)
    end
    return true
end

function AudioSleepScreen:onHold(_arg, ges)
    return self:onTap(nil, ges)
end
function AudioSleepScreen:_skipSeconds()
    local eng = self.engine
    if eng and eng.config and eng.config.get then
        local v = tonumber(eng.config:get("audio_skip_seconds"))
        if v and v > 0 then
            return math.floor(v)
        end
    end
    return 30
end

function AudioSleepScreen:onSwipe(_arg, ges)
    if self.unlocked then
        return true
    end
    local dir = ges and ges.direction
    if (dir == "west" or dir == "east") and self.engine and self.engine.seekRelative then
        local skip = self:_skipSeconds()
        local delta = (dir == "west") and -skip or skip
        local ok, err = pcall(function() return self.engine:seekRelative(delta) end)
        if ok then
            self:_setHint(delta < 0
                and string.format(_("Rewound %ds (still locked)"), skip)
                or string.format(_("Skipped +%ds (still locked)"), skip))
        elseif err then
            self:_setHint(tostring(err))
        end
    end
    return true
end

function AudioSleepScreen:onPan() return true end
function AudioSleepScreen:onDoubleTap(_arg, ges)
    return self:onTap(nil, ges)
end

function AudioSleepScreen:onTwoFingerTap()
    if self.unlocked then
        return true
    end
    if self.engine and self.engine.togglePause then
        pcall(function() self.engine:togglePause() end)
        local paused = self.engine.state == "paused"
        self:_setHint(paused
            and _("Paused — two-finger tap to resume (still locked).")
            or _("Playing — two-finger tap to pause (still locked)."))
    end
    return true
end
function AudioSleepScreen:onBack() return true end
function AudioSleepScreen:onSleepCoverClosed() return true end

function AudioSleepScreen:onPower()
    logger.dbg("GDriveStream: Unlocking audio sleep screen via Power key")
    self:unlock()
    return true
end

function AudioSleepScreen:onPowerPress()
    logger.dbg("GDriveStream: Unlocking audio sleep screen via PowerPress")
    self:unlock()
    return true
end

function AudioSleepScreen:onPowerRelease()
    return true
end

function AudioSleepScreen:onResume()
    if self.unlocked then
        return
    end
    -- Unlock cleanly right after KindlePowerD:afterResume() finishes its frontlight pass.
    if UIManager and UIManager.scheduleIn then
        UIManager:scheduleIn(0.15, function()
            if not self.unlocked then
                self:unlock()
            end
        end)
    else
        self:unlock()
    end
end

function AudioSleepScreen:unlock()
    if self.unlocked then
        return
    end
    self.unlocked = true
    if AudioSleepScreen.active_instance == self then
        AudioSleepScreen.active_instance = nil
    end
    if UIManager and UIManager.unschedule then
        pcall(function() UIManager:unschedule(self._keepalive_fn) end)
        pcall(function() UIManager:unschedule(self._evdev_poll_fn) end)
    end
    self:_closePowerKeyWatcher()
    self:_unhookIntoSS()
    self:_restorePreventSuspend()
    self:_restoreHallSensor()
    self:_restoreBacklight()
    if UIManager and UIManager.close then
        UIManager:close(self)
    end
    if UIManager and UIManager.setDirty then
        UIManager:setDirty("all", "ui")
    end
    if self.on_unlock then
        local cb = self.on_unlock
        self.on_unlock = nil
        cb()
    end
end

function AudioSleepScreen:onCloseWidget()
    if self._cover_widget and self._cover_widget.free then
        pcall(function() self._cover_widget:free() end)
        self._cover_widget = nil
    end
    if self._wallpaper_widget and self._wallpaper_widget.free then
        pcall(function() self._wallpaper_widget:free() end)
        self._wallpaper_widget = nil
    end
    if UIManager and UIManager.unschedule then
        pcall(function() UIManager:unschedule(self._keepalive_fn) end)
        pcall(function() UIManager:unschedule(self._evdev_poll_fn) end)
    end
    if AudioSleepScreen.active_instance == self then
        AudioSleepScreen.active_instance = nil
    end
    self:_closePowerKeyWatcher()
    self:_unhookIntoSS()
    self:_restorePreventSuspend()
    self:_restoreHallSensor()
    self:_restoreBacklight()
end

return AudioSleepScreen
