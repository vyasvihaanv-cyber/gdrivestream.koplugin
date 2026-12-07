-- Audiobook UI (Now Playing dialog, resume prompts, track list, audio settings)
-- for Google Drive Stream (gdrivestream.koplugin). Playback logic lives in gds_audio.lua.

local ButtonDialog = require("ui/widget/buttondialog")
local ConfirmBox = require("ui/widget/confirmbox")
local Device = require("device")
local InfoMessage = require("ui/widget/infomessage")
local InputDialog = require("ui/widget/inputdialog")
local Menu = require("ui/widget/menu")
local GdsNetwork = require("gds_network")
local UIManager = require("ui/uimanager")
local _ = require("gettext")

local Screen = Device.screen

local Audio = require("gds_audio")
local AudioSleepScreen = require("gds_sleep_screen")
local KinAMP = require("gds_kinamp")
local RamBuffer = require("gds_ram_buffer")

local function getNowPlayingScreenClass()
    return require("gds_now_playing")
end

local function getBluetoothMod()
    local ok, mod = pcall(require, "gds_bluetooth")
    return ok and mod or nil
end

local AudioUI = {}

function AudioUI:new(opts)
    local o = {
        engine = opts.engine,
        config = opts.config,
        api = opts.api,
        progress = opts.progress,
        plugin_dir = opts.plugin_dir,
        bt_opts = opts.bt_opts,
        dialog = nil,
        now_playing_screen = nil,
        track_menu = nil,
    }
    setmetatable(o, self)
    self.__index = self
    o:attach()
    return o
end

--- (Re)bind to the newest config/api objects and route engine messages to the screen.
function AudioUI:attach(config, api, progress)
    if config then
        self.config = config
    end
    if api then
        self.api = api
    end
    if progress then
        self.progress = progress
    end
    self.engine.config = self.config
    self.engine.api = self.api
    if self.progress then
        self.engine.progress = self.progress
    end
    if self.plugin_dir and self.plugin_dir ~= "" then
        self.engine.plugin_dir = self.plugin_dir
        KinAMP.setPluginDir(self.plugin_dir)
    end
    self.engine.notify = function(kind, msg)
        UIManager:nextTick(function()
            if kind == "error" then
                UIManager:show(InfoMessage:new{
                    text = _("Audiobook stopped:\n") .. tostring(msg),
                })
            elseif kind == "finished" then
                UIManager:show(InfoMessage:new{
                    text = _("Audiobook finished:\n") .. tostring(msg or ""),
                    timeout = 4,
                })
            else
                UIManager:show(InfoMessage:new{ text = tostring(msg), timeout = 4 })
            end
        end)
    end
end

function AudioUI:_runOnline(fn)
    GdsNetwork.runWhenOnline(fn)
end

function AudioUI:_closeDialog()
    if self.dialog then
        local d = self.dialog
        self.dialog = nil
        UIManager:close(d)
    end
    if self.now_playing_screen then
        local np = self.now_playing_screen
        self.now_playing_screen = nil
        if np.close then
            np:close()
        else
            UIManager:close(np)
        end
    end
end

--- Buffer a few seconds and start playback; then show the Full-Screen Now Playing page.
function AudioUI:_begin(tracks, index, popts)
    self:_runOnline(function()
        local msg = InfoMessage:new{
            text = _("Buffering audiobook (streamed to RAM, nothing is saved)…\n\n")
                .. tostring(popts.title or tracks[index].name),
        }
        UIManager:show(msg)
        UIManager:nextTick(function()
            local ok, err = self.engine:play(tracks, index, popts)
            UIManager:close(msg)
            if not ok then
                local err_s = tostring(err or "")
                if self.plugin_dir and self.plugin_dir ~= "" and err_s:find("Install Built-in Audio Engine", 1, true) then
                    UIManager:show(ConfirmBox:new{
                        text = err_s .. "\n\n" .. _("Download and install the built-in audio engine directly into Google Drive Stream now?"),
                        ok_text = _("Install Engine (~4 MB)"),
                        cancel_text = _("Cancel"),
                        ok_callback = function()
                            self:installBuiltinAudioEngine(function()
                                self:_begin(tracks, index, popts)
                            end)
                        end,
                    })
                else
                    UIManager:show(InfoMessage:new{
                        text = _("Could not start audiobook:\n") .. err_s,
                    })
                end
                return
            end
            self:showNowPlaying()
        end)
    end)
end

local function findTrackIndex(tracks, rec)
    if rec.track_id then
        for i, t in ipairs(tracks) do
            if t.id == rec.track_id then
                return i
            end
        end
    end
    return math.min(math.max(tonumber(rec.track_index) or 1, 1), #tracks)
end

--- Ask "Resume / Start over" when a saved position exists (checking Drive cloud sync too), then play.
function AudioUI:_playWithResume(tracks, start_index, popts, explicit_track)
    local rec = self.config:getAudioProgress(popts.key)
    if self.progress and self.progress.fetchAudioProgress
        and self.config:get("sync_progress_to_drive")
        and GdsNetwork.isOnline() then
        local fetched = self.progress:fetchAudioProgress(popts.key, rec)
        if fetched then
            rec = fetched
        end
    end
    local can_resume = rec and (rec.pos_seconds or 0) > 5
    if explicit_track and rec and rec.track_id ~= tracks[start_index].id then
        can_resume = false
    end
    if not can_resume then
        self:_begin(tracks, start_index, popts)
        return
    end
    local ridx = findTrackIndex(tracks, rec)
    local dlg
    dlg = ButtonDialog:new{
        title = string.format(_("Resume \"%s\"?\n\nTrack %d/%d: %s\nat %s"),
            popts.title or tracks[ridx].name, ridx, #tracks,
            tracks[ridx].name or "?", Audio.formatTime(rec.pos_seconds)),
        buttons = {
            {
                {
                    text = _("Resume"),
                    callback = function()
                        UIManager:close(dlg)
                        local p = {}
                        for k, v in pairs(popts) do
                            p[k] = v
                        end
                        p.start_seconds = rec.pos_seconds
                        p.rewind = tonumber(self.config:get("audio_rewind_seconds")) or 10
                        p.speed = tonumber(rec.speed)
                        self:_begin(tracks, ridx, p)
                    end,
                },
            },
            {
                {
                    text = _("Start from the beginning"),
                    callback = function()
                        UIManager:close(dlg)
                        self.config:clearAudioProgress(popts.key)
                        self:_begin(tracks, start_index, popts)
                    end,
                },
            },
            {
                {
                    text = _("Cancel"),
                    callback = function()
                        UIManager:close(dlg)
                    end,
                },
            },
        },
    }
    UIManager:show(dlg)
end

--- Play every audio file of a Drive folder as one audiobook playlist.
-- `start_item` (optional) is the specific track the user tapped.
-- `prefetched_tracks` (optional) avoids a redundant Drive listing call when coming from Browser.
function AudioUI:startFolder(folder_id, folder_name, start_item, prefetched_tracks)
    local function startWithTracks(tracks)
        if #tracks == 0 then
            UIManager:show(InfoMessage:new{ text = _("No audio files in this folder.") })
            return
        end
        local idx = 1
        if start_item then
            for i, t in ipairs(tracks) do
                if t.id == start_item.id then
                    idx = i
                    break
                end
            end
        end
        self:_playWithResume(tracks, idx, {
            key = folder_id,
            kind = "folder",
            folder_id = folder_id,
            title = folder_name,
        }, start_item ~= nil)
    end

    if type(prefetched_tracks) == "table" and #prefetched_tracks > 0 then
        startWithTracks(prefetched_tracks)
        return
    end

    self:_runOnline(function()
        local loading = InfoMessage:new{ text = _("Reading audiobook folder…") }
        UIManager:show(loading)
        UIManager:nextTick(function()
            local tracks, err = self.api:listAudioTracks(folder_id)
            UIManager:close(loading)
            if not tracks then
                UIManager:show(InfoMessage:new{ text = _("Failed to list folder:\n") .. tostring(err) })
                return
            end
            startWithTracks(tracks)
        end)
    end)
end

--- Play a single audio file (used from search results / recents).
function AudioUI:startSingle(item)
    self:_playWithResume({ item }, 1, {
        key = item.id,
        kind = "file",
        title = item.name,
    }, false)
end

--- Return { label, mandatory } for the active or most-recent audiobook, or nil.
function AudioUI:getResumeSummary()
    local eng = self.engine
    if eng and eng:currentTrack() then
        local st = eng:getStatus()
        local label = tostring(st.title or st.track_name or "Audiobook")
        local pos = Audio.formatTime(st.pos_seconds or 0)
        return {
            label = label,
            mandatory = (st.state == "playing" and _("Playing") or _("Resume")) .. " · " .. pos,
        }
    end
    local recents = self.config and self.config.listRecentAudio and self.config:listRecentAudio() or {}
    local first = recents[1]
    if first and first.rec then
        local rec = first.rec
        return {
            label = tostring(rec.title or rec.track_name or "Audiobook"),
            mandatory = _("Resume") .. " · " .. Audio.formatTime(rec.pos_seconds or 0),
        }
    end
    return nil
end

--- Immediately open/resume the active track or the most recent audiobook.
function AudioUI:resumeLast()
    local eng = self.engine
    if eng and eng:currentTrack() then
        if eng.state ~= "playing" and eng.state ~= "buffering" then
            eng:resume()
        end
        return self:showNowPlaying()
    end
    if self.progress and self.progress.pullAudioIndex
        and self.config and self.config:get("sync_progress_to_drive")
        and GdsNetwork.isOnline() then
        pcall(function() self.progress:pullAudioIndex() end)
    end
    local recents = self.config and self.config.listRecentAudio and self.config:listRecentAudio() or {}
    local first = recents[1]
    if not (first and first.rec) then
        UIManager:show(InfoMessage:new{ text = _("No recent audiobook to resume."), timeout = 2 })
        return nil
    end
    local rec = first.rec
    if rec.kind == "folder" and rec.folder_id then
        self:startFolder(rec.folder_id, rec.title)
        return true
    elseif rec.track_id and self.api and self.api.getFileMetadata then
        self:_runOnline(function()
            local item, err = self.api:getFileMetadata(rec.track_id)
            if not item then
                UIManager:show(InfoMessage:new{ text = _("Failed to load file:\n") .. tostring(err) })
                return
            end
            item.is_audio = true
            self:startSingle(item)
        end)
        return true
    end
    return nil
end

function AudioUI:showRecent()
    if self.progress and self.progress.pullAudioIndex
        and self.config and self.config:get("sync_progress_to_drive")
        and GdsNetwork.isOnline() then
        pcall(function() self.progress:pullAudioIndex() end)
    end
    local recents = self.config:listRecentAudio()
    if #recents == 0 then
        UIManager:show(InfoMessage:new{
            text = _("No audiobooks played yet.\nTap an audio file or choose \"Play folder as audiobook\"."),
        })
        return
    end
    local items = {}
    for _i, r in ipairs(recents) do
        local rec = r.rec
        local detail = {}
        if (rec.track_count or 1) > 1 then
            table.insert(detail, string.format("%d/%d", rec.track_index or 1, rec.track_count))
        end
        table.insert(detail, Audio.formatTime(rec.pos_seconds or 0))
        if tonumber(rec.duration_seconds) and rec.duration_seconds > 0 then
            local pct = math.floor((rec.pos_seconds or 0) / rec.duration_seconds * 100 + 0.5)
            table.insert(detail, string.format("%d%%", math.min(100, pct)))
        end
        if math.abs((tonumber(rec.speed) or 1) - 1) > 0.01 then
            table.insert(detail, string.format("%.2g×", rec.speed))
        end
        if rec.device and rec.device ~= "" then
            table.insert(detail, tostring(rec.device))
        end
        local ago = Audio.formatRelativeTime(rec.updated_at or rec.updated)
        if ago ~= "" then
            table.insert(detail, ago)
        end
        local bm_count = 0
        if self.config.getAudioBookmarks then
            bm_count = #(self.config:getAudioBookmarks(r.key) or {})
        end
        if bm_count > 0 then
            table.insert(detail, string.format("★ %d", bm_count))
        end
        table.insert(items, {
            text = "" .. tostring(rec.title or rec.track_name or "Audiobook"),
            mandatory = table.concat(detail, " · "),
            _key = r.key,
            _rec = rec,
        })
    end
    local menu
    menu = Menu:new{
        title = _("Recently Played Audiobooks"),
        subtitle = _("Tap to resume · Hold to remove from history"),
        item_table = items,
        is_borderless = true,
        is_popout = false,
        width = Screen:getWidth(),
        height = Screen:getHeight(),
        onMenuHold = function(_, row)
            if not (row and row._rec) then
                return
            end
            UIManager:close(menu)
            local rec = row._rec
            UIManager:show(ConfirmBox:new{
                text = string.format(
                    _("Remove \"%s\" from listening history?\nThe saved position is deleted on this device."),
                    tostring(rec.title or rec.track_name or "Audiobook")
                ),
                ok_text = _("Remove"),
                ok_callback = function()
                    self.config:clearAudioProgress(row._key)
                    UIManager:show(InfoMessage:new{ text = _("Removed from history."), timeout = 2 })
                end,
            })
        end,
        onMenuSelect = function(_menu, row)
            if not (row and row._rec) then
                return
            end
            UIManager:close(menu)
            local rec = row._rec
            if rec.kind == "folder" and rec.folder_id then
                self:startFolder(rec.folder_id, rec.title)
            elseif rec.track_id then
                self:_runOnline(function()
                    local item, err = self.api:getFileMetadata(rec.track_id)
                    if not item then
                        UIManager:show(InfoMessage:new{ text = _("Failed to load file:\n") .. tostring(err) })
                        return
                    end
                    item.is_audio = true
                    self:startSingle(item)
                end)
            end
        end,
    }
    UIManager:show(menu)
end

---------------------------------------------------------------------------
-- Now Playing
---------------------------------------------------------------------------

local STATE_LABEL = {
    buffering = "Buffering",
    playing = "Playing",
    paused = "Paused",
    error = "! Stopped (error)",
    finished = "+ Finished",
    idle = "Stopped",
}

function AudioUI:_statusText()
    local st = self.engine:getStatus()
    local lines = {}
    table.insert(lines, (STATE_LABEL[st.state] or st.state) .. (st.player_name and (" · " .. st.player_name) or ""))
    if st.title and st.title ~= st.track_name then
        table.insert(lines, tostring(st.title))
    end
    if st.track_name then
        local prefix = st.track_count > 1 and string.format("[%d/%d] ", st.track_index, st.track_count) or ""
        table.insert(lines, prefix .. st.track_name)
    end
    local t = Audio.formatTime(st.pos_seconds)
    if st.total_seconds then
        t = t .. " / " .. Audio.formatTime(st.total_seconds)
    end
    if st.vol_ok then
        local v = st.volume and string.format("  ·  Vol %d%%", st.volume) or ""
        table.insert(lines, t .. v)
    else
        table.insert(lines, t .. string.format("  ·  %.2g×", st.speed or 1))
    end
    table.insert(lines, string.format(_("RAM buffer: %s  (no disk writes)"), RamBuffer.formatBytes(st.buffer_bytes or 0)))
    if st.sleep_at then
        table.insert(lines, string.format(_("Sleep in %d min"), math.max(1, math.ceil((st.sleep_at - os.time()) / 60))))
    end
    if st.notice then
        table.insert(lines, st.notice)
    end
    if st.error then
        table.insert(lines, st.error)
    end
    return table.concat(lines, "\n")
end

function AudioUI:_act(fn)
    local ok, err = fn()
    if ok == nil and err then
        UIManager:show(InfoMessage:new{ text = tostring(err), timeout = 4 })
    end
    self:showNowPlaying()
end

function AudioUI:_closePopupDialog()
    if self.dialog then
        local d = self.dialog
        self.dialog = nil
        UIManager:close(d)
    end
end

function AudioUI:showNowPlaying()
    self:_closePopupDialog()
    local engine = self.engine
    if not engine:currentTrack() then
        self:_closeDialog()
        UIManager:show(InfoMessage:new{ text = _("Nothing is playing.") })
        return nil
    end
    if self.now_playing_screen and not self.now_playing_screen._closed then
        self.now_playing_screen:refreshView()
        return self.now_playing_screen
    end
    local ok_np, np_or_err = pcall(function()
        local NowPlayingScreen = getNowPlayingScreenClass()
        return NowPlayingScreen:new{
            engine = engine,
            ui_controller = self,
            config = self.config,
            bt_opts = self.bt_opts or engine.bt_opts,
        }
    end)
    if ok_np and np_or_err then
        self.now_playing_screen = np_or_err
        UIManager:show(np_or_err)
        return np_or_err
    end

    -- Defensive fallback if an older/custom KOReader build rejects any full-screen widget API
    local playing = (engine.state == "playing" or engine.state == "buffering")
    local dlg = ButtonDialog:new{
        title = _("Now Playing") .. "\n\n" .. self:_statusText(),
        buttons = {
            {
                {
                    text = playing and _("Pause") or _("Play"),
                    callback = function()
                        self:_act(function()
                            if playing then return engine:pause() end
                            return engine:resume()
                        end)
                    end,
                },
                {
                    text = _("Sleep Screen"),
                    callback = function()
                        self:_closePopupDialog()
                        self:showSleepScreen()
                    end,
                },
                {
                    text = _("Stop"),
                    callback = function()
                        self:stopAndForget()
                    end,
                },
            },
        },
    }
    self.dialog = dlg
    UIManager:show(dlg)
    return dlg
end

function AudioUI:stopAndForget()
    self:_closeDialog()
    self.engine:stop(true)
    RamBuffer.purgeAll()
    UIManager:show(InfoMessage:new{
        text = _("Playback stopped. Position saved; nothing was stored on the device."),
        timeout = 3,
    })
end

function AudioUI:showBluetoothMenu()
    local Bluetooth = getBluetoothMod()
    if not Bluetooth then
        UIManager:show(InfoMessage:new{ text = _("Bluetooth helper unavailable.") })
        return nil
    end
    return Bluetooth.showMenu(self.config, {
        on_change = function()
            if self.now_playing_screen and not self.now_playing_screen._closed then
                self.now_playing_screen:refreshView()
            end
        end,
    })
end

function AudioUI:installBuiltinAudioEngine(on_done)
    if not self.plugin_dir or self.plugin_dir == "" then
        UIManager:show(InfoMessage:new{
            text = _("Cannot detect plugin directory for built-in audio engine installation."),
        })
        return false
    end
    self:_runOnline(function()
        local msg = InfoMessage:new{
            text = _("Downloading & installing built-in audio engine into Google Drive Stream…"),
        }
        UIManager:show(msg)
        UIManager:nextTick(function()
            local res, err = KinAMP.installBuiltinEngine(self.plugin_dir, {
                config = self.config,
                api = self.api,
            })
            UIManager:close(msg)
            if not res then
                UIManager:show(InfoMessage:new{
                    text = _("Audio engine installation failed:\n") .. tostring(err),
                })
                return
            end
            UIManager:show(InfoMessage:new{
                text = string.format(_("Built-in audio engine installed inside:\n%s\n\nReady to stream audiobooks!"), tostring(res.dir)),
                timeout = 3,
            })
            if on_done then
                on_done(res)
            end
        end)
    end)
    return true
end

function AudioUI:showSleepScreen(opts)
    opts = opts or {}
    if not self.engine:currentTrack() then
        UIManager:show(InfoMessage:new{ text = _("Nothing is playing.") })
        return nil
    end
    self:_closeDialog()
    if self.sleep_screen and not self.sleep_screen.unlocked then
        self.sleep_screen:unlock()
    end
    local ss
    ss = AudioSleepScreen:new{
        engine = self.engine,
        power_device = opts.power_device,
        now_fn = opts.now_fn,
        plugin_dir = opts.plugin_dir or self.plugin_dir,
        reader_settings = opts.reader_settings,
        on_unlock = function()
            if self.sleep_screen == ss then
                self.sleep_screen = nil
            end
            if self.now_playing_screen and self.now_playing_screen.now_fn then
                self.now_playing_screen._last_interaction_at = self.now_playing_screen.now_fn()
            end
            if opts.reopen_player ~= false and self.engine:currentTrack() then
                self:showNowPlaying()
            end
        end,
    }
    self.sleep_screen = ss
    UIManager:show(ss)
    return ss
end

function AudioUI:showVolumeMenu()
    self:_closePopupDialog()
    local engine = self.engine
    local cur = engine:getVolume() or 100
    local ok_sl, Slider = pcall(require, "gds_volume_slider")
    if ok_sl and Slider then
        local ok_new, dlg = pcall(function()
            return Slider:new{
                title = _("KinAMP Volume"),
                value = cur,
                on_change = function(pct)
                    local ok, err = engine:setVolume(pct)
                    if ok == nil and err then
                        UIManager:show(InfoMessage:new{ text = tostring(err), timeout = 4 })
                    end
                    local np = self.now_playing_screen
                    if np and not np._closed and np.refreshView then
                        pcall(function() np:refreshView() end)
                    end
                end,
            }
        end)
        if ok_new and dlg then
            self.dialog = dlg
            UIManager:show(dlg)
            return
        end
    end
    local presets = {}
    for _i, pct in ipairs({ 25, 50, 75, 90, 100 }) do
        table.insert(presets, {
            text = tostring(pct) .. "%",
            callback = function()
                self:_act(function() return engine:setVolume(pct) end)
            end,
        })
    end
    local dlg
    dlg = ButtonDialog:new{
        title = string.format(_("KinAMP Volume (%d%%)"), cur),
        buttons = {
            {
                {
                    text = "-10%",
                    callback = function()
                        self:_act(function() return engine:setVolume(math.max(0, cur - 10)) end)
                    end,
                },
                {
                    text = "+10%",
                    callback = function()
                        self:_act(function() return engine:setVolume(math.min(100, cur + 10)) end)
                    end,
                },
            },
            presets,
        },
    }
    self.dialog = dlg
    UIManager:show(dlg)
end

function AudioUI:showSpeedMenu()
    self:_closePopupDialog()
    local engine = self.engine
    local cur = math.floor((tonumber(engine.speed) or 1.0) * 100 + 0.5)
    if cur < 50 then cur = 50 elseif cur > 200 then cur = 200 end
    local ok_sl, VolumeSlider = pcall(require, "gds_volume_slider")
    if ok_sl and VolumeSlider then
        local title = engine:playerSupportsSpeed() and _("Playback speed")
            or _("Playback speed (player may ignore)")
        local slider = VolumeSlider:new{
            title = title,
            value = cur,
            min_value = 50,
            max_value = 200,
            unit = "×",
            steps = { -25, -5, 5, 25 },
            format_fn = function(v)
                return string.format("%.2f×", v / 100)
            end,
            step_label_fn = function(d)
                return string.format("%+.2f", d / 100)
            end,
            extra_buttons = {
                { text = "0.75×", callback = function(s) s:_setValue(75, true) end },
                { text = "1.00×", callback = function(s) s:_setValue(100, true) end },
                { text = "1.50×", callback = function(s) s:_setValue(150, true) end },
            },
            on_change = function(val)
                local sp = math.floor(val + 0.5) / 100
                local ok, err = engine:setSpeed(sp)
                if not ok and err then
                    UIManager:show(InfoMessage:new{ text = tostring(err), timeout = 3 })
                end
                self:_refreshNowPlaying()
            end,
        }
        self.dialog = slider
        UIManager:show(slider)
        return
    end
    local row1, row2 = {}, {}
    for i, sp in ipairs({ 0.75, 1.0, 1.25, 1.5, 1.75, 2.0 }) do
        local btn = {
            text = string.format("%.2g×", sp),
            callback = function()
                self:_act(function() return engine:setSpeed(sp) end)
            end,
        }
        table.insert(i <= 3 and row1 or row2, btn)
    end
    local dlg
    dlg = ButtonDialog:new{
        title = engine:playerSupportsSpeed() and _("Playback speed")
            or _("Playback speed\n(the detected player may ignore speed changes)"),
        buttons = { row1, row2 },
    }
    self.dialog = dlg
    UIManager:show(dlg)
end

function AudioUI:_refreshNowPlaying()
    local np = self.now_playing_screen
    if np and not np._closed and np.refreshView then
        pcall(function() np:refreshView() end)
    end
end

function AudioUI:showSleepMenu()
    self:_closePopupDialog()
    local engine = self.engine
    local ok_sl, Slider = pcall(require, "gds_volume_slider")
    if ok_sl and Slider then
        local st = engine:getStatus()
        local cur = 0
        if st.sleep_at then
            cur = math.max(1, math.ceil((st.sleep_at - os.time()) / 60))
        end
        local ok_new, dlg = pcall(function()
            return Slider:new{
                title = _("Sleep timer"),
                unit = _(" min"),
                value = cur,
                max_value = 180,
                steps = { -15, -5, 5, 15 },
                extra_buttons = {
                    { text = _("Off"), callback = function(sl) sl:_setValue(0, true) end },
                    { text = _("End of track"), callback = function(sl)
                        engine:setSleepTimer("track")
                        sl:onClose()
                        self:_refreshNowPlaying()
                    end },
                    { text = _("End of chapter"), callback = function(sl)
                        engine:setSleepTimer("chapter")
                        sl:onClose()
                        self:_refreshNowPlaying()
                    end },
                },
                on_change = function(minutes)
                    engine:setSleepTimer(minutes)
                    self:_refreshNowPlaying()
                end,
            }
        end)
        if ok_new and dlg then
            self.dialog = dlg
            UIManager:show(dlg)
            return
        end
    end
    local row = {}
    for _i, m in ipairs({ 15, 30, 45, 60, 90 }) do
        table.insert(row, {
            text = m .. " min",
            callback = function()
                engine:setSleepTimer(m)
                self:showNowPlaying()
            end,
        })
    end
    local dlg
    dlg = ButtonDialog:new{
        title = _("Sleep timer (pauses playback)"),
        buttons = {
            row,
            {
                {
                    text = _("End of track"),
                    callback = function()
                        engine:setSleepTimer("track")
                        self:showNowPlaying()
                    end,
                },
                {
                    text = _("End of chapter"),
                    callback = function()
                        engine:setSleepTimer("chapter")
                        self:showNowPlaying()
                    end,
                },
                {
                    text = _("Off"),
                    callback = function()
                        engine:setSleepTimer(0)
                        self:showNowPlaying()
                    end,
                },
            },
        },
    }
    self.dialog = dlg
    UIManager:show(dlg)
end

local function fmtClock(sec)
    sec = math.max(0, math.floor(tonumber(sec) or 0))
    local h = math.floor(sec / 3600)
    local m = math.floor((sec % 3600) / 60)
    local s = sec % 60
    if h > 0 then
        return string.format("%d:%02d:%02d", h, m, s)
    end
    return string.format("%d:%02d", m, s)
end
AudioUI.fmtClock = fmtClock

function AudioUI.formatBookmarksMarkdown(title, tracks, bookmarks)
    local out = {
        "# " .. tostring(title or "Audiobook") .. " — Bookmarks",
        "",
    }
    local multi = type(tracks) == "table" and #tracks > 1
    for _i, bm in ipairs(bookmarks or {}) do
        local loc = fmtClock(bm.pos_seconds or 0)
        if multi and bm.track_index then
            loc = string.format("Track %d · %s", tonumber(bm.track_index) or 1, loc)
        end
        local name = (bm.name and bm.name ~= "") and bm.name or tostring(bm.track_name or "Bookmark")
        out[#out + 1] = string.format("- **%s** — %s", loc, name)
    end
    out[#out + 1] = ""
    return table.concat(out, "\n")
end

function AudioUI:_getBookmarkExportDir()
    local custom = self.config and self.config.get and tostring(self.config:get("download_dir") or "") or ""
    custom = custom:gsub("^%s+", ""):gsub("%s+$", ""):gsub("/+$", "")
    if custom ~= "" then
        return custom
    end
    local ok_ds, DataStorage = pcall(require, "datastorage")
    if ok_ds and DataStorage and DataStorage.getDataDir then
        local d = DataStorage:getDataDir()
        if d and d ~= "" then
            return tostring(d):gsub("/+$", "")
        end
    end
    return "/mnt/us"
end

function AudioUI:exportBookmarksMarkdown()
    local engine = self.engine
    local list = engine and engine:getBookmarks() or {}
    if #list == 0 then
        return nil, _("No bookmarks to export.")
    end
    local title = (engine and engine.title and engine.title ~= "") and engine.title or "Audiobook"
    local md = AudioUI.formatBookmarksMarkdown(title, engine and engine.tracks, list)
    local dir = self:_getBookmarkExportDir()
    local safe_name = RamBuffer.sanitizeFilename(title .. " - Bookmarks", "md")
    local path = dir .. "/" .. safe_name
    local fh, err = io.open(path, "w")
    if not fh then
        return nil, err or _("Could not write export file.")
    end
    fh:write(md)
    fh:close()
    return path
end

--- Bookmarks list: first row adds one at the current position; tap jumps; hold for options.
function AudioUI:showBookmarks()
    self:_closePopupDialog()
    local engine = self.engine
    if not engine:currentTrack() then
        UIManager:show(InfoMessage:new{ text = _("Nothing is playing.") })
        return
    end
    local function promptNote(idx, current)
        local dlg
        dlg = InputDialog:new{
            title = _("Bookmark note"),
            input = current or "",
            description = _("Optional note (leave empty to clear)."),
            buttons = {
                {
                    { text = _("Cancel"), id = "close", callback = function() UIManager:close(dlg) end },
                    { text = _("Save"), is_enter_default = true, callback = function()
                        local note = dlg:getInputText()
                        UIManager:close(dlg)
                        local ok, err = engine:updateBookmarkNote(idx, note)
                        UIManager:show(InfoMessage:new{
                            text = ok and _("Bookmark note saved.") or tostring(err),
                            timeout = 2,
                        })
                    end },
                },
            },
        }
        UIManager:show(dlg)
    end
    local items = {
        { text = _("+ Add bookmark at current position"), _add = true },
    }
    local list = engine:getBookmarks()
    if #list > 0 then
        table.insert(items, {
            text = _("Export bookmarks (.md)"),
            mandatory = tostring(#list),
            _export = true,
        })
    end
    for i = #list, 1, -1 do
        local bm = list[i]
        local label = bm.name or string.format("%s %s", fmtClock(bm.pos_seconds), tostring(bm.track_name or ""))
        table.insert(items, {
            text = label,
            mandatory = (#engine.tracks > 1 and ("#" .. tostring(bm.track_index) .. "  ") or "") .. fmtClock(bm.pos_seconds),
            _bm = bm,
            _idx = i,
        })
    end
    local menu
    menu = Menu:new{
        title = _("Bookmarks"),
        subtitle = _("Tap to jump · Hold for options"),
        item_table = items,
        is_borderless = true,
        is_popout = false,
        width = Screen:getWidth(),
        height = Screen:getHeight(),
        onMenuSelect = function(_menu, row)
            if not row then return end
            UIManager:close(menu)
            if row._add then
                local bm, err = engine:addBookmark()
                if not bm then
                    UIManager:show(InfoMessage:new{ text = tostring(err), timeout = 2 })
                    return
                end
                promptNote(#engine:getBookmarks(), nil)
            elseif row._export then
                local path, err = self:exportBookmarksMarkdown()
                UIManager:show(InfoMessage:new{
                    text = path and string.format(_("Exported bookmarks to:\n%s"), path) or tostring(err),
                    timeout = 4,
                })
            elseif row._bm then
                self:_act(function() return engine:jumpToBookmark(row._bm) end)
            end
        end,
        onMenuHold = function(_menu, row)
            if not (row and row._idx) then return true end
            UIManager:close(menu)
            local bm, idx = row._bm, row._idx
            local dlg
            dlg = ButtonDialog:new{
                title = string.format("%s · %s", tostring(bm.name or _("Bookmark")), fmtClock(bm.pos_seconds)),
                buttons = {
                    {
                        { text = _("Jump"), callback = function()
                            UIManager:close(dlg)
                            self:_act(function() return engine:jumpToBookmark(bm) end)
                        end },
                        { text = _("Edit note"), callback = function()
                            UIManager:close(dlg)
                            promptNote(idx, bm.name)
                        end },
                    },
                    {
                        { text = _("Delete"), callback = function()
                            UIManager:close(dlg)
                            self.config:removeAudioBookmark(engine.key, idx)
                            UIManager:show(InfoMessage:new{ text = _("Bookmark deleted."), timeout = 2 })
                        end },
                    },
                },
            }
            UIManager:show(dlg)
            return true
        end,
    }
    UIManager:show(menu)
end

--- Chapter list for the current track (reads ID3 CHAP / MP4 chpl tags on first use).
function AudioUI:showChapters()
    self:_closePopupDialog()
    local engine = self.engine
    if not engine:currentTrack() then
        UIManager:show(InfoMessage:new{ text = _("Nothing is playing.") })
        return
    end
    local function show()
        local chapters = engine:getChapters()
        if #chapters == 0 then
            UIManager:show(InfoMessage:new{
                text = _("No chapters found in this file."),
                timeout = 3,
            })
            return
        end
        local cur = engine:currentChapterIndex()
        local items = {}
        for i, ch in ipairs(chapters) do
            local title = (ch.title and ch.title ~= "") and ch.title or string.format(_("Chapter %d"), i)
            table.insert(items, {
                text = (i == cur and "> " or "") .. string.format("%d. %s", i, title),
                mandatory = AudioUI.fmtClock(ch.start),
                _start = ch.start,
            })
        end
        local menu
        menu = Menu:new{
            title = _("Chapters"),
            item_table = items,
            is_borderless = true,
            is_popout = false,
            width = Screen:getWidth(),
            height = Screen:getHeight(),
            onMenuSelect = function(_menu, row)
                if row and row._start then
                    UIManager:close(menu)
                    self:_act(function() return engine:seekTo(row._start) end)
                end
            end,
        }
        UIManager:show(menu)
    end
    local track = engine:currentTrack()
    if track.meta then
        show()
        return
    end
    local msg = InfoMessage:new{ text = _("Reading chapters…") }
    UIManager:show(msg)
    UIManager:nextTick(function()
        pcall(function() engine:loadTrackMeta(track) end)
        UIManager:close(msg)
        show()
    end)
end

function AudioUI:showTrackList()
    local engine = self.engine
    if #engine.tracks <= 1 then
        return self:showChapters()
    end
    local items = {
        { text = _("Chapters of current track…"), _chapters = true },
    }
    for i, t in ipairs(engine.tracks) do
        local parts = {}
        if t.size and t.size > 0 then
            table.insert(parts, RamBuffer.formatBytes(t.size))
        end
        if self.config and self.config.isAudioFinished and self.config:isAudioFinished(t.id) then
            table.insert(parts, _("Done +"))
        end
        table.insert(items, {
            text = (i == engine.index and "> " or "") .. string.format("%d. %s", i, t.name),
            mandatory = table.concat(parts, " · "),
            _index = i,
        })
    end
    local menu
    menu = Menu:new{
        title = _("Tracks"),
        item_table = items,
        is_borderless = true,
        is_popout = false,
        width = Screen:getWidth(),
        height = Screen:getHeight(),
        onMenuSelect = function(_menu, row)
            if row and row._chapters then
                UIManager:close(menu)
                self:showChapters()
            elseif row and row._index then
                UIManager:close(menu)
                self:_act(function() return engine:jumpToTrack(row._index) end)
            end
        end,
        onMenuHold = function(_menu, row)
            if not (row and row._index) then return true end
            UIManager:close(menu)
            local index = row._index
            local track = engine.tracks[index]
            local dlg
            dlg = ButtonDialog:new{
                title = string.format("Track %d: %s", index, track and track.name or "?"),
                buttons = {
                    {
                        { text = _("Play"), callback = function()
                            UIManager:close(dlg)
                            self:_act(function() return engine:jumpToTrack(index) end)
                        end },
                    },
                    {
                        { text = _("Move up"), enabled = index > 1, callback = function()
                            UIManager:close(dlg)
                            engine:moveTrack(index, index - 1)
                            self:showTrackList()
                        end },
                        { text = _("Move down"), enabled = index < #engine.tracks, callback = function()
                            UIManager:close(dlg)
                            engine:moveTrack(index, index + 1)
                            self:showTrackList()
                        end },
                    },
                },
            }
            UIManager:show(dlg)
            return true
        end,
    }
    UIManager:show(menu)
end

---------------------------------------------------------------------------
-- Audio settings & diagnostics
---------------------------------------------------------------------------

function AudioUI:showAudioCheck()
    local lines = {}
    local base, is_ram, fs = RamBuffer.getBaseDir(self.config:get("strict_ram_only") ~= false)
    table.insert(lines, base and string.format(_("RAM dir: %s (%s%s)"), base, fs or "?", is_ram and ", RAM-backed" or "")
        or _("RAM dir: none (strict RAM-only blocks audio)"))
    local k_ok, k_where, k_dir, k_extra = KinAMP.isAvailable()
    local k_running = KinAMP.isRunning()
    local k_desc
    if k_ok then
        k_desc = (k_where == "running" and _("running")) or k_where
        if type(k_extra) == "table" and k_extra.mode == "oneshot" then
            k_desc = k_desc .. _(" (v2)")
        end
        if k_running and k_where ~= "running" then
            k_desc = k_desc .. _(" (running)")
        end
    else
        local diag = type(k_extra) == "table" and k_extra or nil
        if diag and diag.plugin_only_dir then
            k_desc = string.format(_("plugin UI only at %s (no KinAMP-minimal binary; unzip full kinamp.zip so KinAMP/ is at /mnt/us/KinAMP)"), diag.plugin_only_dir)
        elseif diag and diag.gui_only_dir then
            k_desc = string.format(_("GUI only at %s (no KinAMP-minimal; install KinAMP 3.0+)"), diag.gui_only_dir)
        else
            k_desc = _("not found (checked /mnt/us/KinAMP, koreader/kinamp, extensions/KinAMP, plugins/kinamp.koplugin)")
        end
    end
    table.insert(lines, "KinAMP: " .. k_desc)

    local any = k_ok
    for _i, p in ipairs(Audio.PLAYERS) do
        local path = Audio.defaultWhich(p.bin)
        if path then
            any = true
        end
        table.insert(lines, string.format("%s: %s", p.name, path or _("not found")))
    end
    local custom = (self.config:get("audio_player_cmd") or "")
    if custom ~= "" then
        local sp, sp_err = Audio.selectPlayer(custom, "mp3")
        table.insert(lines, _("Player setting: ") .. custom .. (sp and (" -> " .. sp.name) or (" (" .. (sp_err or "invalid") .. ")")))
    elseif not any then
        table.insert(lines, _("\nNote: kinamp.koplugin alone only has the UI — you also need the KinAMP/ folder (KinAMP-minimal) from kinamp.zip at /mnt/us/KinAMP (or /mnt/us/koreader/kinamp)."))
    end
    table.insert(lines, _("\nKindle audio is Bluetooth-only. KinAMP streams MP3/OGG/FLAC/WAV/AAC via loopback HTTP with zero disk writes (LARK has no daemon, so KOReader uses KinAMP)."))
    UIManager:show(InfoMessage:new{ text = table.concat(lines, "\n") })
end

function AudioUI:promptPlayerCmd()
    local dlg
    dlg = InputDialog:new{
        title = _("Audio player override"),
        description = _("Leave empty to auto-detect (KinAMP first).\nType 'kinamp', a KinAMP folder path (e.g. /mnt/us/KinAMP), or a custom stdin command ({ext} {speed} {ss})."),
        input = self.config:get("audio_player_cmd") or "",
        buttons = {
            {
                {
                    text = _("Cancel"),
                    callback = function()
                        UIManager:close(dlg)
                    end,
                },
                {
                    text = _("Save"),
                    is_enter_default = true,
                    callback = function()
                        local text = dlg:getInputText()
                        UIManager:close(dlg)
                        self.config:set("audio_player_cmd", (text or ""):gsub("^%s+", ""):gsub("%s+$", ""))
                        self:showSettings()
                    end,
                },
            },
        },
    }
    UIManager:show(dlg)
    dlg:onShowKeyboard()
end

local function cycle(list, current)
    for i, v in ipairs(list) do
        if v == current then
            return list[i % #list + 1]
        end
    end
    return list[1]
end

function AudioUI:showSettings()
    self:_closePopupDialog()
    local cfg = self.config
    local dlg
    local custom = cfg:get("audio_player_cmd") or ""
    dlg = ButtonDialog:new{
        title = _("Audiobook Settings"),
        buttons = {
            {
                {
                    text = _("Check player & RAM"),
                    callback = function()
                        UIManager:close(dlg)
                        self:showAudioCheck()
                    end,
                },
                {
                    text = _("Bluetooth…"),
                    callback = function()
                        UIManager:close(dlg)
                        self:showBluetoothMenu()
                    end,
                },
            },
            {
                {
                    text = _("Install Built-in Audio Engine…"),
                    enabled = self.plugin_dir ~= nil and self.plugin_dir ~= "",
                    callback = function()
                        UIManager:close(dlg)
                        self:installBuiltinAudioEngine()
                    end,
                },
            },
            {
                {
                    text = custom ~= "" and (_("Player: ") .. custom) or _("Player: auto-detect"),
                    callback = function()
                        UIManager:close(dlg)
                        self:promptPlayerCmd()
                    end,
                },
            },
            {
                {
                    text = string.format(_("RAM read-ahead: %d KB"), tonumber(cfg:get("audio_buffer_kb")) or 2048),
                    callback = function()
                        UIManager:close(dlg)
                        cfg:set("audio_buffer_kb", cycle({ 512, 1024, 2048, 4096, 8192 }, tonumber(cfg:get("audio_buffer_kb"))))
                        self:showSettings()
                    end,
                },
                {
                    text = string.format(_("Next-track prefetch: %s"),
                        (tonumber(cfg:get("audio_prefetch_kb")) or 0) > 0
                            and (tostring(tonumber(cfg:get("audio_prefetch_kb"))) .. " KB")
                            or _("Off")),
                    callback = function()
                        UIManager:close(dlg)
                        cfg:set("audio_prefetch_kb", cycle({ 0, 512, 1024, 2048, 4096 }, tonumber(cfg:get("audio_prefetch_kb"))))
                        self:showSettings()
                    end,
                },
            },
            {
                {
                    text = string.format(_("Skip step: %d s"), tonumber(cfg:get("audio_skip_seconds")) or 30),
                    callback = function()
                        UIManager:close(dlg)
                        cfg:set("audio_skip_seconds", cycle({ 10, 15, 30, 45, 60 }, tonumber(cfg:get("audio_skip_seconds"))))
                        self:showSettings()
                    end,
                },
                {
                    text = string.format(_("Resume rewind: %d s"), tonumber(cfg:get("audio_rewind_seconds")) or 10),
                    callback = function()
                        UIManager:close(dlg)
                        cfg:set("audio_rewind_seconds", cycle({ 0, 5, 10, 20, 30 }, tonumber(cfg:get("audio_rewind_seconds"))))
                        self:showSettings()
                    end,
                },
            },
            {
                {
                    text = _("Smart rewind: ") .. (cfg:get("audio_smart_rewind") ~= false and _("ON") or _("OFF")),
                    callback = function()
                        UIManager:close(dlg)
                        cfg:set("audio_smart_rewind", cfg:get("audio_smart_rewind") == false)
                        self:showSettings()
                    end,
                },
                {
                    text = string.format(_("Auto sleep: %s"),
                        (tonumber(cfg:get("audio_auto_sleep_seconds")) or 0) > 0
                            and (tostring(tonumber(cfg:get("audio_auto_sleep_seconds"))) .. "s")
                            or _("Off")),
                    callback = function()
                        UIManager:close(dlg)
                        cfg:set("audio_auto_sleep_seconds", cycle({ 0, 30, 60, 120, 300 }, tonumber(cfg:get("audio_auto_sleep_seconds"))))
                        self:showSettings()
                    end,
                },
            },
            {
                {
                    text = _("BT disconnect pause: ") .. (cfg:get("audio_bt_autopause") ~= false and _("ON") or _("OFF")),
                    callback = function()
                        UIManager:close(dlg)
                        cfg:set("audio_bt_autopause", cfg:get("audio_bt_autopause") == false)
                        self:showSettings()
                    end,
                },
                {
                    text = string.format(_("Fallback bitrate: %d kbps"), tonumber(cfg:get("audio_bitrate_kbps")) or 64),
                    callback = function()
                        UIManager:close(dlg)
                        cfg:set("audio_bitrate_kbps", cycle({ 32, 48, 64, 96, 128, 192 }, tonumber(cfg:get("audio_bitrate_kbps"))))
                        self:showSettings()
                    end,
                },
            },
            {
                {
                    text = _("Phone Player & Sync (Wi-Fi + QR)…"),
                    callback = function()
                        UIManager:close(dlg)
                        if self.on_open_phone_companion then
                            self.on_open_phone_companion()
                        else
                            local pc = require("gds_phone_companion"):new{
                                config = self.config,
                                api = self.api,
                                progress = self.progress,
                                audio = self.engine,
                                plugin_dir = self.plugin_dir,
                            }
                            self.phone_companion = pc
                            pc:start()
                        end
                    end,
                },
            },
        },
    }
    self.dialog = dlg
    UIManager:show(dlg)
end

return AudioUI
