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

local _bd_cached
local function getBD()
    if _bd_cached == nil then
        local ok, BD = pcall(require, "ui/bidi")
        _bd_cached = ok and BD or false
    end
    return _bd_cached ~= false and _bd_cached or nil
end

local _dev_cached
local function getDevice()
    if _hook_opts.device ~= nil then
        return _hook_opts.device
    end
    if _dev_cached == nil then
        local ok, Device = pcall(require, "device")
        _dev_cached = ok and Device or false
    end
    return _dev_cached ~= false and _dev_cached or nil
end

local function getReaderSettings()
    if _hook_opts.reader_settings ~= nil then
        return _hook_opts.reader_settings
    end
    return _G.G_reader_settings
end

local _realpath_cached
local function getRealpathFn()
    if _hook_opts.realpath_fn ~= nil then
        return _hook_opts.realpath_fn
    end
    if _realpath_cached == nil then
        local ok, ffiUtil = pcall(require, "ffi/util")
        _realpath_cached = (ok and ffiUtil and ffiUtil.realpath) and ffiUtil.realpath or false
    end
    return _realpath_cached ~= false and _realpath_cached or nil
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
    if dev and dev.isKindle and dev:isKindle() then
        return "/mnt/us"
    end
    return ""
end

--- Build virtual FileChooser directory entries for Books & Audiobooks folders.
function LibraryHook.buildVirtualFolders(config)
    local has_cfg = config and ((config.hasAnyConfiguredProfile and config:hasAnyConfiguredProfile()) or config:isConfigured())
    if not has_cfg then
        return {}
    end
    if config:get("library_show_folders") == false then
        return {}
    end

    local BD = getBD()
    local bidi_dir = BD and BD.directory or nil
    local now = os.time()
    local out = {}
    local active_pid = config.getActiveProfileId and config:getActiveProfileId() or ""

    local function providerShort(prof_id)
        local pid = (prof_id and prof_id ~= "") and prof_id or active_pid
        local prov_name = "Google Drive"
        if config.getProfile and pid ~= "" then
            local p = config:getProfile(pid)
            if p and p.provider and config.getProviderDisplayName then
                prov_name = config:getProviderDisplayName(p.provider)
            end
        elseif config.getProviderDisplayName then
            prov_name = config:getProviderDisplayName()
        end
        return (prov_name == "Google Drive") and "Drive" or prov_name
    end

    local function formatMandatory(suffix, prof_id)
        local base_label = providerShort(prof_id) .. " · " .. suffix
        if prof_id and prof_id ~= "" and prof_id ~= active_pid and config.getProfile then
            local p = config:getProfile(prof_id)
            if p and p.name and p.name ~= "" then
                return base_label .. " (" .. p.name .. ")"
            end
        end
        return base_label
    end

    local active_prov_name = config.getProviderDisplayName and config:getProviderDisplayName() or "Google Drive"
    local active_short = (active_prov_name == "Google Drive") and "Drive" or active_prov_name

    if not config:get("library_books_hidden") then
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
                mandatory = formatMandatory(_("Books"), books.profile_id),
                _gds_library_kind = "books",
                _gds_folder_id = books.id,
                _gds_folder_name = books.name,
                _gds_profile_id = books.profile_id or "",
            })
        else
            table.insert(out, {
                text = active_prov_name .. " Books/",
                path = "gdrivestream://books/pick",
                attr = {
                    mode = "directory",
                    modification = now,
                    size = 0,
                },
                bidi_wrap_func = bidi_dir,
                mandatory = active_short .. " · " .. _("Tap to pick"),
                _gds_library_kind = "books",
                _gds_folder_id = "",
                _gds_folder_name = active_prov_name .. " Books",
                _gds_profile_id = "",
            })
        end
    end

    if not config:get("library_audio_hidden") then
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
                mandatory = formatMandatory(_("Audio"), audio.profile_id),
                _gds_library_kind = "audiobooks",
                _gds_folder_id = audio.id,
                _gds_folder_name = audio.name,
                _gds_profile_id = audio.profile_id or "",
            })
        else
            table.insert(out, {
                text = active_prov_name .. " Audiobooks/",
                path = "gdrivestream://audiobooks/pick",
                attr = {
                    mode = "directory",
                    modification = now,
                    size = 0,
                },
                bidi_wrap_func = bidi_dir,
                mandatory = active_short .. " · " .. _("Tap to pick"),
                _gds_library_kind = "audiobooks",
                _gds_folder_id = "",
                _gds_folder_name = active_prov_name .. " Audiobooks",
                _gds_profile_id = "",
            })
        end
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

function LibraryHook._injectIntoDirs(fc_self, dirs, path)
    local live = LibraryHook._getLivePlugin()
    if not (live and live.config and fc_self and fc_self.is_fm and not fc_self.show_current_dir_for_hold and type(path) == "string" and type(dirs) == "table") then
        return false
    end
    local target = LibraryHook.getTargetDir(live.config)
    if target == "" or not LibraryHook.pathsMatch(path, target, getRealpathFn()) then
        return false
    end
    local virtuals = LibraryHook.buildVirtualFolders(live.config)
    if #virtuals == 0 then
        return false
    end
    -- Remove any stale injected rows in case a caller reuses dirs or both getList & genItemTable run
    for i = #dirs, 1, -1 do
        if type(dirs[i]) == "table" and dirs[i]._gds_library_kind then
            table.remove(dirs, i)
        end
    end
    for _, v in ipairs(virtuals) do
        table.insert(dirs, v)
    end
    return true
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

    local orig_getList = FileChooser.getList
    local orig_genItemTable = FileChooser.genItemTable
    local orig_onMenuSelect = FileChooser.onMenuSelect
    local orig_onMenuHold = FileChooser.onMenuHold
    local orig_onFileHold = FileChooser.onFileHold

    if orig_getList then
        function FileChooser:getList(path, collate, ...)
            local dirs, files = orig_getList(self, path, collate, ...)
            if collate ~= nil and type(dirs) == "table" then
                LibraryHook._injectIntoDirs(self, dirs, path)
            end
            return dirs, files
        end
    end

    function FileChooser:genItemTable(dirs, files, path)
        LibraryHook._injectIntoDirs(self, dirs, path)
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

    if orig_onFileHold then
        function FileChooser:onFileHold(item, ...)
            if type(item) == "table" and item._gds_library_kind then
                local live = LibraryHook._getLivePlugin()
                if live and live.browser and live.browser.showLibraryEntryDialog then
                    live.browser:showLibraryEntryDialog(item)
                    return true
                end
            end
            return orig_onFileHold(self, item, ...)
        end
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
