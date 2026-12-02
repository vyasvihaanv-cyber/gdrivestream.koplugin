-- Google Drive Stream (gdrivestream.koplugin)
-- Links Google Drive or a specific Drive folder to KOReader and streams books
-- purely in RAM (/tmp tmpfs) with zero local storage downloads.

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
    self.plugin_dir = self:_getPluginDir()
    self.config = Config:new()
    self.api = DriveAPI:new(self.config)
    self.progress = ProgressStore:new(self.config, self.api)
    self.browser = Browser:new{
        plugin = self,
        config = self.config,
        api = self.api,
        progress = self.progress,
        plugin_dir = self.plugin_dir,
    }

    -- Clean up any stale RAM buffer from a previous unexpected crash on first launch
    if not _startup_cleaned then
        _startup_cleaned = true
        local current_doc = self.ui and self.ui.document and self.ui.document.file
        if not (current_doc and RamBuffer.isStreamedPath(current_doc)) then
            RamBuffer.purgeAll()
        end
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
        Dispatcher:registerAction("gdrivestream_purge", {
            category = "none",
            event = "PurgeGDriveRamBuffer",
            title = _("Google Drive Stream: Purge RAM Buffer"),
            general = true,
        })
    end)
end

function GDriveStream:onOpenGDriveStream()
    self.browser:open()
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
                text = _("Recently Streamed Books"),
                keep_menu_open = false,
                callback = function()
                    self.browser:showRecentBooks()
                end,
            },
            {
                text = _("Search Google Drive"),
                keep_menu_open = false,
                enabled_func = function()
                    return self.config:isConfigured()
                end,
                callback = function()
                    self.browser:promptSearch()
                end,
            },
            {
                text = _("Connect via Phone / PC Browser (Wi-Fi + QR)"),
                keep_menu_open = false,
                callback = function()
                    self.browser:launchWebSetup()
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

--- Capture reading progress when settings flush during an active streamed book.
function GDriveStream:onFlushSettings()
    local doc_file = self.ui and self.ui.document and self.ui.document.file
    if doc_file and RamBuffer.isStreamedPath(doc_file) then
        local session = RamBuffer.getActiveSession()
        local file_id = (session and session.ram_path == doc_file and session.file_id)
            or RamBuffer.extractFileIdFromPath(doc_file)
        local file_name = (session and session.ram_path == doc_file and session.file_name) or ""
        if file_id then
            self.progress:captureOnClose(file_id, doc_file, file_name)
        end
    end
end

--- Automatically capture progress and purge the RAM file the instant a streamed book closes.
function GDriveStream:onCloseDocument()
    local doc_file = self.ui and self.ui.document and self.ui.document.file
    if not doc_file or not RamBuffer.isStreamedPath(doc_file) then
        return
    end

    local session = RamBuffer.getActiveSession()
    local file_id = (session and session.ram_path == doc_file and session.file_id)
        or RamBuffer.extractFileIdFromPath(doc_file)
    local file_name = (session and session.ram_path == doc_file and session.file_name) or ""

    if file_id then
        self.progress:captureOnClose(file_id, doc_file, file_name)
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
    if self.config and self.config:get("purge_on_suspend") then
        self:onFlushSettings()
        RamBuffer.purgeAll()
    end
end

--- Always wipe RAM buffer on KOReader exit.
function GDriveStream:onExit()
    _exiting = true
    self:onFlushSettings()
    if self.browser then
        self.browser:close()
    end
    RamBuffer.purgeAll()
end

function GDriveStream:onCloseWidget()
    if self.browser and self.browser.web_setup then
        self.browser.web_setup:stop()
    end
end

return GDriveStream
