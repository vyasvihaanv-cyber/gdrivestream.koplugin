-- Google Drive Stream (gdrivestream.koplugin)
-- Links Google Drive or a specific Drive folder to KOReader and streams books
-- purely in RAM (/tmp tmpfs) with zero local storage downloads.
-- Audiobooks are streamed to an external player through a RAM FIFO (see gds_audio.lua).

local Dispatcher = require("dispatcher")
local InfoMessage = require("ui/widget/infomessage")
local UIManager = require("ui/uimanager")
local WidgetContainer = require("ui/widget/container/widgetcontainer")
local logger = require("logger")
local _ = require("gettext")

local Config = require("gds_config")
local RamBuffer = require("gds_ram_buffer")
local DriveAPI = require("gds_api")
local ProgressStore = require("gds_progress")
local Browser = require("gds_browser")
local Audio = require("gds_audio")
local AudioUI = require("gds_audio_ui")
local LibraryHook = require("gds_library_hook")

local GDriveStream = WidgetContainer:extend{
    name = "gdrivestream",
    is_doc_only = false,
}

local _dispatcher_registered = false
local _startup_cleaned = false
local _exiting = false

function GDriveStream:_getPluginDir()
    if self.path and self.path ~= "" then
        return self.path
    end
    local src = (debug.getinfo(1, "S").source or ""):gsub("^@", ""):gsub("\\", "/")
    return src:match("^(.+)/main%.lua$") or ""
end

function GDriveStream:init()
    self._closed = false
    self.plugin_dir = self:_getPluginDir()
    self.config = Config:new()
    self.api = DriveAPI:new(self.config)
    self.progress = ProgressStore:new(self.config, self.api)
    -- The audio engine is a process-wide singleton: playback survives FileManager <-> Reader
    -- plugin reloads. Re-bind it to this instance's config/api/progress/plugin_dir.
    self.audio = Audio.getInstance(self.config, self.api, {
        progress = self.progress,
        plugin_dir = self.plugin_dir,
    })
    self.audio_ui = AudioUI:new{
        engine = self.audio,
        config = self.config,
        api = self.api,
        progress = self.progress,
        plugin_dir = self.plugin_dir,
    }
    self.browser = Browser:new{
        plugin = self,
        config = self.config,
        api = self.api,
        progress = self.progress,
        audio_ui = self.audio_ui,
        plugin_dir = self.plugin_dir,
    }
    self.audio_ui.on_open_phone_companion = function()
        self.browser:launchPhoneCompanion()
    end

    -- Clean up any stale RAM buffer or sleep lock from a previous unexpected crash on first launch
    if not _startup_cleaned then
        _startup_cleaned = true
        local ok_ss, AudioSleepScreen = pcall(require, "gds_sleep_screen")
        if ok_ss and AudioSleepScreen and AudioSleepScreen.recoverStaleLock then
            pcall(function() AudioSleepScreen.recoverStaleLock() end)
        end
        local current_doc = self.ui and self.ui.document and self.ui.document.file
        if not (current_doc and RamBuffer.isStreamedPath(current_doc)) then
            RamBuffer.purgeAll()
        end
    end

    LibraryHook.install(self)
    if self.ui and (self.ui.file_chooser or self.ui.name == "filemanager") then
        UIManager:nextTick(function()
            if not self._closed then
                LibraryHook.install(self)
                LibraryHook.refreshFileManager()
            end
        end)
    end

    self:onDispatcherRegisterActions()
    if self.ui and self.ui.menu then
        self.ui.menu:registerToMainMenu(self)
    end
end

function GDriveStream:onDispatcherRegisterActions()
    if _dispatcher_registered then
        return
    end
    _dispatcher_registered = true
    pcall(function()
        Dispatcher:registerAction("gdrivestream_open", {
            category = "none",
            event = "OpenGDriveStream",
            title = _("Google Drive Stream: Browse"),
            general = true,
        })
        Dispatcher:registerAction("gdrivestream_open_books", {
            category = "none",
            event = "OpenGDriveLibraryBooks",
            title = _("Google Drive Stream: Open Library Books Folder"),
            general = true,
        })
        Dispatcher:registerAction("gdrivestream_open_audiobooks", {
            category = "none",
            event = "OpenGDriveLibraryAudio",
            title = _("Google Drive Stream: Open Library Audiobooks Folder"),
            general = true,
        })
        Dispatcher:registerAction("gdrivestream_purge", {
            category = "none",
            event = "PurgeGDriveRamBuffer",
            title = _("Google Drive Stream: Purge RAM Buffer"),
            general = true,
        })
        Dispatcher:registerAction("gdrivestream_audio_toggle", {
            category = "none",
            event = "ToggleGDriveAudio",
            title = _("Google Drive Stream: Audiobook Play/Pause"),
            general = true,
        })
        Dispatcher:registerAction("gdrivestream_audio_back", {
            category = "none",
            event = "GDriveAudioSkipBack",
            title = _("Google Drive Stream: Audiobook Skip Back"),
            general = true,
        })
        Dispatcher:registerAction("gdrivestream_audio_forward", {
            category = "none",
            event = "GDriveAudioSkipForward",
            title = _("Google Drive Stream: Audiobook Skip Forward"),
            general = true,
        })
        Dispatcher:registerAction("gdrivestream_audio_now", {
            category = "none",
            event = "ShowGDriveNowPlaying",
            title = _("Google Drive Stream: Audiobook Now Playing"),
            general = true,
        })
        Dispatcher:registerAction("gdrivestream_audio_sleep", {
            category = "none",
            event = "ShowGDriveAudioSleepScreen",
            title = _("Google Drive Stream: Audiobook Sleep Screen"),
            general = true,
        })
        Dispatcher:registerAction("gdrivestream_check_updates", {
            category = "none",
            event = "CheckGDriveStreamUpdates",
            title = _("Google Drive Stream: Check for Plugin Updates"),
            general = true,
        })
        Dispatcher:registerAction("gdrivestream_reading_queue", {
            category = "none",
            event = "OpenGDriveReadingQueue",
            title = _("Google Drive Stream: Open Reading Queue"),
            general = true,
        })
        Dispatcher:registerAction("gdrivestream_cycle_sleep", {
            category = "none",
            event = "CycleGDriveSleepTimer",
            title = _("Google Drive Stream: Cycle Audiobook Sleep Timer"),
            general = true,
        })
    end)
end

function GDriveStream:_audioSkipSeconds()
    return tonumber(self.config:get("audio_skip_seconds")) or 30
end

function GDriveStream:onToggleGDriveAudio()
    if self.audio:currentTrack() then
        self.audio:togglePause()
    end
    return true
end

function GDriveStream:onGDriveAudioSkipBack()
    if self.audio:isActive() then
        self.audio:seekRelative(-self:_audioSkipSeconds())
    end
    return true
end

function GDriveStream:onGDriveAudioSkipForward()
    if self.audio:isActive() then
        self.audio:seekRelative(self:_audioSkipSeconds())
    end
    return true
end

function GDriveStream:onShowGDriveNowPlaying()
    self.audio_ui:showNowPlaying()
    return true
end

function GDriveStream:onShowGDriveAudioSleepScreen()
    self.audio_ui:showSleepScreen()
    return true
end

function GDriveStream:onOpenGDriveReadingQueue()
    if self.browser and self.browser.showReadingQueue then
        self.browser:showReadingQueue()
    end
    return true
end

function GDriveStream:onCycleGDriveSleepTimer()
    if self.audio and self.audio:currentTrack() and self.audio.cycleSleepTimer then
        local mode = self.audio:cycleSleepTimer()
        local label = (mode == "chapter") and _("End of chapter")
            or ((mode == "track") and _("End of track")
            or ((type(mode) == "number" and mode > 0) and string.format(_("%d min"), mode) or _("Off")))
        UIManager:show(InfoMessage:new{
            text = _("Audiobook sleep timer: ") .. label,
            timeout = 2,
        })
    end
    return true
end

function GDriveStream:onCheckGDriveStreamUpdates()
    self.browser:checkForUpdates()
    return true
end

function GDriveStream:onOpenGDriveStream()
    self.browser:open()
    return true
end

function GDriveStream:onOpenGDriveLibraryBooks()
    self.browser:openLibraryFolder("books")
    return true
end

function GDriveStream:onOpenGDriveLibraryAudio()
    self.browser:openLibraryFolder("audiobooks")
    return true
end

function GDriveStream:onPurgeGDriveRamBuffer()
    RamBuffer.purgeAll()
    UIManager:show(InfoMessage:new{
        text = _("Google Drive Stream RAM buffer purged.\n") .. RamBuffer.getStatusLine(self.config),
        timeout = 2,
    })
    return true
end

function GDriveStream:addToMainMenu(menu_items)
    local function latestRecentBook()
        local recents = self.config and self.config:get("recent_books")
        if type(recents) == "table" and recents[1] and recents[1].id then
            return recents[1]
        end
        return nil
    end

    menu_items.gdrive_stream = {
        text = _("Google Drive Stream"),
        sorting_hint = "tools",
        sub_item_table = {
            {
                text = _("Browse Google Drive (Stream)"),
                keep_menu_open = false,
                callback = function()
                    self.browser:open()
                end,
            },
            {
                text_func = function()
                    local b = latestRecentBook()
                    if b then
                        local pct = self.progress and self.progress:getPercentFinished(b.id) or b.percent_finished
                        local name = tostring(b.name or _("Book"))
                        if #name > 28 then
                            name = name:sub(1, 26) .. "…"
                        end
                        if pct and pct > 0 then
                            return string.format(_("Continue Reading: %s (%d%%)"), name, math.floor(pct * 100 + 0.5))
                        end
                        return _("Continue Reading: ") .. name
                    end
                    return _("Continue Reading (None yet)")
                end,
                enabled_func = function()
                    return self.config:isConfigured() and latestRecentBook() ~= nil
                end,
                keep_menu_open = false,
                callback = function()
                    local b = latestRecentBook()
                    if b then
                        self.browser:streamAndOpen(b)
                    end
                end,
            },
            {
                text = _("Search Google Drive"),
                keep_menu_open = false,
                enabled_func = function()
                    return self.config:isConfigured()
                end,
                separator = true,
                callback = function()
                    self.browser:promptSearch()
                end,
            },
            {
                text = _("Library Tab Folders (Books & Audio)…"),
                keep_menu_open = false,
                callback = function()
                    self.browser:showLibraryFoldersMenu()
                end,
            },
            {
                text = _("Recently Streamed Books"),
                keep_menu_open = false,
                callback = function()
                    self.browser:showRecentBooks()
                end,
            },
            {
                text = _("Reading Queue…"),
                keep_menu_open = false,
                callback = function()
                    self.browser:showReadingQueue()
                end,
            },
            {
                text = _("Audiobook: Now Playing"),
                keep_menu_open = false,
                enabled_func = function()
                    return self.audio:currentTrack() ~= nil
                end,
                callback = function()
                    self.audio_ui:showNowPlaying()
                end,
            },
            {
                text = _("Audiobook: Recently Played"),
                keep_menu_open = false,
                separator = true,
                callback = function()
                    self.audio_ui:showRecent()
                end,
            },
            {
                text = _("Phone Player & Sync (Wi-Fi + QR)…"),
                keep_menu_open = false,
                callback = function()
                    self.browser:launchPhoneCompanion()
                end,
            },
            {
                text = _("Link Phone & Google Drive (Wi-Fi + QR)"),
                keep_menu_open = false,
                callback = function()
                    self.browser:launchWebSetup({ auto_show_qr = true })
                end,
            },
            {
                text = _("Sync Offline Books & Audio Progress"),
                keep_menu_open = false,
                enabled_func = function()
                    return self.config:hasAnyConfiguredProfile()
                end,
                separator = true,
                callback = function()
                    self.browser:syncOfflineProgressNow()
                end,
            },
            {
                text = _("Audiobook Settings…"),
                keep_menu_open = false,
                callback = function()
                    self.audio_ui:showSettings()
                end,
            },
            {
                text = _("Bluetooth Audio Controls…"),
                keep_menu_open = false,
                enabled_func = function()
                    return self.audio_ui ~= nil
                end,
                callback = function()
                    self.audio_ui:showBluetoothMenu()
                end,
            },
            {
                text = _("Drive Profiles / Accounts…"),
                keep_menu_open = false,
                callback = function()
                    self.browser:showProfilesMenu()
                end,
            },
            {
                text = _("Setup & Settings…"),
                keep_menu_open = false,
                callback = function()
                    self.browser:showSetupMenu()
                end,
            },
            {
                text = _("Run Self-Diagnostics (Tier 1)…"),
                keep_menu_open = false,
                separator = true,
                callback = function()
                    self.browser:showDiagnosticsDialog()
                end,
            },
            {
                text_func = function()
                    local ver = (self.browser and self.browser:getUpdater():getInstalledVersion()) or ""
                    if ver ~= "" then
                        return string.format(_("Check for Plugin Updates (v%s)…"), ver)
                    end
                    return _("Check for Plugin Updates…")
                end,
                keep_menu_open = false,
                callback = function()
                    self.browser:checkForUpdates()
                end,
            },
            {
                text_func = function()
                    return _("Purge RAM Buffer Now (") .. RamBuffer.getStatusLine(self.config) .. ")"
                end,
                keep_menu_open = false,
                callback = function()
                    self:onPurgeGDriveRamBuffer()
                end,
            },
        },
    }
end

--- Capture reading progress when settings flush during an active streamed or tracked downloaded book.
function GDriveStream:onFlushSettings()
    local doc_file = self.ui and self.ui.document and self.ui.document.file
    if not doc_file then
        return
    end
    if RamBuffer.isStreamedPath(doc_file) then
        local session = RamBuffer.getActiveSession()
        local file_id = (session and session.ram_path == doc_file and session.file_id)
            or RamBuffer.extractFileIdFromPath(doc_file)
        local file_name = (session and session.ram_path == doc_file and session.file_name) or ""
        if file_id then
            self.progress:captureOnClose(file_id, doc_file, file_name)
        end
        return
    end
    local dl_rec = self.config and self.config.getDownloadedBook and self.config:getDownloadedBook(doc_file)
    if dl_rec and dl_rec.file_id then
        local orig_api = self.progress.api
        if dl_rec.profile_id and dl_rec.profile_id ~= "" and self.browser then
            self.progress.api = self.browser:getApiForProfile(dl_rec.profile_id)
        end
        self.progress:captureOnClose(dl_rec.file_id, doc_file, dl_rec.file_name)
        self.progress.api = orig_api
    end
end

--- Automatically capture progress & purge RAM (for streamed books) or sync & optionally auto-delete (for tracked downloads).
function GDriveStream:onCloseDocument()
    local doc_file = self.ui and self.ui.document and self.ui.document.file
    if not doc_file then
        return
    end

    if not RamBuffer.isStreamedPath(doc_file) then
        local dl_rec = self.config and self.config.getDownloadedBook and self.config:getDownloadedBook(doc_file)
        if dl_rec and dl_rec.file_id then
            local orig_api = self.progress.api
            if dl_rec.profile_id and dl_rec.profile_id ~= "" and self.browser then
                self.progress.api = self.browser:getApiForProfile(dl_rec.profile_id)
            end
            local pct = self.progress:captureOnClose(dl_rec.file_id, doc_file, dl_rec.file_name, { update_index = true })
            self.progress.api = orig_api

            if self.config:get("auto_delete_finished_books") == true and pct and pct >= 0.98 then
                local progress = self.progress
                local cfg = self.config
                UIManager:nextTick(function()
                    os.remove(doc_file)
                    progress:purgeEphemeralSidecar(doc_file)
                    cfg:untrackDownloadedBook(doc_file)
                    LibraryHook.refreshFileManager()
                    logger.info("GDriveStream: Auto-deleted finished downloaded book:", doc_file)
                end)
            end
        end
        return
    end

    local session = RamBuffer.getActiveSession()
    local file_id = (session and session.ram_path == doc_file and session.file_id)
        or RamBuffer.extractFileIdFromPath(doc_file)
    local file_name = (session and session.ram_path == doc_file and session.file_name) or ""

    if file_id then
        self.progress:captureOnClose(file_id, doc_file, file_name, { update_index = true })
    end

    local should_reopen = self.config:get("reopen_browser_on_close") == true
    local progress = self.progress
    local browser = self.browser

    -- Purge on nextTick right after crengine/MuPDF closes its file descriptor cleanly
    UIManager:nextTick(function()
        progress:purgeEphemeralSidecar(doc_file)
        RamBuffer.purgeSession(doc_file)
        logger.info("GDriveStream: Auto-purged streamed book from RAM on close:", doc_file)

        if should_reopen and not _exiting then
            -- Only reopen Drive Browser if no replacement streamed book is active
            local ok_reader, ReaderUI = pcall(require, "apps/reader/readerui")
            local reader_open = ok_reader and ReaderUI and ReaderUI.instance ~= nil
            if not reader_open and RamBuffer.getActiveSession() == nil then
                browser:open()
            end
        end
    end)
end

--- Optionally purge RAM buffer on device sleep if user enabled paranoid purge_on_suspend.
function GDriveStream:onSuspend()
    -- Wi-Fi drops while asleep, so streaming cannot continue: stop the player, keep the position.
    if self.audio and self.audio:isActive() then
        self.audio:stop(true)
    end
    if self.browser and self.browser.phone_companion then
        self.browser.phone_companion:stop()
    end
    if self.api and self.api.closeConnections then
        self.api:closeConnections()
    end
    if self.browser and self.browser.closeProfileConnections then
        self.browser:closeProfileConnections()
    end
    if self.config and self.config:get("purge_on_suspend") then
        self:onFlushSettings()
        RamBuffer.purgeAll()
    end
end

--- Always wipe RAM buffer on KOReader exit.
function GDriveStream:onExit()
    _exiting = true
    local ok_ss, AudioSleepScreen = pcall(require, "gds_sleep_screen")
    if ok_ss and AudioSleepScreen and AudioSleepScreen.active_instance then
        pcall(function() AudioSleepScreen.active_instance:unlock() end)
    end
    if self.audio then
        self.audio:stop(true)
    end
    if self.browser and self.browser.phone_companion then
        self.browser.phone_companion:stop()
    end
    if self.api and self.api.closeConnections then
        self.api:closeConnections()
    end
    if self.browser and self.browser.closeProfileConnections then
        self.browser:closeProfileConnections()
    end
    self:onFlushSettings()
    if self.browser then
        self.browser:close()
    end
    RamBuffer.purgeAll()
end

function GDriveStream:onCloseWidget()
    self._closed = true
    if self.browser and self.browser.web_setup then
        self.browser.web_setup:stop()
    end
    if self.browser and self.browser.phone_companion then
        self.browser.phone_companion:stop()
    end
end

return GDriveStream
