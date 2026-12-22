-- Full-screen Now Playing page for Google Drive Stream audiobooks.
-- Displays book/track metadata, Bluetooth status, progress bar, primary playback
-- controls, and secondary utilities (Bluetooth, Volume/Speed, Sleep Timer, Tracks,
-- Audio Sleep Screen, Stop & Forget RAM) in an e-ink friendly fullscreen layout.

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
local _ = require("gettext")

local Audio = require("gds_audio")
local RamBuffer = require("gds_ram_buffer")

-- Icons & shared e-ink design tokens
local ok_icons, Icons = pcall(require, "gds_icons")
if not ok_icons then Icons = nil end
local ok_theme, GdsTheme = pcall(require, "gds_theme")
if not ok_theme then GdsTheme = nil end

local ok_bt, Bluetooth = pcall(require, "gds_bluetooth")
local ok_line, LineWidget = pcall(require, "ui/widget/linewidget")
local ok_prog, ProgressWidget = pcall(require, "ui/widget/progresswidget")
local Screen = Device.screen

local NowPlayingScreen = InputContainer:extend{
    name = "gdrivestream_now_playing",
    covers_fullscreen = true,
}

local STATE_LABEL = {
    buffering = "Buffering",
    playing = "Playing",
    paused = "Paused",
    error = "! Stopped (error)",
    finished = "+ Finished",
    idle = "Stopped",
}

function NowPlayingScreen:_scale(n)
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

--- Button showing a Material icon (vendored decided source, see
--- `icons/README.md`) beside an optional text label. `label` may be ""
--- for an icon-only button; `fallback` is the text shown when the icon
--- file or SVG renderer is unavailable (the previous text-only label).
--- The box records `_icon_name`/`_icon_group`/`_label_widget` so dynamic
--- buttons (Play/Pause, Volume/Speed) can swap their icon in place.
function NowPlayingScreen:_makeButtonBox(id, label, w, h, font_size, inverted, icon_name, fallback)
    label = label or ""
    local fg = inverted and Blitbuffer.COLOR_WHITE or Blitbuffer.COLOR_BLACK
    local bg = inverted and Blitbuffer.COLOR_BLACK or Blitbuffer.COLOR_WHITE
    local bs = (Size and Size.border and Size.border.window) or 2
    local iw = math.max(8, w - 2 * bs)
    local ih = math.max(8, h - 2 * bs)

    local icon_size
    if label == "" then
        icon_size = math.min(48, math.floor(ih * 0.55))
    else
        icon_size = math.min(36, math.floor(ih * 0.45))
    end
    icon_size = math.max(16, icon_size)
    local icon_span_w = math.max(4, self:_scale(6))

    local icon_widget
    if icon_name and Icons and Icons.make then
        local ok_iw, widget = pcall(Icons.make, icon_name, icon_size, { fallback = nil })
        if ok_iw then
            icon_widget = widget
        end
    end

    local content
    local label_widget
    local icon_group
    if icon_widget and label ~= "" then
        label_widget = TextWidget:new{
            text = label,
            face = Font:getFace("smallinfofont", font_size or 17),
            max_width = math.max(10, iw - icon_size - icon_span_w - 8),
            fgcolor = fg,
        }
        icon_group = HorizontalGroup:new{
            align = "center",
            icon_widget,
            HorizontalSpan:new{ width = icon_span_w },
            label_widget,
        }
        content = icon_group
    elseif icon_widget then
        content = icon_widget
    else
        local text = (fallback ~= nil and fallback ~= "") and fallback or label
        label_widget = TextWidget:new{
            text = text,
            face = Font:getFace("smallinfofont", font_size or 17),
            max_width = math.max(10, iw - 8),
            fgcolor = fg,
        }
        content = label_widget
    end

    local box = FrameContainer:new{
        width = iw,
        height = ih,
        bordersize = bs,
        padding = 0,
        margin = 0,
        radius = 8,
        color = Blitbuffer.COLOR_BLACK,
        background = bg,
        [1] = CenterContainer:new{
            dimen = Geom:new{ w = iw, h = ih },
            [1] = content,
        },
        _action_id = id,
        _icon_name = icon_name,
        _icon_size = icon_size,
        _icon_group = icon_group,
        _label_widget = label_widget,
    }
    if self._button_boxes then
        table.insert(self._button_boxes, { id = id, box = box })
    end
    return box
end

function NowPlayingScreen:_registerZone(id, x, y, w, h, fn)
    self.actions[id] = fn
    table.insert(self.hit_zones, {
        id = id,
        x1 = x,
        y1 = y,
        x2 = x + w,
        y2 = y + h,
        fn = fn,
    })
end

--- Convert a tap X coordinate on the progress bar into target seek seconds.
function NowPlayingScreen.seekSecondsFromTap(tap_x, bar_x, bar_w, total_seconds)
    if type(tap_x) ~= "number" or type(bar_x) ~= "number" or not bar_w or bar_w <= 0 then
        return nil
    end
    local total = tonumber(total_seconds)
    if not total or total <= 0 then
        return nil
    end
    local frac = (tap_x - bar_x) / bar_w
    if frac < 0 then frac = 0 elseif frac > 1 then frac = 1 end
    return math.min(math.max(0, total - 1), math.floor(frac * total + 0.5))
end

function NowPlayingScreen:_computeViewModel(content_w)
    local engine = self.engine
    local st = engine and engine:getStatus() or {
        state = "idle",
        title = _("Audiobook"),
        track_index = 0,
        track_count = 0,
        pos_seconds = 0,
        buffer_bytes = 0,
        speed = 1.0,
    }
    local playing = (st.state == "playing" or st.state == "buffering")
    local title_str = tostring(st.title or st.track_name or _("Audiobook"))
    local track_prefix = (st.track_count or 0) > 1 and string.format("[%d/%d] ", st.track_index or 1, st.track_count) or ""
    local track_str = st.track_name and (track_prefix .. tostring(st.track_name)) or ""
    if track_str == title_str then
        track_str = ""
    end
    if st.chapter_title and st.chapter_title ~= "" then
        local ch_line = string.format(_("Ch %d/%d: %s"), st.chapter_index or 1, st.chapter_count or 1, tostring(st.chapter_title))
        track_str = track_str ~= "" and (track_str .. "\n" .. ch_line) or ch_line
    end

    local bt_text = _("Bluetooth: Manage audio output")
    if ok_bt and Bluetooth then
        local bst = Bluetooth.getStatus(self.bt_opts)
        if bst.supported then
            if bst.connected then
                bt_text = _("Bluetooth: ") .. tostring(bst.device_name)
            elseif bst.enabled then
                bt_text = _("Bluetooth: ON (not connected)")
            else
                bt_text = _("Bluetooth: OFF (tap to connect)")
            end
        end
    end

    local clock_bat_parts = {}
    local clock_str = os.date("%H:%M")
    if clock_str and clock_str ~= "" then
        table.insert(clock_bat_parts, clock_str)
    end
    local dev = self.device or Device
    local ok_bat, bat_pct = pcall(function()
        local pd = (dev and dev.getPowerDevice and dev:getPowerDevice()) or (dev and dev.powerd)
        if pd and pd.getCapacity then
            return pd:getCapacity()
        end
        return nil
    end)
    if ok_bat and type(bat_pct) == "number" then
        table.insert(clock_bat_parts, string.format(_("Bat %d%%"), math.floor(bat_pct)))
    end
    local dev_tail = (#clock_bat_parts > 0) and (" · " .. table.concat(clock_bat_parts, " · ")) or ""

    local state_str = (STATE_LABEL[st.state] or tostring(st.state))
        .. (st.player_name and (" · " .. tostring(st.player_name)) or "")
        .. dev_tail
    local ram_str = string.format(_("RAM queue: %s · 0 bytes on flash"), RamBuffer.formatBytes(st.buffer_bytes or 0))
    local extra_notice = st.error or st.notice or ""
    if st.sleep_at then
        local rem = math.max(1, math.ceil((st.sleep_at - os.time()) / 60))
        extra_notice = string.format(_("Sleep timer: %d min left"), rem)
            .. (extra_notice ~= "" and (" · " .. extra_notice) or "")
    elseif st.sleep_track then
        extra_notice = _("Sleep at end of track")
            .. (extra_notice ~= "" and (" · " .. extra_notice) or "")
    elseif st.sleep_chapter then
        extra_notice = _("Sleep at end of chapter")
            .. (extra_notice ~= "" and (" · " .. extra_notice) or "")
    end

    local pos_s = tonumber(st.pos_seconds) or 0
    local tot_s = tonumber(st.total_seconds)
    local ratio = 0
    if tot_s and tot_s > 0 then
        ratio = math.max(0, math.min(1, pos_s / tot_s))
    end
    local inner_w = math.max(4, content_w - 4)
    local fill_w = math.max(2, math.floor(inner_w * ratio))
    local empty_w = math.max(0, inner_w - fill_w)

    local pos_label = Audio.formatTime(pos_s)
    local tot_label = tot_s and tot_s > 0 and Audio.formatTime(tot_s) or "--:--"
    local pct_label = tot_s and tot_s > 0 and string.format("%d%%", math.floor(ratio * 100 + 0.5)) or ""
    local eta_parts = {}
    if st.chapter_remaining_seconds and st.chapter_count and st.chapter_count > 1 then
        table.insert(eta_parts, "-" .. Audio.formatTime(st.chapter_remaining_seconds) .. " ch")
    end
    if st.remaining_seconds and tot_s and tot_s > 0 then
        table.insert(eta_parts, "-" .. Audio.formatTime(st.remaining_seconds) .. " left")
    end
    local eta_label = table.concat(eta_parts, " · ")
    local speed_or_vol = st.vol_ok
        and (st.volume and string.format("Vol %d%%", st.volume) or _("Volume"))
        or string.format("%.2g×", st.speed or 1)
    local vol_btn = st.vol_ok
        and (st.volume and string.format(_("Vol %d%%"), st.volume) or _("Volume"))
        or string.format(_("Speed %.2g×"), st.speed or 1)

    local summary = pos_label .. " · " .. (pct_label ~= "" and (pct_label .. " · ") or "") .. tot_label
    if eta_label ~= "" then
        summary = summary .. " (" .. eta_label .. ")"
    end
    summary = summary .. " · " .. speed_or_vol

    return {
        st = st,
        playing = playing,
        ratio = ratio,
        title_str = title_str,
        line2_str = track_str ~= "" and track_str or state_str,
        line3_str = track_str ~= "" and (state_str .. "\n" .. bt_text) or bt_text,
        line4_str = extra_notice ~= "" and (ram_str .. "\n" .. extra_notice) or ram_str,
        fill_w = fill_w,
        empty_w = empty_w,
        time_summary = summary,
        play_label = playing and _("Pause") or _("Play"),
        vol_label = vol_btn,
        sleep_label = (st.sleep_at or st.sleep_track or st.sleep_chapter) and _("Timer On") or _("Sleep"),
        tracks_label = (st.track_count or 0) > 1 and string.format(_("Tracks (%d)"), st.track_count) or _("Chapters"),
    }
end

local function setWidgetText(w, new_text)
    if not w then
        return false
    end
    new_text = tostring(new_text or "")
    if w.text == new_text then
        return false
    end
    if w.setText then
        w:setText(new_text)
        return true
    end
    if w.free then
        pcall(function() w:free() end)
    end
    w.text = new_text
    if w.init then
        pcall(function() w:init() end)
    end
    return true
end

local function resetWidgetLayout(container)
    if container and container.resetLayout then
        pcall(function() container:resetLayout() end)
    end
end

--- Swap a button's icon in place (Play/Pause, Volume/Speed). The desired
--- name is always tracked on the box; the widget is only replaced when an
--- icon group was built (i.e. SVG rendering is available), so text-only
--- builds keep working through the label widget alone.
function NowPlayingScreen:_refreshButtonIcon(box, desired_name)
    if not box or not desired_name or box._icon_name == desired_name then
        return false
    end
    box._icon_name = desired_name
    local group = box._icon_group
    if group and Icons and Icons.make then
        local ok_iw, widget = pcall(Icons.make, desired_name, box._icon_size or 28, { fallback = nil })
        if ok_iw and widget then
            group[1] = widget
            resetWidgetLayout(group)
            resetWidgetLayout(box[1])
            return true
        end
    end
    return false
end

function NowPlayingScreen:_applyViewModel(vm)
    local w = self._w
    if not w then
        return false
    end
    self.status_snapshot = vm.st
    local meta_dirty = false
    if setWidgetText(w.title, vm.title_str) then meta_dirty = true end
    if setWidgetText(w.line2, vm.line2_str) then meta_dirty = true end
    if setWidgetText(w.line3, vm.line3_str) then meta_dirty = true end
    if setWidgetText(w.line4, vm.line4_str) then meta_dirty = true end
    if meta_dirty then
        resetWidgetLayout(w.meta_group)
    end

    local time_dirty = setWidgetText(w.time_summary, vm.time_summary)
    if w.progress_widget and w.progress_widget.setPercentage then
        pcall(function() w.progress_widget:setPercentage(vm.ratio) end)
    else
        if w.fill_bar then w.fill_bar.width = vm.fill_w end
        if w.empty_bar then w.empty_bar.width = vm.empty_w end
        resetWidgetLayout(w.prog_group)
    end
    if time_dirty then
        resetWidgetLayout(w.prog_section)
    end

    self:_refreshButtonIcon(w.play_box, vm.playing and "pause_white" or "play_arrow_white")
    if setWidgetText(w.play_label, vm.play_label) and w.play_box then
        resetWidgetLayout(w.play_box[1])
    end
    self:_refreshButtonIcon(w.vol_box, (vm.st and vm.st.vol_ok) and "volume_up" or "speed")
    if setWidgetText(w.vol_label, vm.vol_label) and w.vol_box then
        resetWidgetLayout(w.vol_box[1])
    end
    if setWidgetText(w.sleep_label, vm.sleep_label) and w.sleep_box then
        resetWidgetLayout(w.sleep_box[1])
    end
    if setWidgetText(w.tracks_label, vm.tracks_label) and w.tracks_box then
        resetWidgetLayout(w.tracks_box[1])
    end
    return true
end

function NowPlayingScreen:_buildLayout()
    local sw, sh = self.sw, self.sh
    local pad_x = math.max(18, self:_scale(24))
    local content_w = sw - 2 * pad_x
    self.hit_zones = {}
    self.actions = {}
    self._button_boxes = {}

    local engine = self.engine
    local ui = self.ui_controller
    local vm = self:_computeViewModel(content_w)
    local st = vm.st
    local skip = tonumber(self.config and self.config:get("audio_skip_seconds")) or 30

    local function doAct(fn)
        if ui and ui._act then
            ui:_act(fn)
        elseif fn then
            fn()
            self:refreshView()
        end
    end

    local action_fns = {
        back = function()
            self:close()
        end,
        sleep_screen = function()
            if ui and ui.showSleepScreen then
                ui:showSleepScreen()
            end
        end,
        bluetooth = function()
            if ui and ui.showBluetoothMenu then
                ui:showBluetoothMenu()
            elseif ok_bt and Bluetooth then
                Bluetooth.showMenu(self.config, {
                    on_change = function() self:refreshView() end,
                })
            end
        end,
        prev_track = function()
            doAct(function() return engine:skipTrack(-1) end)
        end,
        seek_back = function()
            doAct(function() return engine:seekRelative(-skip) end)
        end,
        toggle_pause = function()
            local cur_playing = engine and (engine.state == "playing" or engine.state == "buffering")
            doAct(function()
                if cur_playing then
                    return engine:pause()
                end
                return engine:resume()
            end)
        end,
        seek_fwd = function()
            doAct(function() return engine:seekRelative(skip) end)
        end,
        next_track = function()
            doAct(function() return engine:skipTrack(1) end)
        end,
        vol_or_speed = function()
            if ui then
                local cur_st = engine and engine:getStatus() or st
                if cur_st.vol_ok and ui.showVolumeMenu then
                    ui:showVolumeMenu()
                elseif ui.showSpeedMenu then
                    ui:showSpeedMenu()
                end
            end
        end,
        sleep_timer = function()
            if ui and ui.showSleepMenu then
                ui:showSleepMenu()
            end
        end,
        tracks = function()
            local cur_tc = engine and engine.tracks and #engine.tracks or 0
            if cur_tc >= 1 and ui and ui.showTrackList then
                self:close()
                ui:showTrackList()
            end
        end,
        refresh = function()
            self:refreshView()
        end,
        prev_chapter = function()
            doAct(function()
                if engine.loadTrackMeta then
                    pcall(engine.loadTrackMeta, engine)
                end
                if engine.skipChapter then
                    return engine:skipChapter(-1)
                end
                return nil, "Chapters unavailable"
            end)
        end,
        next_chapter = function()
            doAct(function()
                if engine.loadTrackMeta then
                    pcall(engine.loadTrackMeta, engine)
                end
                if engine.skipChapter then
                    return engine:skipChapter(1)
                end
                return nil, "Chapters unavailable"
            end)
        end,
        bookmarks = function()
            if ui and ui.showBookmarks then
                self:close()
                ui:showBookmarks()
            end
        end,
        stop = function()
            self:close()
            if ui and ui.stopAndForget then
                ui:stopAndForget()
            elseif engine then
                engine:stop(true)
                RamBuffer.purgeAll()
            end
        end,
        settings = function()
            if ui and ui.showSettings then
                self:close()
                ui:showSettings()
            end
        end,
    }
    self.actions.refresh = action_fns.refresh

    local header_h = math.max(GdsTheme and GdsTheme.minTapSize(self.screen or Screen) or 44, math.max(64, self:_scale(72)))
    local header_btn_w = math.floor(sw * 0.28)
    local header_mid_w = math.max(80, sw - 2 * header_btn_w)
    local top_bar = HorizontalGroup:new{
        self:_makeButtonBox("back", _("Back"), header_btn_w, header_h, 18, false, "arrow_back", _("< Back")),
        CenterContainer:new{
            dimen = Geom:new{ w = header_mid_w, h = header_h },
            [1] = TextWidget:new{
                text = _("Now Playing"),
                face = GdsTheme and GdsTheme.face("title", 22) or Font:getFace("tfont", 22),
                fgcolor = Blitbuffer.COLOR_BLACK,
            },
        },
        self:_makeButtonBox("sleep_screen", _("Sleep"), header_btn_w, header_h, 18, false, "bedtime", _("Sleep")),
    }
    self:_registerZone("back", 0, 0, header_btn_w, header_h, action_fns.back)
    self:_registerZone("sleep_screen", sw - header_btn_w, 0, header_btn_w, header_h, action_fns.sleep_screen)

    local divider
    if ok_line and LineWidget then
        divider = LineWidget:new{
            dimen = Geom:new{ w = sw, h = 2 },
            background = Blitbuffer.COLOR_BLACK,
        }
    else
        divider = FrameContainer:new{
            width = sw,
            height = 2,
            bordersize = 0,
            padding = 0,
            margin = 0,
            background = Blitbuffer.COLOR_BLACK,
            [1] = VerticalSpan:new{ width = 2 },
        }
    end

    local bar_h = math.max(16, self:_scale(18))
    local progress_widget, fill_bar, empty_bar, prog_group, prog_bar
    if ok_prog and ProgressWidget then
        progress_widget = ProgressWidget:new{
            width = content_w,
            height = bar_h,
            percentage = vm.ratio,
            margin_v = 0,
            margin_h = 0,
            bordersize = 2,
            bgcolor = Blitbuffer.COLOR_WHITE,
            fillcolor = Blitbuffer.COLOR_BLACK,
        }
        prog_bar = progress_widget
    else
        local inner_bar_h = math.max(6, bar_h - 6)
        fill_bar = FrameContainer:new{
            width = vm.fill_w,
            height = inner_bar_h,
            bordersize = 0,
            padding = 0,
            margin = 0,
            background = Blitbuffer.COLOR_BLACK,
            [1] = VerticalSpan:new{ width = inner_bar_h },
        }
        empty_bar = HorizontalSpan:new{ width = vm.empty_w }
        prog_group = HorizontalGroup:new{ fill_bar, empty_bar }
        prog_bar = FrameContainer:new{
            width = content_w,
            height = bar_h,
            bordersize = 2,
            padding = 1,
            margin = 0,
            color = Blitbuffer.COLOR_BLACK,
            background = Blitbuffer.COLOR_WHITE,
            [1] = prog_group,
        }
    end

    local gap = math.max(8, GdsTheme and GdsTheme.space(3, self.screen or Screen) or self:_scale(12))
    local min_tap = GdsTheme and GdsTheme.minTapSize(self.screen or Screen) or 44
    local row1_h = math.max(math.max(84, min_tap), self:_scale(98))
    local row2_h = math.max(math.max(68, min_tap), self:_scale(76))
    local row3_h = math.max(math.max(64, min_tap), self:_scale(70))

    local w5 = math.floor((content_w - 4 * gap) / 5)
    local play_w = math.floor(w5 * 1.25)
    local side_w = math.floor((content_w - 4 * gap - play_w) / 4)

    local play_box = self:_makeButtonBox("toggle_pause", vm.play_label, play_w, row1_h, 24, true, vm.playing and "pause_white" or "play_arrow_white", vm.play_label)
    local primary_row = HorizontalGroup:new{
        self:_makeButtonBox("prev_track", "", side_w, row1_h, 24, false, "skip_previous", "|<"),
        HorizontalSpan:new{ width = gap },
        self:_makeButtonBox("seek_back", skip .. "s", side_w, row1_h, 18, false, "fast_rewind", "<< " .. skip .. "s"),
        HorizontalSpan:new{ width = gap },
        play_box,
        HorizontalSpan:new{ width = gap },
        self:_makeButtonBox("seek_fwd", skip .. "s", side_w, row1_h, 18, false, "fast_forward", skip .. "s >>"),
        HorizontalSpan:new{ width = gap },
        self:_makeButtonBox("next_track", "", side_w, row1_h, 24, false, "skip_next", ">|"),
    }

    local w4 = math.floor((content_w - 3 * gap) / 4)
    local vol_box = self:_makeButtonBox("vol_or_speed", vm.vol_label, w4, row2_h, 18, false, st.vol_ok and "volume_up" or "speed", vm.vol_label)
    local sleep_box = self:_makeButtonBox("sleep_timer", vm.sleep_label, w4, row2_h, 18, false, "bedtime", vm.sleep_label)
    local tracks_box = self:_makeButtonBox("tracks", vm.tracks_label, w4, row2_h, 18, false, "queue_music", vm.tracks_label)
    local util_row1 = HorizontalGroup:new{
        self:_makeButtonBox("bluetooth", _("BT"), w4, row2_h, 18, false, "bluetooth", _("BT")),
        HorizontalSpan:new{ width = gap },
        vol_box,
        HorizontalSpan:new{ width = gap },
        sleep_box,
        HorizontalSpan:new{ width = gap },
        tracks_box,
    }

    local w3 = math.floor((content_w - 4 * gap) / 5)
    local util_row2 = HorizontalGroup:new{
        self:_makeButtonBox("prev_chapter", _("Ch"), w3, row3_h, 15, false, "chevron_left", _("< Ch")),
        HorizontalSpan:new{ width = gap },
        self:_makeButtonBox("bookmarks", _("Marks"), w3, row3_h, 15, false, "bookmark", _("Marks")),
        HorizontalSpan:new{ width = gap },
        self:_makeButtonBox("stop", _("Stop"), w3, row3_h, 15, false, "stop", _("Stop")),
        HorizontalSpan:new{ width = gap },
        self:_makeButtonBox("settings", _("Settings"), w3, row3_h, 15, false, "settings", _("Settings")),
        HorizontalSpan:new{ width = gap },
        self:_makeButtonBox("next_chapter", _("Ch"), w3, row3_h, 15, false, "chevron_right", _("Ch >")),
    }

    local title_w = TextBoxWidget:new{
        text = vm.title_str,
        face = GdsTheme and GdsTheme.face("title", 24) or Font:getFace("tfont", 24),
        width = content_w,
        alignment = "center",
        fgcolor = Blitbuffer.COLOR_BLACK,
    }
    local line2_w = TextBoxWidget:new{
        text = vm.line2_str,
        face = GdsTheme and GdsTheme.face("body", 18) or Font:getFace("smallinfofont", 18),
        width = content_w,
        alignment = "center",
        fgcolor = Blitbuffer.COLOR_BLACK,
    }
    local line3_w = TextBoxWidget:new{
        text = vm.line3_str,
        face = GdsTheme and GdsTheme.face("caption", 15) or Font:getFace("smallinfofont", 15),
        width = content_w,
        alignment = "center",
        fgcolor = Blitbuffer.COLOR_BLACK,
    }
    local line4_w = TextBoxWidget:new{
        text = vm.line4_str,
        face = GdsTheme and GdsTheme.face("caption", 15) or Font:getFace("smallinfofont", 15),
        width = content_w,
        alignment = "center",
        fgcolor = Blitbuffer.COLOR_BLACK,
    }
    local time_summary_w = TextWidget:new{
        text = vm.time_summary,
        face = GdsTheme and GdsTheme.face("caption", 15) or Font:getFace("smallinfofont", 15),
        max_width = content_w,
        fgcolor = Blitbuffer.COLOR_BLACK,
    }

    local cover_holder = VerticalGroup:new{
        align = "center",
        VerticalSpan:new{ width = 0 },
    }
    local sp_sm = GdsTheme and GdsTheme.space(2, self.screen or Screen) or self:_scale(8)
    local sp_md = GdsTheme and GdsTheme.space(3, self.screen or Screen) or self:_scale(12)
    local meta_group = VerticalGroup:new{
        align = "center",
        cover_holder,
        title_w,
        VerticalSpan:new{ width = sp_sm },
        line2_w,
        VerticalSpan:new{ width = sp_md },
        line3_w,
        VerticalSpan:new{ width = sp_sm },
        line4_w,
    }

    local prog_box_h = bar_h + self:_scale(36)
    local span1_h = self:_scale(10)
    local span2_h = self:_scale(18)
    local span3_h = gap
    local fixed_controls_h = prog_box_h + span1_h + row1_h + span2_h + row2_h + span3_h + row3_h
    local top_space = math.max(120, sh - header_h - 2 - fixed_controls_h - pad_x)

    local prog_y = header_h + 2 + top_space
    local row1_y = prog_y + prog_box_h + span1_h
    local row2_y = row1_y + row1_h + span2_h
    local row3_y = row2_y + row2_h + span3_h

    local x = pad_x
    self:_registerZone("prev_track", x, row1_y, side_w, row1_h, action_fns.prev_track)
    x = x + side_w + gap
    self:_registerZone("seek_back", x, row1_y, side_w, row1_h, action_fns.seek_back)
    x = x + side_w + gap
    self:_registerZone("toggle_pause", x, row1_y, play_w, row1_h, action_fns.toggle_pause)
    x = x + play_w + gap
    self:_registerZone("seek_fwd", x, row1_y, side_w, row1_h, action_fns.seek_fwd)
    x = x + side_w + gap
    self:_registerZone("next_track", x, row1_y, side_w, row1_h, action_fns.next_track)

    x = pad_x
    self:_registerZone("bluetooth", x, row2_y, w4, row2_h, action_fns.bluetooth)
    x = x + w4 + gap
    self:_registerZone("vol_or_speed", x, row2_y, w4, row2_h, action_fns.vol_or_speed)
    x = x + w4 + gap
    self:_registerZone("sleep_timer", x, row2_y, w4, row2_h, action_fns.sleep_timer)
    x = x + w4 + gap
    self:_registerZone("tracks", x, row2_y, w4, row2_h, action_fns.tracks)

    x = pad_x
    self:_registerZone("prev_chapter", x, row3_y, w3, row3_h, action_fns.prev_chapter)
    x = x + w3 + gap
    self:_registerZone("bookmarks", x, row3_y, w3, row3_h, action_fns.bookmarks)
    x = x + w3 + gap
    self:_registerZone("stop", x, row3_y, w3, row3_h, action_fns.stop)
    x = x + w3 + gap
    self:_registerZone("settings", x, row3_y, w3, row3_h, action_fns.settings)
    x = x + w3 + gap
    self:_registerZone("next_chapter", x, row3_y, w3, row3_h, action_fns.next_chapter)
    self:_registerZone("bluetooth_banner", pad_x, header_h + 10, content_w, math.floor(top_space * 0.85), action_fns.bluetooth)

    self._prog_bar = prog_bar
    self._prog_zone = { x = pad_x, y = prog_y, w = content_w, h = bar_h }

    local meta_center = CenterContainer:new{
        dimen = Geom:new{ w = sw, h = top_space },
        [1] = meta_group,
    }

    local prog_section = VerticalGroup:new{
        align = "center",
        prog_bar,
        VerticalSpan:new{ width = span1_h },
        time_summary_w,
    }

    self._w = {
        content_w = content_w,
        title = title_w,
        line2 = line2_w,
        line3 = line3_w,
        line4 = line4_w,
        time_summary = time_summary_w,
        meta_group = meta_group,
        prog_section = prog_section,
        progress_widget = progress_widget,
        fill_bar = fill_bar,
        empty_bar = empty_bar,
        prog_group = prog_group,
        play_box = play_box,
        vol_box = vol_box,
        sleep_box = sleep_box,
        tracks_box = tracks_box,
        play_label = play_box._label_widget or play_box[1][1],
        vol_label = vol_box._label_widget or vol_box[1][1],
        sleep_label = sleep_box._label_widget or sleep_box[1][1],
        tracks_label = tracks_box._label_widget or tracks_box[1][1],
    }
    self.status_snapshot = st
    self._w.cover_holder = cover_holder
    self._w.meta_center = meta_center
    self._w.top_space = top_space
    self._cover_path = nil
    self._cover_widget = nil
    self[1] = FrameContainer:new{
        width = sw,
        height = sh,
        bordersize = 0,
        padding = 0,
        margin = 0,
        background = Blitbuffer.COLOR_WHITE,
        [1] = VerticalGroup:new{
            top_bar,
            divider,
            meta_center,
            CenterContainer:new{
                dimen = Geom:new{ w = sw, h = prog_box_h },
                [1] = prog_section,
            },
            VerticalSpan:new{ width = span1_h },
            CenterContainer:new{
                dimen = Geom:new{ w = sw, h = row1_h },
                [1] = primary_row,
            },
            VerticalSpan:new{ width = span2_h },
            CenterContainer:new{
                dimen = Geom:new{ w = sw, h = row2_h },
                [1] = util_row1,
            },
            VerticalSpan:new{ width = span3_h },
            CenterContainer:new{
                dimen = Geom:new{ w = sw, h = row3_h },
                [1] = util_row2,
            },
            VerticalSpan:new{ width = pad_x },
        },
    }
end

function NowPlayingScreen:init()
    self.now_fn = self.now_fn or os.time
    self.screen = self.screen or Screen
    self.sw = self.sw or (self.screen and self.screen.getWidth and self.screen:getWidth()) or 1072
    self.sh = self.sh or (self.screen and self.screen.getHeight and self.screen:getHeight()) or 1448
    self._closed = false
    self._last_interaction_at = self.now_fn()
    self._refresh_fn = function()
        self:_onRefreshTick()
    end

    self.dimen = Geom:new{ x = 0, y = 0, w = self.sw, h = self.sh }
    self:_buildLayout()

    local full = Geom:new{ x = 0, y = 0, w = self.sw, h = self.sh }
    self.ges_events = {
        Tap = { GestureRange:new{ ges = "tap", range = full } },
        DoubleTap = { GestureRange:new{ ges = "double_tap", range = full } },
        Hold = { GestureRange:new{ ges = "hold", range = full } },
    }
    self.key_events = {
        Back = { { "Back" } },
        PageFwd = { { "RPgFwd" }, { "LPgFwd" } },
        PageBack = { { "RPgBack" }, { "LPgBack" } },
    }
end

function NowPlayingScreen:_checkAutoSleep()
    if self._closed then
        return false
    end
    local ui = self.ui_controller
    if not (ui and ui.showSleepScreen) or ui.dialog then
        return false
    end
    if not self.engine or self.engine.state ~= "playing" then
        return false
    end
    local timeout = tonumber(self.config and self.config:get("audio_auto_sleep_seconds")) or 0
    if timeout <= 0 then
        return false
    end
    local now = (self.now_fn and self.now_fn()) or os.time()
    if (now - (self._last_interaction_at or now)) >= timeout then
        self._last_interaction_at = now
        ui:showSleepScreen()
        return true
    end
    return false
end

function NowPlayingScreen:_onRefreshTick()
    if self._closed then
        return
    end
    if self:_checkAutoSleep() then
        return
    end
    self:refreshView()
    self:_maybeLoadCover()
    if self.engine and self.engine:isActive() and UIManager.scheduleIn then
        UIManager:scheduleIn(5, self._refresh_fn)
    end
end

--- Show (or clear) the embedded cover art above the title when space allows.
function NowPlayingScreen:updateCover()
    local w = self._w
    if self._closed or not w or not w.cover_holder or not self.engine then
        return
    end
    local path = self.engine.getCoverPath and self.engine:getCoverPath() or nil
    if path == self._cover_path then
        return
    end
    local holder = w.cover_holder
    if self._cover_widget and self._cover_widget.free then
        pcall(function() self._cover_widget:free() end)
    end
    self._cover_widget = nil
    self._cover_path = nil
    holder[1] = VerticalSpan:new{ width = 0 }
    holder[2] = nil
    if path then
        local ok_img, ImageWidget = pcall(require, "ui/widget/imagewidget")
        if ok_img and ImageWidget then
            local used = 0
            if w.meta_group and w.meta_group.getSize then
                local ok_sz, sz = pcall(function() return w.meta_group:getSize() end)
                used = ok_sz and sz and sz.h or 0
            end
            local avail = (w.top_space or 0) - used - self:_scale(24)
            local side = math.min(avail, math.floor(w.content_w * 0.7), self:_scale(460))
            if side >= self:_scale(110) then
                local ok_new, img = pcall(function()
                    return ImageWidget:new{
                        file = path,
                        width = side,
                        height = side,
                        scale_factor = 0,
                        file_do_cache = false,
                    }
                end)
                if ok_new and img then
                    holder[1] = img
                    holder[2] = VerticalSpan:new{ width = self:_scale(12) }
                    self._cover_widget = img
                    self._cover_path = path
                end
            end
        end
    end
    resetWidgetLayout(holder)
    resetWidgetLayout(w.meta_group)
    resetWidgetLayout(w.meta_center)
    if UIManager.setDirty then
        pcall(function() UIManager:setDirty(self, "ui") end)
    end
end

--- Read tags for the current track once (network, small) and then show its cover & chapters.
function NowPlayingScreen:_maybeLoadCover()
    local engine = self.engine
    local track = engine and engine.currentTrack and engine:currentTrack()
    if self._closed or not track or not engine.loadTrackMeta then
        return
    end
    if self._cover_checked_id == track.id then
        return
    end
    self._cover_checked_id = track.id
    local had_meta = track.meta ~= nil
    if not had_meta then
        pcall(function() engine:loadTrackMeta(track) end)
    end
    self:updateCover()
    if not had_meta and track.meta and track.meta.chapters and #track.meta.chapters > 0 then
        self:refreshView()
    end
end

function NowPlayingScreen:onShow()
    self._last_interaction_at = (self.now_fn and self.now_fn()) or os.time()
    if not self._closed and self.engine and self.engine:isActive() and UIManager.scheduleIn then
        UIManager:unschedule(self._refresh_fn)
        UIManager:scheduleIn(5, self._refresh_fn)
    end
    if not self._closed and UIManager.scheduleIn then
        self._cover_fn = self._cover_fn or function() self:_maybeLoadCover() end
        UIManager:scheduleIn(1.0, self._cover_fn)
    end
    return true
end

function NowPlayingScreen:refreshView()
    if self._closed then
        return
    end
    if self._w then
        local vm = self:_computeViewModel(self._w.content_w)
        self:_applyViewModel(vm)
    else
        self:_buildLayout()
    end
    if UIManager.setDirty then
        pcall(function() UIManager:setDirty(self, "ui") end)
    end
end

function NowPlayingScreen:triggerAction(action_id)
    local fn = self.actions and self.actions[action_id]
    if fn then
        fn()
        return true
    end
    return false
end

function NowPlayingScreen:_seekByProgressTap(pos)
    local bd = (self._prog_bar and self._prog_bar.dimen) or self._prog_zone
    if not (bd and bd.w and bd.w > 0) then
        return false
    end
    local slop = self:_scale(24)
    if pos.x < bd.x - 4 or pos.x > bd.x + bd.w + 4
        or pos.y < bd.y - slop or pos.y > bd.y + (bd.h or 16) + slop then
        return false
    end
    local total = self.engine and self.engine.getTotalSeconds and self.engine:getTotalSeconds()
    local target = NowPlayingScreen.seekSecondsFromTap(pos.x, bd.x, bd.w, total)
    if target == nil then
        return false
    end
    if self.ui_controller and self.ui_controller._act then
        self.ui_controller:_act(function() return self.engine:seekTo(target) end)
    elseif self.engine and self.engine.seekTo then
        self.engine:seekTo(target)
        self:refreshView()
    end
    return true
end

function NowPlayingScreen:onTap(_, ges)
    self._last_interaction_at = (self.now_fn and self.now_fn()) or os.time()
    local pos = ges and ges.pos
    if not pos then
        return true
    end
    for _, b in ipairs(self._button_boxes or {}) do
        local d = b.box and b.box.dimen
        if d and d.w and d.h and d.w > 0 and d.h > 0 then
            if pos.x >= d.x - 4 and pos.x <= d.x + d.w + 4
                and pos.y >= d.y - 4 and pos.y <= d.y + d.h + 4 then
                local fn = self.actions and self.actions[b.id]
                if fn then
                    fn()
                end
                return true
            end
        end
    end
    if self:_seekByProgressTap(pos) then
        return true
    end
    for _, z in ipairs(self.hit_zones or {}) do
        if pos.x >= z.x1 and pos.x <= z.x2 and pos.y >= z.y1 and pos.y <= z.y2 then
            if z.fn then
                z.fn()
            end
            return true
        end
    end
    return true
end

function NowPlayingScreen:onDoubleTap(_, ges)
    return self:onTap(nil, ges)
end

function NowPlayingScreen:onHold(_, ges)
    return self:onTap(nil, ges)
end

function NowPlayingScreen:onPageFwd()
    self._last_interaction_at = (self.now_fn and self.now_fn()) or os.time()
    self:triggerAction("seek_fwd")
    return true
end

function NowPlayingScreen:onPageBack()
    self._last_interaction_at = (self.now_fn and self.now_fn()) or os.time()
    self:triggerAction("seek_back")
    return true
end

function NowPlayingScreen:onBack()
    self:close()
    return true
end

function NowPlayingScreen:close()
    if self._closed then
        return
    end
    self._closed = true
    if UIManager.unschedule then
        pcall(function() UIManager:unschedule(self._refresh_fn) end)
        if self._cover_fn then
            pcall(function() UIManager:unschedule(self._cover_fn) end)
        end
    end
    if self.ui_controller and self.ui_controller.now_playing_screen == self then
        self.ui_controller.now_playing_screen = nil
    end
    UIManager:close(self)
end

function NowPlayingScreen:onCloseWidget()
    self._closed = true
    if self._cover_widget and self._cover_widget.free then
        pcall(function() self._cover_widget:free() end)
        self._cover_widget = nil
    end
    if self._cover_fn and UIManager.unschedule then
        pcall(function() UIManager:unschedule(self._cover_fn) end)
    end
    if UIManager.unschedule then
        pcall(function() UIManager:unschedule(self._refresh_fn) end)
    end
end

return NowPlayingScreen
