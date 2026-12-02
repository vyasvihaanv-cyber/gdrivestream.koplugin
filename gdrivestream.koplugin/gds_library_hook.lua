-- KOReader Library Tab (FileChooser / FileManager) integration
-- for Google Drive Stream (gdrivestream.koplugin).
-- Injects virtual Google Drive Books and Audiobooks folders directly inside
-- KOReader's File Browser home directory alongside local folders (e.g. Kindle's
-- Amazon store /mnt/us/documents), with zero local storage downloads or writes.

local logger = require("logger")
local _ = require("gettext")

local Config = require("gds_config")

local LibraryHook = {}

local _active_plugin = nil
local _fm_plugin = nil
local _hook_opts = {}

local function getBD()
    local ok, BD = pcall(require, "ui/bidi")
    return ok and BD or nil
end

local function getDevice()
    if _hook_opts.device ~= nil then
        return _hook_opts.device
    end
    local ok, Device = pcall(require, "device")
    return ok and Device or nil
end

local function getReaderSettings()
    if _hook_opts.reader_settings ~= nil then
        return _hook_opts.reader_settings
    end
    return _G.G_reader_settings
end

local function getRealpathFn()
    if _hook_opts.realpath_fn ~= nil then
        return _hook_opts.realpath_fn
    end
    local ok, ffiUtil = pcall(require, "ffi/util")
    if ok and ffiUtil and ffiUtil.realpath then
        return ffiUtil.realpath
    end
    return nil
end

function LibraryHook.normalizePath(p)
    if type(p) ~= "string" then
        return ""
    end
    local trimmed = Config.trim(p)
    if trimmed == "" then
        return ""
    end
    if trimmed ~= "/" then
        trimmed = trimmed:gsub("/+$", "")
        if trimmed == "" then
            trimmed = "/"
        end
    end
    return trimmed
end

function LibraryHook.pathsMatch(a, b, realpath_fn)
    local na = LibraryHook.normalizePath(a)
    local nb = LibraryHook.normalizePath(b)
    if na == "" or nb == "" then
        return false
    end
    if na == nb then
        return true
    end
    if realpath_fn then
        local ok_a, ra = pcall(realpath_fn, na)
        local ok_b, rb = pcall(realpath_fn, nb)
        if ok_a and ok_b and type(ra) == "string" and type(rb) == "string" and ra ~= "" and rb ~= "" then
            return LibraryHook.normalizePath(ra) == LibraryHook.normalizePath(rb)
        end
    end
    return false
end

--- Resolve the local KOReader Library folder where Drive folders should appear.
function LibraryHook.getTargetDir(config, reader_settings, device)
    local mount = config and Config.trim(config:get("library_mount_dir") or "") or ""
    if mount ~= "" then
        return LibraryHook.normalizePath(mount)
    end
    local rs = reader_settings or getReaderSettings()
    if rs and rs.readSetting then
        local ok, hd = pcall(function() return rs:readSetting("home_dir") end)
        if ok and type(hd) == "string" and Config.trim(hd) ~= "" then
            return LibraryHook.normalizePath(hd)
        end
    end
    local dev = device or getDevice()
    if dev and type(dev.home_dir) == "string" and Config.trim(dev.home_dir) ~= "" then
        return LibraryHook.normalizePath(dev.home_dir)
    end
    return ""
end

--- Build virtual FileChooser directory entries for configured Books & Audiobooks folders.
function LibraryHook.buildVirtualFolders(config)
    if not config or not config:isConfigured() then
        return {}
    end
    if config:get("library_show_folders") == false then
        return {}
    end

    local BD = getBD()
    local bidi_dir = BD and BD.directory or nil
    local now = os.time()
    local out = {}

    local books = config:getLibraryFolder("books")
    if books then
        table.insert(out, {
            text = books.name .. "/",
            path = "gdrivestream://books/" .. books.id,
            attr = {
                mode = "directory",
                modification = now,
                size = 0,
            },
            bidi_wrap_func = bidi_dir,
            mandatory = _("Drive · Books"),
            _gds_library_kind = "books",
            _gds_folder_id = books.id,
            _gds_folder_name = books.name,
        })
    end

    local audio = config:getLibraryFolder("audiobooks")
    if audio then
        table.insert(out, {
            text = audio.name .. "/",
            path = "gdrivestream://audiobooks/" .. audio.id,
            attr = {
                mode = "directory",
                modification = now,
                size = 0,
            },
            bidi_wrap_func = bidi_dir,
            mandatory = _("Drive · Audio"),
            _gds_library_kind = "audiobooks",
            _gds_folder_id = audio.id,
            _gds_folder_name = audio.name,
        })
    end

    return out
end

function LibraryHook._getLivePlugin()
    if _fm_plugin and not _fm_plugin._closed and _fm_plugin.ui and _fm_plugin.ui.file_chooser then
        return _fm_plugin
    end
    if _active_plugin and not _active_plugin._closed then
        return _active_plugin
    end
    return _active_plugin or _fm_plugin
end

function LibraryHook.install(plugin, opts)
    opts = opts or {}
    if opts.device ~= nil or opts.reader_settings ~= nil or opts.realpath_fn ~= nil then
        _hook_opts = opts
    end
    if plugin then
        _active_plugin = plugin
        if plugin.ui and (plugin.ui.file_chooser or plugin.ui.name == "filemanager") then
            _fm_plugin = plugin
        end
    end

    local FileChooser = opts.file_chooser_class
    if not FileChooser then
        local ok, fc = pcall(require, "ui/widget/filechooser")
        if not ok or type(fc) ~= "table" then
            return false
        end
        FileChooser = fc
    end

    if FileChooser._gds_library_hooked then
        return true
    end
    FileChooser._gds_library_hooked = true

    local orig_genItemTable = FileChooser.genItemTable
    local orig_onMenuSelect = FileChooser.onMenuSelect
    local orig_onMenuHold = FileChooser.onMenuHold

    function FileChooser:genItemTable(dirs, files, path)
        local live = LibraryHook._getLivePlugin()
        if live and live.config and self.is_fm and not self.show_current_dir_for_hold and type(path) == "string" and type(dirs) == "table" then
            local target = LibraryHook.getTargetDir(live.config)
            if target ~= "" and LibraryHook.pathsMatch(path, target, getRealpathFn()) then
                local virtuals = LibraryHook.buildVirtualFolders(live.config)
                if #virtuals > 0 then
                    -- Remove any stale injected rows in case a caller reuses dirs
                    for i = #dirs, 1, -1 do
                        if type(dirs[i]) == "table" and dirs[i]._gds_library_kind then
                            table.remove(dirs, i)
                        end
                    end
                    for _, v in ipairs(virtuals) do
                        table.insert(dirs, v)
                    end
                end
            end
        end
        return orig_genItemTable(self, dirs, files, path)
    end

    function FileChooser:onMenuSelect(item)
        if type(item) == "table" and item._gds_library_kind then
            local live = LibraryHook._getLivePlugin()
            if live and live.browser and live.browser.openLibraryFolder then
                live.browser:openLibraryFolder(item._gds_library_kind)
                return true
            end
        end
        return orig_onMenuSelect(self, item)
    end

    function FileChooser:onMenuHold(item)
        if type(item) == "table" and item._gds_library_kind then
            local live = LibraryHook._getLivePlugin()
            if live and live.browser and live.browser.showLibraryEntryDialog then
                live.browser:showLibraryEntryDialog(item)
                return true
            end
        end
        if orig_onMenuHold then
            return orig_onMenuHold(self, item)
        end
        return true
    end

    logger.dbg("GDriveStream: Installed Library tab FileChooser hook")
    return true
end

function LibraryHook.getCurrentFileManagerPath()
    local fm = package.loaded["apps/filemanager/filemanager"]
    if not fm then
        local ok, loaded = pcall(require, "apps/filemanager/filemanager")
        if ok then
            fm = loaded
        end
    end
    if fm and fm.instance and fm.instance.file_chooser and fm.instance.file_chooser.path then
        return LibraryHook.normalizePath(fm.instance.file_chooser.path)
    end
    return nil
end

function LibraryHook.refreshFileManager()
    local fm = package.loaded["apps/filemanager/filemanager"]
    if not fm then
        local ok, loaded = pcall(require, "apps/filemanager/filemanager")
        if ok then
            fm = loaded
        end
    end
    if fm and fm.instance and fm.instance.file_chooser and fm.instance.file_chooser.refreshPath then
        pcall(function()
            fm.instance.file_chooser:refreshPath()
        end)
        return true
    end
    return false
end

return LibraryHook
