-- Native KOReader UI browser, streaming controller, and settings dialogs
-- for Google Drive Stream (gdrivestream.koplugin).

local ButtonDialog = require("ui/widget/buttondialog")
local ConfirmBox = require("ui/widget/confirmbox")
local DataStorage = require("datastorage")
local Device = require("device")
local InfoMessage = require("ui/widget/infomessage")
local InputDialog = require("ui/widget/inputdialog")
local Menu = require("ui/widget/menu")
local MultiInputDialog = require("ui/widget/multiinputdialog")
local GdsNetwork = require("gds_network")
local UIManager = require("ui/uimanager")
local lfs = require("libs/libkoreader-lfs")
local logger = require("logger")
local _ = require("gettext")

local Screen = Device.screen

local Config = require("gds_config")
local DriveAPI = require("gds_api")
local LibraryHook = require("gds_library_hook")
local RamBuffer = require("gds_ram_buffer")
local ok_theme, GdsTheme = pcall(require, "gds_theme")
if not ok_theme then GdsTheme = nil end
local ok_diag, Diagnostics = pcall(require, "gds_diagnostics")
if not ok_diag then Diagnostics = nil end

local Browser = {}

local FOLDER_CACHE_TTL = 300 -- seconds (in RAM only; cleared on Refresh or Settings change)
local FOLDER_CACHE_MAX_ENTRIES = 12 -- cap cached folder listings in RAM

function Browser:new(opts)
    local o = {
        plugin = opts.plugin,
        config = opts.config,
        api = opts.api,
        progress = opts.progress,
        audio_ui = opts.audio_ui,
        updater = opts.updater,
        plugin_dir = opts.plugin_dir,
        menu = nil,
        picker_menu = nil,
        web_setup = nil,
        stack = {}, -- breadcrumb stack of { id, name }
        current_items = {},
        next_page_token = nil,
        search_mode = false,
        search_query = nil,
        type_filter = "all", -- "all" | "books" | "audiobooks" | "downloaded"
        library_mode = nil, -- nil | "books" | "audiobooks"
        active_profile_id = nil,
        _profile_apis = {},
        folder_cache = {},
    }
    setmetatable(o, self)
    self.__index = self
    return o
end

function Browser:getApiForProfile(profile_id)
    local pid = Config.trim(profile_id or "")
    local active_pid = self.config and self.config.getActiveProfileId and self.config:getActiveProfileId() or ""
    if pid == "" or pid == active_pid then
        return self.api
    end
    if self._profile_apis[pid] then
        return self._profile_apis[pid]
    end
    local view = self.config and self.config.viewForProfile and self.config:viewForProfile(pid) or self.config
    local api = DriveAPI:new(view, {
        http_request = self.api and self.api.http_request or nil,
        api_base = self.api and self.api.api_base or nil,
        upload_base = self.api and self.api.upload_base or nil,
        token_url = self.api and self.api.token_url or nil,
    })
    self._profile_apis[pid] = api
    return api
end

function Browser:getEffectiveApi()
    if self.active_profile_id and self.active_profile_id ~= "" then
        return self:getApiForProfile(self.active_profile_id)
    end
    return self.api
end

function Browser:isBookDownloaded(item)
    if not DriveAPI.isDownloadableBook(item) then
        return false
    end
    if self.config and self.config.findDownloadedPathByFileId then
        local tracked = self.config:findDownloadedPathByFileId(item.id)
        if tracked and lfs.attributes(tracked, "mode") == "file" then
            return true, tracked
        end
    end
    if self.getDownloadFilePath then
        local p = self:getDownloadFilePath(item)
        if p and lfs.attributes(p, "mode") == "file" then
            return true, p
        end
    end
    return false
end

function Browser:closeProfileConnections()
    if type(self._profile_apis) == "table" then
        for _, papi in pairs(self._profile_apis) do
            if papi and papi.closeConnections then
                pcall(papi.closeConnections, papi)
            end
        end
    end
end

function Browser:invalidateFolderCache()
    self.folder_cache = {}
    self:closeProfileConnections()
    self._profile_apis = {}
end

function Browser:_cacheFolder(cache_key, entry)
    if not self.folder_cache or not cache_key or not entry then
        return
    end
    entry.cached_at = entry.cached_at or os.time()
    entry._seq = (self._cache_seq or 0) + 1
    self._cache_seq = entry._seq
    self.folder_cache[cache_key] = entry
    local count = 0
    local oldest_k, oldest_seq = nil, nil
    for k, v in pairs(self.folder_cache) do
        count = count + 1
        local seq = type(v) == "table" and (v._seq or v.cached_at or 0) or 0
        if oldest_seq == nil or seq < oldest_seq then
            oldest_seq = seq
            oldest_k = k
        end
    end
    while count > FOLDER_CACHE_MAX_ENTRIES and oldest_k ~= nil do
        self.folder_cache[oldest_k] = nil
        count = count - 1
        oldest_k, oldest_seq = nil, nil
        for k, v in pairs(self.folder_cache) do
            local seq = type(v) == "table" and (v._seq or v.cached_at or 0) or 0
            if oldest_seq == nil or seq < oldest_seq then
                oldest_seq = seq
                oldest_k = k
            end
        end
    end
end

function Browser:_folderCacheKey(folder_id)
    local sort_by = self.config and self.config:get("sort_by") or "name"
    local show_all = self.config and self.config:get("show_all_files") == true and "1" or "0"
    local pid = self.active_profile_id or (self.config and self.config.getActiveProfileId and self.config:getActiveProfileId()) or "default"
    local eff_cfg = (self.active_profile_id and self.active_profile_id ~= "" and self.config and self.config.viewForProfile)
        and self.config:viewForProfile(self.active_profile_id) or self.config
    local prov = (eff_cfg and eff_cfg.getProvider and eff_cfg:getProvider())
        or (eff_cfg and Config.normalizeProvider(eff_cfg:get("provider")))
        or Config.PROVIDERS.GDRIVE
    local mode = eff_cfg and eff_cfg:get("auth_mode") or "oauth"
    return tostring(pid) .. "|" .. tostring(prov) .. "|" .. tostring(folder_id or "root") .. "|" .. tostring(sort_by) .. "|" .. show_all .. "|" .. tostring(mode)
end

function Browser:close()
    if self.web_setup then
        self.web_setup:stop()
        self.web_setup = nil
    end
    if self.picker_menu then
        local pm = self.picker_menu
        self.picker_menu = nil
        UIManager:close(pm)
    end
    if self.menu then
        local m = self.menu
        self.menu = nil
        UIManager:close(m)
    end
    collectgarbage("step", 200)
end

function Browser:_formatBreadcrumb()
    if self.search_mode then
        return _("Search: ") .. (self.search_query or "")
    end
    if #self.stack == 0 then
        return _("Google Drive Stream")
    end
    local names = {}
    for _, entry in ipairs(self.stack) do
        table.insert(names, entry.name)
    end
    local full = table.concat(names, " / ")
    if #full > 42 then
        full = "…" .. full:sub(-40)
    end
    return full
end

local FILTER_LABELS = {
    all = _("All Files"),
    books = _("Books Only"),
    audiobooks = _("Audiobooks Only"),
    downloaded = _("Offline Downloaded"),
}

function Browser:_buildItemLabel(item)
    if item.is_folder then
        return item.name .. "/"
    end
    return item.name
end

function Browser:_isItemDownloadedFast(item, dl_ctx)
    if dl_ctx then
        if not DriveAPI.isDownloadableBook(item) then
            return false
        end
        local tp = dl_ctx.tracked_by_id[item.id]
        if tp ~= nil then
            local parent, base = tp:match("^(.+)/([^/]+)$")
            if parent == dl_ctx.dir then
                if dl_ctx.files_in_dir[base] == true then
                    return true
                end
            elseif lfs.attributes(tp, "mode") == "file" then
                return true
            end
        end
        local fallback_ext = item.is_gdoc and "epub" or item.ext
        local safe_name = RamBuffer.sanitizeFilename(item.name, fallback_ext)
        return dl_ctx.files_in_dir[safe_name] == true
    end
    return self:isBookDownloaded(item)
end

function Browser:_matchesFilter(item, dl_ctx)
    local f = self.type_filter or "all"
    if f == "all" then
        return true
    end
    if f == "downloaded" then
        return (not item.is_folder) and self:_isItemDownloadedFast(item, dl_ctx)
    end
    if item.is_folder then
        return true
    end
    if f == "audiobooks" then
        return item.is_audio == true
    end
    if f == "books" then
        return not item.is_audio
    end
    return true
end

function Browser:_buildDownloadLookupContext()
    local dir = self:getDownloadDir()
    local tracked = self.config and self.config:get("downloaded_books") or {}
    local tracked_by_id = {}
    if type(tracked) == "table" then
        for p, rec in pairs(tracked) do
            if type(rec) == "table" and rec.file_id then
                tracked_by_id[rec.file_id] = p
            end
        end
    end
    local files_in_dir = {}
    if dir and dir ~= "" and lfs.attributes(dir, "mode") == "directory" then
        local ok, iter, dobj = pcall(lfs.dir, dir)
        if ok and iter then
            for entry in iter, dobj do
                if entry ~= "." and entry ~= ".." then
                    files_in_dir[entry] = true
                end
            end
        end
    end
    return {
        dir = dir,
        tracked_by_id = tracked_by_id,
        files_in_dir = files_in_dir,
    }
end

function Browser:_buildItemMandatory(item, dl_ctx)
    local cfg = self.config
    local audio_done = cfg and cfg.isAudioFinished and cfg:isAudioFinished(item.id)
    if item.is_folder then
        return audio_done and (_("Folder") .. " · " .. _("Done +")) or _("Folder")
    end
    local parts = {}
    if item.is_gdoc then
        table.insert(parts, "GDOC>EPUB")
    elseif item.ext and item.ext ~= "" then
        table.insert(parts, item.ext:upper())
    end
    if item.size and item.size > 0 then
        table.insert(parts, RamBuffer.formatBytes(item.size))
    end
    local pct = self.progress and self.progress:getPercentFinished(item.id)
    if pct and pct >= 0.98 then
        table.insert(parts, _("Finished ✓"))
    elseif pct and pct > 0 then
        table.insert(parts, string.format("%d%%", math.floor(pct * 100 + 0.5)))
    end
    local note_count = self.progress and self.progress.getAnnotationCount and self.progress:getAnnotationCount(item.id) or 0
    if note_count > 0 then
        table.insert(parts, string.format(_("★ %d"), note_count))
    end
    if audio_done then
        table.insert(parts, _("Done +"))
    end
    if self:_isItemDownloadedFast(item, dl_ctx) then
        table.insert(parts, _("Downloaded +"))
    end
    return table.concat(parts, " · ")
end

function Browser:_buildSubtitle()
    local ram_line = RamBuffer.getStatusLine(self.config)
    local f = self.type_filter or "all"
    local folders, books, audios = 0, 0, 0
    for _, item in ipairs(self.current_items or {}) do
        if item.is_folder then
            folders = folders + 1
        elseif item.is_audio then
            audios = audios + 1
        else
            books = books + 1
        end
    end
    local counts = {}
    if folders > 0 then table.insert(counts, string.format(_("%d fld"), folders)) end
    if books > 0 then table.insert(counts, string.format(_("%d bk"), books)) end
    if audios > 0 then table.insert(counts, string.format(_("%d aud"), audios)) end
    local extra = (#counts > 0) and (" · " .. table.concat(counts, ", ")) or ""
    if f ~= "all" then
        extra = extra .. " · " .. _("Filter: ") .. (FILTER_LABELS[f] or f)
    end
    return ram_line .. extra
end

function Browser:_buildMenuItems()
    local rows = {}

    if self.type_filter and self.type_filter ~= "all" then
        table.insert(rows, {
            text = _("< Show All Files (Clear Filter)"),
            mandatory = FILTER_LABELS[self.type_filter] or self.type_filter,
            _action = "clear_filter",
        })
    end

    if self.search_mode then
        table.insert(rows, {
            text = _("< Back to Folder"),
            mandatory = _("Exit search"),
            _action = "exit_search",
        })
    elseif #self.stack > 1 then
        table.insert(rows, {
            text = _(".. (Parent Folder)"),
            mandatory = _("Up"),
            _action = "parent",
        })
    elseif #self.stack == 1 and self.library_mode then
        table.insert(rows, {
            text = _("< Back to KOReader Library"),
            mandatory = _("Close"),
            _action = "close_to_library",
        })
    end

    if #self.stack == 1 and not self.search_mode and (self.type_filter or "all") == "all" then
        local recents = self.config and self.config:get("recent_books")
        local top_book = type(recents) == "table" and recents[1] or nil
        if top_book and top_book.id and top_book.name then
            local pct = self.progress and self.progress:getPercentFinished(top_book.id) or top_book.percent_finished
            local b_parts = { _("Resume Book") }
            if pct and pct > 0 then
                table.insert(b_parts, string.format("%d%%", math.floor(pct * 100 + 0.5)))
            end
            table.insert(rows, {
                text = _("Continue Reading: ") .. tostring(top_book.name),
                mandatory = table.concat(b_parts, " · "),
                _action = "resume_recent_book",
                _recent_book = top_book,
            })
        end
    end

    if #self.stack == 1 and not self.search_mode and (self.type_filter or "all") == "all"
        and self.audio_ui and self.audio_ui.getResumeSummary then
        local res_info = self.audio_ui:getResumeSummary()
        if res_info then
            table.insert(rows, {
                text = _("Continue Audiobook: ") .. res_info.label,
                mandatory = res_info.mandatory,
                _action = "resume_last_audio",
            })
        end
    end

    local audio_count = 0
    for _, item in ipairs(self.current_items) do
        if item.is_audio then
            audio_count = audio_count + 1
        end
    end
    local top = self.stack[#self.stack]
    if audio_count > 0 and not self.search_mode and (self.type_filter ~= "books") and top and self.audio_ui then
        table.insert(rows, {
            text = string.format(_("Play folder as audiobook (%d%s tracks)"), audio_count,
                (self.next_page_token and self.next_page_token ~= "") and "+" or ""),
            mandatory = _("Stream"),
            _action = "play_folder_audio",
        })
    end

    local dl_ctx = self:_buildDownloadLookupContext()
    local shown_count = 0
    for _, item in ipairs(self.current_items) do
        if self:_matchesFilter(item, dl_ctx) then
            shown_count = shown_count + 1
            table.insert(rows, {
                text = self:_buildItemLabel(item),
                mandatory = self:_buildItemMandatory(item, dl_ctx),
                _drive_item = item,
            })
        end
    end

    if shown_count == 0 then
        table.insert(rows, {
            text = (self.type_filter and self.type_filter ~= "all")
                and _("(No items match the current filter in this folder)")
                or _("(No supported ebooks, audiobooks or folders here)"),
            mandatory = "",
            _action = "noop",
        })
    end

    if self.next_page_token and self.next_page_token ~= "" then
        table.insert(rows, {
            text = _("Load More Files…"),
            mandatory = _("Next page"),
            _action = "load_more",
        })
    end

    return rows
end

function Browser:_ensureMenu()
    if self.menu then
        return self.menu
    end
    local browser = self
    self.menu = Menu:new{
        title = self:_formatBreadcrumb(),
        subtitle = self:_buildSubtitle(),
        item_table = {},
        is_borderless = true,
        is_popout = false,
        width = Screen:getWidth(),
        height = Screen:getHeight(),
        single_line = true,
        multilines_forced = false,
        title_bar_left_icon = "appbar.menu",
        onLeftButtonTap = function()
            browser:showActionsMenu()
        end,
        onMenuSelect = function(_, row)
            browser:_onRowSelect(row)
        end,
        onMenuHold = function(_, row)
            browser:_onRowHold(row)
        end,
        close_callback = function()
            browser.menu = nil
        end,
    }
    UIManager:show(self.menu)
    return self.menu
end

function Browser:_refreshMenuWidget()
    local menu = self:_ensureMenu()
    local title = self:_formatBreadcrumb()
    local subtitle = self:_buildSubtitle()
    menu:switchItemTable(title, self:_buildMenuItems(), 1, nil, subtitle)
end

function Browser:_runOnline(fn)
    GdsNetwork.runWhenOnline(fn)
end

--- Entry point when the user opens Cloud Stream.
function Browser:open()
    if not self.config:isConfigured() then
        self:showSetupMenu()
        return
    end

    self.active_profile_id = nil
    local provider = self.config.getProvider and self.config:getProvider() or Config.PROVIDERS.GDRIVE
    local def_id, def_name = Config.defaultRootForProvider(provider)
    local raw_id = self.config:get("root_folder_id")
    local root_id = (raw_id ~= nil) and raw_id or def_id
    local root_name = self.config:get("root_folder_name")
    if not root_name or root_name == "" then
        root_name = def_name
    end
    if #self.stack == 0 then
        self.library_mode = nil
        self.stack = { { id = root_id, name = root_name } }
    end
    self.search_mode = false
    self:loadCurrentFolder(false)
end

--- Open a Library-tab virtual folder ("books" or "audiobooks") directly in the Browser.
function Browser:openLibraryFolder(kind)
    local has_cfg = (self.config.hasAnyConfiguredProfile and self.config:hasAnyConfiguredProfile()) or self.config:isConfigured()
    if not has_cfg then
        self:showSetupMenu()
        return
    end

    local entry = self.config:getLibraryFolder(kind)
    if not entry then
        self:openFolderPicker(kind, function()
            self:openLibraryFolder(kind)
        end)
        return
    end

    self.active_profile_id = (entry.profile_id and entry.profile_id ~= "") and entry.profile_id or nil
    self.library_mode = entry.kind
    self.stack = { { id = entry.id, name = entry.name } }
    self.search_mode = false
    self.search_query = nil
    self:loadCurrentFolder(false)
end

function Browser:loadCurrentFolder(append_next_page, force_refresh)
    local top = self.stack[#self.stack]
    if not top then
        local eff_api = self:getEffectiveApi()
        local eff_cfg = (eff_api and eff_api.config) or self.config
        local prov = eff_cfg.getProvider and eff_cfg:getProvider() or Config.PROVIDERS.GDRIVE
        local def_id, def_name = Config.defaultRootForProvider(prov)
        local raw_id = eff_cfg:get("root_folder_id")
        local root_id = (raw_id ~= nil) and raw_id or def_id
        local root_name = eff_cfg:get("root_folder_name")
        if not root_name or root_name == "" then
            root_name = def_name
        end
        self.stack = { { id = root_id, name = root_name } }
        top = self.stack[1]
    end

    local cache_key = self:_folderCacheKey(top.id)
    local now = os.time()
    if not append_next_page and not force_refresh then
        local cached = self.folder_cache and self.folder_cache[cache_key]
        if cached and (now - (cached.cached_at or 0)) < FOLDER_CACHE_TTL then
            self.current_items = cached.items
            self.next_page_token = cached.next_page_token
            self:_refreshMenuWidget()
            return
        end
    end

    self:_runOnline(function()
        local loading = nil
        local use_popup = (self.menu == nil) or force_refresh
        local eff_api = self:getEffectiveApi()
        local eff_cfg = (eff_api and eff_api.config) or self.config
        local pname = Config.getProviderDisplayName(eff_cfg.getProvider and eff_cfg:getProvider() or Config.PROVIDERS.GDRIVE)
        if use_popup then
            loading = InfoMessage:new{
                text = string.format(_("Loading %s folder…"), pname),
            }
            UIManager:show(loading)
        end

        local function fetch()
            local token = append_next_page and self.next_page_token or nil
            local res, err = eff_api:listFolder(top.id, token)
            if loading then
                UIManager:close(loading)
            end

            if not res then
                UIManager:show(InfoMessage:new{
                    text = string.format(_("Failed to load %s:\n"), pname) .. tostring(err),
                })
                if not self.menu then
                    self:showSetupMenu()
                end
                return
            end

            if append_next_page then
                for _, item in ipairs(res.items) do
                    table.insert(self.current_items, item)
                end
            else
                self.current_items = res.items
            end
            self.next_page_token = res.next_page_token
            if self.folder_cache then
                self:_cacheFolder(cache_key, {
                    items = self.current_items,
                    next_page_token = self.next_page_token,
                    cached_at = os.time(),
                })
            end
            self:_refreshMenuWidget()
        end

        if use_popup then
            UIManager:nextTick(fetch)
        else
            fetch()
        end
    end)
end

function Browser:runSearch(query_text, append_next_page)
    local q = Config.trim(query_text)
    if q == "" then
        return
    end
    self:_runOnline(function()
        local loading = InfoMessage:new{
            text = _("Searching Google Drive…"),
        }
        UIManager:show(loading)
        UIManager:nextTick(function()
            local eff_api = self:getEffectiveApi()
            local eff_cfg = eff_api and eff_api.config or self.config
            local scope_folder = eff_cfg:get("root_folder_id")
            if eff_cfg:get("auth_mode") == Config.AUTH_MODES.OAUTH and scope_folder == "root" then
                scope_folder = nil
            end
            local token = append_next_page and self.next_page_token or nil
            local res, err = eff_api:searchFiles(q, scope_folder, token)
            UIManager:close(loading)

            if not res then
                UIManager:show(InfoMessage:new{
                    text = _("Search failed:\n") .. tostring(err),
                })
                return
            end

            self.search_mode = true
            self.search_query = q
            if append_next_page then
                for _, item in ipairs(res.items) do
                    table.insert(self.current_items, item)
                end
            else
                self.current_items = res.items
            end
            self.next_page_token = res.next_page_token
            self:_refreshMenuWidget()
        end)
    end)
end

function Browser:_onRowSelect(row)
    if not row then
        return
    end
    if row._action == "clear_filter" then
        self.type_filter = "all"
        self:_refreshMenuWidget()
        return
    elseif row._action == "resume_recent_book" then
        if row._recent_book then
            self:streamAndOpen(row._recent_book)
        end
        return
    elseif row._action == "parent" then
        if #self.stack > 1 then
            table.remove(self.stack)
            self:loadCurrentFolder(false)
        end
        return
    elseif row._action == "close_to_library" then
        self:close()
        return
    elseif row._action == "exit_search" then
        self.search_mode = false
        self.search_query = nil
        self:loadCurrentFolder(false)
        return
    elseif row._action == "load_more" then
        if self.search_mode then
            self:runSearch(self.search_query, true)
        else
            self:loadCurrentFolder(true)
        end
        return
    elseif row._action == "noop" then
        return
    elseif row._action == "resume_last_audio" then
        if self.audio_ui then
            if self.audio_ui.attach then
                self.audio_ui:attach(self.config, self:getEffectiveApi(), self.progress)
            end
            if self.audio_ui.resumeLast then
                self.audio_ui:resumeLast()
            end
        end
        return
    elseif row._action == "play_folder_audio" then
        local top = self.stack[#self.stack]
        if top and self.audio_ui then
            if self.audio_ui.attach then
                self.audio_ui:attach(self.config, self:getEffectiveApi(), self.progress)
            end
            self.audio_ui:startFolder(top.id, top.name, nil, self:_getCachedAudioTracks(top.id))
        end
        return
    end

    local item = row._drive_item
    if not item then
        return
    end

    if item.is_folder then
        self.search_mode = false
        table.insert(self.stack, { id = item.id, name = item.name })
        self:loadCurrentFolder(false)
    elseif item.is_audio and self.audio_ui then
        local top = self.stack[#self.stack]
        if self.search_mode or not top then
            self.audio_ui:startSingle(item)
        else
            self.audio_ui:startFolder(top.id, top.name, item, self:_getCachedAudioTracks(top.id))
        end
    else
        self:streamAndOpen(item)
    end
end

function Browser:_getCachedAudioTracks(folder_id)
    local source_items = nil
    local top = self.stack[#self.stack]
    if top and top.id == folder_id and not self.search_mode
        and (not self.next_page_token or self.next_page_token == "") then
        source_items = self.current_items
    elseif self.folder_cache then
        local cached = self.folder_cache[self:_folderCacheKey(folder_id)]
        if cached and (os.time() - (cached.cached_at or 0)) < FOLDER_CACHE_TTL
            and (not cached.next_page_token or cached.next_page_token == "") then
            source_items = cached.items
        end
    end
    if not source_items or #source_items == 0 then
        return nil
    end
    local tracks = {}
    for _, it in ipairs(source_items) do
        if it.is_audio then
            table.insert(tracks, it)
        end
    end
    if #tracks == 0 then
        return nil
    end
    if self.api and self.api.naturalLess then
        table.sort(tracks, function(a, b)
            return self.api.naturalLess(a.name, b.name)
        end)
    end
    return tracks
end

function Browser:_onRowHold(row)
    if not row or not row._drive_item then
        return
    end
    local item = row._drive_item
    local dlg
    if item.is_folder then
        dlg = ButtonDialog:new{
            title = item.name,
            buttons = {
                {
                    {
                        text = _("Open Folder"),
                        callback = function()
                            UIManager:close(dlg)
                            self:_onRowSelect(row)
                        end,
                    },
                },
                {
                    {
                        text = _("Play folder as audiobook"),
                        enabled = self.audio_ui ~= nil,
                        callback = function()
                            UIManager:close(dlg)
                            self.audio_ui:startFolder(item.id, item.name, nil, self:_getCachedAudioTracks(item.id))
                        end,
                    },
                },
                {
                    {
                        text = _("Set as Library Books Folder"),
                        callback = function()
                            UIManager:close(dlg)
                            self.config:setLibraryFolder("books", item.id, item.name)
                            LibraryHook.refreshFileManager()
                            UIManager:show(InfoMessage:new{
                                text = _("Library Books folder set to:\n") .. item.name .. _("\n\nNow visible in KOReader Library tab."),
                                timeout = 2,
                            })
                        end,
                    },
                },
                {
                    {
                        text = _("Set as Library Audiobooks Folder"),
                        callback = function()
                            UIManager:close(dlg)
                            self.config:setLibraryFolder("audiobooks", item.id, item.name)
                            LibraryHook.refreshFileManager()
                            UIManager:show(InfoMessage:new{
                                text = _("Library Audiobooks folder set to:\n") .. item.name .. _("\n\nNow visible in KOReader Library tab."),
                                timeout = 2,
                            })
                        end,
                    },
                },
                {
                    {
                        text = _("Pin as Linked Root Folder"),
                        callback = function()
                            UIManager:close(dlg)
                            self.config:set("root_folder_id", item.id, true)
                            self.config:set("root_folder_name", item.name, true)
                            self.config:flush()
                            self.library_mode = nil
                            self.stack = { { id = item.id, name = item.name } }
                            self.search_mode = false
                            UIManager:show(InfoMessage:new{
                                text = _("Pinned linked root folder:\n") .. item.name,
                                timeout = 2,
                            })
                            self:loadCurrentFolder(false)
                        end,
                    },
                },
                {
                    {
                        text = _("Folder Details"),
                        callback = function()
                            UIManager:close(dlg)
                            UIManager:show(InfoMessage:new{
                                text = string.format(
                                    _("Folder: %s\nDrive ID: %s\nModified: %s"),
                                    item.name,
                                    item.id or "?",
                                    item.modifiedTime or "?"
                                ),
                            })
                        end,
                    },
                },
            },
        }
    elseif item.is_audio and self.audio_ui then
        local top = self.stack[#self.stack]
        dlg = ButtonDialog:new{
            title = item.name,
            buttons = {
                {
                    {
                        text = _("Play this track only (stream)"),
                        callback = function()
                            UIManager:close(dlg)
                            if self.audio_ui.attach then
                                self.audio_ui:attach(self.config, self:getEffectiveApi(), self.progress)
                            end
                            self.audio_ui:startSingle(item)
                        end,
                    },
                },
                {
                    {
                        text = _("Play folder from here"),
                        enabled = top ~= nil and not self.search_mode,
                        callback = function()
                            UIManager:close(dlg)
                            if self.audio_ui.attach then
                                self.audio_ui:attach(self.config, self:getEffectiveApi(), self.progress)
                            end
                            self.audio_ui:startFolder(top.id, top.name, item, self:_getCachedAudioTracks(top.id))
                        end,
                    },
                },
                {
                    {
                        text = _("Track Details"),
                        callback = function()
                            UIManager:close(dlg)
                            UIManager:show(InfoMessage:new{
                                text = string.format(
                                    _("Title: %s\nFormat: %s\nSize: %s\nDrive ID: %s\n\nStreams from Google Drive to RAM and the built-in/external player. Nothing is saved on the device."),
                                    item.name,
                                    (item.ext or ""):upper(),
                                    item.size and item.size > 0 and RamBuffer.formatBytes(item.size) or "?",
                                    item.id or "?"
                                ),
                            })
                        end,
                    },
                },
            },
        }
    else
        local pct = self.progress and self.progress:getPercentFinished(item.id)
        local pct_str = pct and string.format("%d%%", math.floor(pct * 100 + 0.5)) or _("None")
        local can_download = DriveAPI.isDownloadableBook(item)
        local is_dl, dl_local_path = self:isBookDownloaded(item)
        local book_buttons = {
            {
                {
                    text = _("Stream & Read in RAM (Zero Storage)"),
                    callback = function()
                        UIManager:close(dlg)
                        self:streamAndOpen(item)
                    end,
                },
            },
        }
        if can_download then
            table.insert(book_buttons, {
                {
                    text = is_dl and _("Download Book Again (Saved +)") or _("Download Book to Device"),
                    callback = function()
                        UIManager:close(dlg)
                        self:downloadBook(item)
                    end,
                },
            })
        end
        table.insert(book_buttons, {
            {
                text = _("Export Highlights & Notes (.md)"),
                callback = function()
                    UIManager:close(dlg)
                    self:exportBookHighlights(item, dl_local_path)
                end,
            },
        })
        table.insert(book_buttons, {
            {
                text = _("Book Details"),
                callback = function()
                    UIManager:close(dlg)
                    UIManager:show(InfoMessage:new{
                        text = string.format(
                            _("Title: %s\nFormat: %s\nSize: %s\nSaved Progress: %s\nDrive ID: %s\n\nTap to stream into RAM tmpfs only, or download for offline reading."),
                            item.name,
                            item.is_gdoc and "Google Doc (exports as EPUB)" or (item.ext or ""):upper(),
                            item.size and item.size > 0 and RamBuffer.formatBytes(item.size) or _("Dynamic"),
                            pct_str,
                            item.id or "?"
                        ),
                    })
                end,
            },
        })
        local is_finished = (pct or 0) >= 0.98
        if self.config and self.config.setReadingQueue then
            local in_q = self.config.isInReadingQueue and self.config:isInReadingQueue(item.id)
            table.insert(book_buttons, {
                {
                    text = in_q and _("Remove from Reading Queue ✓") or _("Add to Reading Queue"),
                    callback = function()
                        UIManager:close(dlg)
                        local now_q = self.config:setReadingQueue(item.id, {
                            title = item.name,
                            kind = "ebook",
                            ext = item.ext or "",
                            device = "kindle",
                        })
                        if self.config:get("sync_progress_to_drive") and self.progress and self.progress.syncReadingIndex then
                            local orig_api = self.progress.api
                            self.progress.api = self:getEffectiveApi()
                            pcall(function() self.progress:syncReadingIndex() end)
                            self.progress.api = orig_api
                        end
                        UIManager:show(InfoMessage:new{
                            text = now_q and _("Added to Reading Queue") or _("Removed from Reading Queue"),
                            timeout = 2,
                        })
                    end,
                },
            })
        end
        if not is_finished and self.progress and self.progress.markBookFinished then
            table.insert(book_buttons, {
                {
                    text = _("Mark as Finished (100%)"),
                    callback = function()
                        UIManager:close(dlg)
                        local orig_api = self.progress.api
                        self.progress.api = self:getEffectiveApi()
                        self.progress:markBookFinished(item.id, item.name, { update_index = true })
                        self.progress.api = orig_api
                        self:_refreshMenuWidget()
                        UIManager:show(InfoMessage:new{
                            text = _("Marked as Finished ✓"),
                            timeout = 2,
                        })
                    end,
                },
            })
        end
        table.insert(book_buttons, {
            {
                text = _("Clear Saved Reading Progress"),
                callback = function()
                    UIManager:close(dlg)
                    if self.progress then
                        self.progress:clearProgress(item.id)
                    end
                    self:_refreshMenuWidget()
                    UIManager:show(InfoMessage:new{
                        text = _("Saved reading progress cleared."),
                        timeout = 2,
                    })
                end,
            },
        })
        dlg = ButtonDialog:new{
            title = item.name,
            buttons = book_buttons,
        }
    end
    self._last_row_hold_dlg = dlg
    UIManager:show(dlg)
end

--- Stream a Google Drive file purely into RAM (/tmp tmpfs) and launch ReaderUI.
function Browser:streamAndOpen(item)
    if not item or not item.id then
        return
    end

    self:_runOnline(function()
        -- Step 1: Verify RAM tmpfs space BEFORE touching network
        local ok_space, max_allowed, space_err = RamBuffer.checkSpaceForBook(item.size, self.config)
        if not ok_space then
            UIManager:show(InfoMessage:new{
                text = tostring(space_err),
            })
            return
        end

        local status_msg = InfoMessage:new{
            text = string.format(
                _("Streaming to RAM (zero device storage)…\n\n%s\n%s"),
                item.name,
                item.size and item.size > 0 and RamBuffer.formatBytes(item.size) or _("Exporting Google Doc as EPUB")
            ),
        }
        UIManager:show(status_msg)

        -- Defer to nextTick so e-ink refreshes the status popup before streaming
        UIManager:nextTick(function()
            local session, prep_err = RamBuffer.prepareSession(item, self.config)
            if not session then
                UIManager:close(status_msg)
                UIManager:show(InfoMessage:new{
                    text = _("Cannot prepare RAM stream buffer:\n") .. tostring(prep_err),
                })
                return
            end

            local eff_api = self:getEffectiveApi()
            local ok, bytes_or_err = eff_api:streamFileToRam(item, session.ram_path, max_allowed)
            UIManager:close(status_msg)

            if not ok then
                RamBuffer.purgeSession(session.ram_path)
                UIManager:show(InfoMessage:new{
                    text = _("Stream failed (nothing saved to storage):\n") .. tostring(bytes_or_err),
                })
                return
            end

            session.bytes = tonumber(bytes_or_err) or 0
            RamBuffer.setActiveSession(session)

            -- Restore lightweight reading progress/bookmarks into ephemeral sidecar
            local saved_pct = nil
            if self.progress then
                local orig_api = self.progress.api
                self.progress.api = eff_api
                self.progress:restoreBeforeOpen(item.id, session.ram_path)
                saved_pct = self.progress:getPercentFinished(item.id)
                self.progress.api = orig_api
            end

            self.config:recordRecentBook(item, saved_pct)

            -- Close Drive browser cleanly before opening ReaderUI
            self:close()

            local ReaderUI = require("apps/reader/readerui")
            logger.info("GDriveStream: Opening RAM-streamed book", session.ram_path, "bytes =", session.bytes)
            local pending_frac = self.progress and self.progress.getPendingFraction
                and self.progress:getPendingFraction(item.id) or nil
            local after_open
            if pending_frac then
                after_open = function()
                    local ok_ev, Event = pcall(require, "ui/event")
                    local ui = ReaderUI.instance
                    if ok_ev and ui and ui.handleEvent then
                        pcall(function()
                            ui:handleEvent(Event:new("GotoPercent", pending_frac * 100))
                        end)
                    end
                    self.progress:clearPendingFraction(item.id)
                end
            end
            ReaderUI:showReader(session.ram_path, nil, nil, nil, after_open)
        end)
    end)
end

function Browser:showFilterMenu()
    local cur = self.type_filter or "all"
    local dlg
    local function pick(key)
        return function()
            UIManager:close(dlg)
            self.type_filter = key
            self:_refreshMenuWidget()
        end
    end
    local function lbl(key)
        local text = FILTER_LABELS[key] or key
        return (cur == key) and ("✓ " .. text) or text
    end
    dlg = ButtonDialog:new{
        title = _("Filter Current Drive Folder"),
        buttons = {
            { { text = lbl("all"), callback = pick("all") } },
            { { text = lbl("books"), callback = pick("books") } },
            { { text = lbl("audiobooks"), callback = pick("audiobooks") } },
            { { text = lbl("downloaded"), callback = pick("downloaded") } },
        },
    }
    UIManager:show(dlg)
    return dlg
end

function Browser:showActionsMenu()
    local cur_filter = FILTER_LABELS[self.type_filter or "all"] or "All Files"
    local dlg
    dlg = ButtonDialog:new{
        title = _("Google Drive Stream"),
        buttons = {
            {
                {
                    text = _("Now Playing"),
                    enabled = self.audio_ui ~= nil and self.audio_ui.engine:currentTrack() ~= nil,
                    callback = function()
                        UIManager:close(dlg)
                        self.audio_ui:showNowPlaying()
                    end,
                },
                {
                    text = _("Phone Player & Sync…"),
                    callback = function()
                        UIManager:close(dlg)
                        self:launchPhoneCompanion()
                    end,
                },
            },
            {
                {
                    text = _("Recently Streamed Books"),
                    callback = function()
                        UIManager:close(dlg)
                        self:showRecentBooks()
                    end,
                },
                {
                    text = _("Reading Queue…"),
                    callback = function()
                        UIManager:close(dlg)
                        self:showReadingQueue()
                    end,
                },
            },
            {
                {
                    text = _("Recent Audiobooks"),
                    enabled = self.audio_ui ~= nil,
                    callback = function()
                        UIManager:close(dlg)
                        self.audio_ui:showRecent()
                    end,
                },
                {
                    text = _("Self-Diagnostics…"),
                    callback = function()
                        UIManager:close(dlg)
                        self:showDiagnosticsDialog()
                    end,
                },
            },
            {
                {
                    text = _("Filter: ") .. cur_filter,
                    callback = function()
                        UIManager:close(dlg)
                        self:showFilterMenu()
                    end,
                },
                {
                    text = _("Search Google Drive"),
                    callback = function()
                        UIManager:close(dlg)
                        self:promptSearch()
                    end,
                },
            },
            {
                {
                    text = _("Download Next 5 Unread Books"),
                    callback = function()
                        UIManager:close(dlg)
                        self:batchDownloadBooks(5)
                    end,
                },
                {
                    text = _("Download All Ebooks Here"),
                    callback = function()
                        UIManager:close(dlg)
                        self:batchDownloadBooks(nil)
                    end,
                },
            },
            {
                {
                    text = _("Go to Linked Root Folder"),
                    callback = function()
                        UIManager:close(dlg)
                        local eff_api = self:getEffectiveApi()
                        local eff_cfg = eff_api and eff_api.config or self.config
                        local root_id = eff_cfg:get("root_folder_id") or "root"
                        local root_name = eff_cfg:get("root_folder_name") or "My Drive"
                        self.library_mode = nil
                        self.type_filter = "all"
                        self.stack = { { id = root_id, name = root_name } }
                        self.search_mode = false
                        self:loadCurrentFolder(false)
                    end,
                },
                {
                    text = _("Refresh"),
                    callback = function()
                        UIManager:close(dlg)
                        if self.search_mode then
                            self:runSearch(self.search_query, false)
                        else
                            self:loadCurrentFolder(false, true)
                        end
                    end,
                },
            },
            {
                {
                    text = _("Sync Offline Progress"),
                    callback = function()
                        UIManager:close(dlg)
                        self:syncOfflineProgressNow()
                    end,
                },
                {
                    text = _("Purge RAM Buffer Now"),
                    callback = function()
                        UIManager:close(dlg)
                        RamBuffer.purgeAll()
                        if self.menu then
                            self:_refreshMenuWidget()
                        end
                        UIManager:show(InfoMessage:new{
                            text = _("RAM stream buffer purged.\n") .. RamBuffer.getStatusLine(self.config),
                            timeout = 2,
                        })
                    end,
                },
            },
            {
                {
                    text = _("Library Tab Folders…"),
                    callback = function()
                        UIManager:close(dlg)
                        self:showLibraryFoldersMenu()
                    end,
                },
                {
                    text = _("Drive Profiles…"),
                    callback = function()
                        UIManager:close(dlg)
                        self:showProfilesMenu()
                    end,
                },
            },
            {
                {
                    text = _("Audiobook Settings…"),
                    enabled = self.audio_ui ~= nil,
                    callback = function()
                        UIManager:close(dlg)
                        self.audio_ui:showSettings()
                    end,
                },
                {
                    text = _("Settings & Connection…"),
                    callback = function()
                        UIManager:close(dlg)
                        self:showSetupMenu()
                    end,
                },
            },
        },
    }
    UIManager:show(dlg)
end

--- Short "5m ago" label for a unix timestamp, or nil when unknown.
local function recentAgo(ts)
    ts = tonumber(ts)
    if not ts or ts <= 0 then
        return nil
    end
    local d = math.max(0, os.time() - ts)
    if d < 60 then
        return _("just now")
    elseif d < 3600 then
        return string.format("%dm ago", math.floor(d / 60))
    elseif d < 86400 then
        return string.format("%dh ago", math.floor(d / 3600))
    elseif d < 7 * 86400 then
        return string.format("%dd ago", math.floor(d / 86400))
    elseif d < 30 * 86400 then
        return string.format("%dw ago", math.floor(d / (7 * 86400)))
    elseif d < 365 * 86400 then
        return string.format("%dmo ago", math.floor(d / (30 * 86400)))
    end
    return string.format("%dy ago", math.floor(d / (365 * 86400)))
end

function Browser:showRecentBooks()
    local recents = self.config:get("recent_books") or {}
    if #recents == 0 then
        UIManager:show(InfoMessage:new{
            text = _("No recently streamed books yet.\nTap any book in Google Drive to stream it in RAM."),
        })
        return
    end

    local items = {}
    for _, r in ipairs(recents) do
        local pct = self.progress and self.progress:getPercentFinished(r.id) or r.percent_finished
        local notes = self.progress and self.progress.getAnnotationCount and self.progress:getAnnotationCount(r.id) or 0
        local parts = {}
        if r.is_gdoc then
            table.insert(parts, "GDOC>EPUB")
        elseif r.ext and r.ext ~= "" then
            table.insert(parts, r.ext:upper())
        end
        if r.size and r.size > 0 then
            table.insert(parts, RamBuffer.formatBytes(r.size))
        end
        if pct and pct >= 0.98 then
            table.insert(parts, _("Finished ✓"))
        elseif pct and pct > 0 then
            table.insert(parts, string.format("%d%%", math.floor(pct * 100 + 0.5)))
        end
        if notes > 0 then
            table.insert(parts, string.format(_("★ %d"), notes))
        end
        local ago = recentAgo(r.last_opened)
        if ago then
            table.insert(parts, ago)
        end
        table.insert(items, {
            text = r.name or "Untitled",
            mandatory = table.concat(parts, " · "),
            _recent = r,
        })
    end

    local recent_menu
    recent_menu = Menu:new{
        title = _("Recently Streamed (RAM Only)"),
        subtitle = _("Tap to stream · Hold for options"),
        item_table = items,
        is_borderless = true,
        is_popout = false,
        width = Screen:getWidth(),
        height = Screen:getHeight(),
        onMenuSelect = function(_, row)
            if row and row._recent then
                UIManager:close(recent_menu)
                self:streamAndOpen(row._recent)
            end
        end,
        onMenuHold = function(_, row)
            if row and row._recent then
                UIManager:close(recent_menu)
                self:_onRowHold({ _drive_item = row._recent })
            end
        end,
    }
    UIManager:show(recent_menu)
end

function Browser:showReadingQueue()
    local q = self.config and self.config.listReadingQueue and self.config:listReadingQueue() or {}
    if #q == 0 then
        UIManager:show(InfoMessage:new{
            text = _("Reading Queue is empty.\nLong-press any book or audiobook to add it to your synced queue."),
            timeout = 3,
        })
        return
    end
    local items = {}
    for _, rec in ipairs(q) do
        local parts = {}
        if rec.kind == "audiobook" then
            table.insert(parts, _("Audiobook"))
        else
            table.insert(parts, _("Ebook"))
        end
        if rec.ext and rec.ext ~= "" then
            table.insert(parts, tostring(rec.ext):upper())
        end
        if rec.device and rec.device ~= "" then
            table.insert(parts, tostring(rec.device))
        end
        table.insert(items, {
            text = rec.title or rec.id,
            mandatory = table.concat(parts, " · "),
            _queue_item = rec,
        })
    end
    local qmenu
    qmenu = Menu:new{
        title = _("Reading Queue"),
        subtitle = _("Tap to open · Hold to remove"),
        item_table = items,
        is_borderless = true,
        is_popout = false,
        width = Screen:getWidth(),
        height = Screen:getHeight(),
        onMenuSelect = function(_, row)
            local rec = row and row._queue_item
            if not rec then return end
            UIManager:close(qmenu)
            if rec.kind == "audiobook" and self.audio_ui and self.audio_ui.showRecent then
                self.audio_ui:showRecent()
            else
                self:streamAndOpen({ id = rec.id, name = rec.title or rec.id, ext = rec.ext })
            end
        end,
        onMenuHold = function(_, row)
            local rec = row and row._queue_item
            if not rec then return end
            self.config:setReadingQueue(rec.id, rec, false)
            UIManager:close(qmenu)
            UIManager:show(InfoMessage:new{
                text = _("Removed from Reading Queue."),
                timeout = 2,
            })
            self:showReadingQueue()
        end,
    }
    UIManager:show(qmenu)
end

function Browser:showDiagnosticsDialog()
    if not Diagnostics then
        UIManager:show(InfoMessage:new{ text = _("Diagnostics helper unavailable.") })
        return
    end
    local res = Diagnostics.collect({
        config = self.config,
        plugin_dir = self.plugin_dir,
    })
    local lines = {
        string.format(_("Self-Diagnostics (%d / %d ready)"), res.ok_count, res.total),
        "",
    }
    for _, c in ipairs(res.checks) do
        lines[#lines + 1] = string.format("%s %s\n   %s", c.ok and "[OK]" or "[WARN]", c.label, c.detail)
    end
    local dlg
    dlg = ButtonDialog:new{
        title = table.concat(lines, "\n"),
        buttons = {
            {
                {
                    text = _("Save Report (.md)"),
                    callback = function()
                        UIManager:close(dlg)
                        local path, err = Diagnostics.saveReport(res.report_text)
                        if path then
                            UIManager:show(InfoMessage:new{
                                text = _("Saved Tier 1 diagnostics report to:\n") .. tostring(path),
                                timeout = 4,
                            })
                        else
                            UIManager:show(InfoMessage:new{ text = tostring(err) })
                        end
                    end,
                },
                {
                    text = _("Close"),
                    callback = function()
                        UIManager:close(dlg)
                    end,
                },
            },
        },
    }
    UIManager:show(dlg)
end

function Browser:showWebDavPresetMenu()
    local presets = Config.WEBDAV_PRESETS or {}
    local buttons = {}
    for _, p in ipairs(presets) do
        local preset = p
        table.insert(buttons, {
            {
                text = preset.name,
                callback = function()
                    UIManager:close(self._wd_preset_dlg)
                    self:promptWebDavSetup(preset)
                end,
            },
        })
    end
    table.insert(buttons, {
        {
            text = _("Cancel"),
            callback = function()
                UIManager:close(self._wd_preset_dlg)
            end,
        },
    })
    self._wd_preset_dlg = ButtonDialog:new{
        title = GdsTheme and GdsTheme.dialogHeader(
            _("Choose WebDAV / Cloud Preset"),
            _("Pick a template or Custom WebDAV (includes Synology, Nextcloud, Koofr, pCloud).")
        ) or _("Choose WebDAV / Cloud Preset"),
        buttons = buttons,
    }
    UIManager:show(self._wd_preset_dlg)
end

function Browser:promptSearch()
    local dlg
    dlg = InputDialog:new{
        title = _("Search Google Drive"),
        input = self.search_query or "",
        input_hint = _("Book title or filename…"),
        buttons = {
            {
                {
                    text = _("Cancel"),
                    id = "close",
                    callback = function()
                        UIManager:close(dlg)
                    end,
                },
                {
                    text = _("Search"),
                    is_enter_default = true,
                    callback = function()
                        local text = dlg:getInputText()
                        UIManager:close(dlg)
                        self:runSearch(text, false)
                    end,
                },
            },
        },
    }
    UIManager:show(dlg)
    dlg:onShowKeyboard()
end

--- Setup & Settings Menu (works both on first launch and from inside Browser).
function Browser:showSetupMenu()
    local status = self.config:getStatusSummary()
    local ram_status = RamBuffer.getStatusLine(self.config)
    local dlg
    dlg = ButtonDialog:new{
        title = GdsTheme and GdsTheme.dialogHeader(_("Cloud Stream — Setup & Settings"), status .. "\n" .. ram_status)
            or (_("Cloud Stream — Setup & Settings\n") .. status .. "\n" .. ram_status),
        buttons = {
            {
                {
                    text = _("Link Phone & Cloud (QR / Browser Setup)"),
                    callback = function()
                        UIManager:close(dlg)
                        self:launchWebSetup({ auto_show_qr = true })
                    end,
                },
            },
            {
                {
                    text = _("WebDAV / NAS Server Presets…"),
                    callback = function()
                        UIManager:close(dlg)
                        self:showWebDavPresetMenu()
                    end,
                },
            },
            {
                {
                    text = _("Import gdrivestream_auth.json from Device"),
                    callback = function()
                        UIManager:close(dlg)
                        local ok, path_or_err = self.config:importCredentialsFromDisk(self.plugin_dir)
                        if ok then
                            self.stack = {}
                            UIManager:show(InfoMessage:new{
                                text = _("Imported cloud credentials from:\n") .. tostring(path_or_err),
                                timeout = 3,
                            })
                            self:open()
                        else
                            UIManager:show(InfoMessage:new{
                                text = tostring(path_or_err),
                            })
                        end
                    end,
                },
            },
            {
                {
                    text = _("Link Specific Folder URL / Path"),
                    callback = function()
                        UIManager:close(dlg)
                        self:promptFolderLink()
                    end,
                },
            },
            {
                {
                    text = _("Shared Folder (API Key)"),
                    callback = function()
                        UIManager:close(dlg)
                        self:promptApiKeySetup()
                    end,
                },
                {
                    text = _("Manual OAuth"),
                    callback = function()
                        UIManager:close(dlg)
                        self:promptManualOAuth()
                    end,
                },
            },
            {
                {
                    text = _("Library Tab Folders (Books & Audio)…"),
                    enabled = self.config:hasAnyConfiguredProfile(),
                    callback = function()
                        UIManager:close(dlg)
                        self:showLibraryFoldersMenu()
                    end,
                },
                {
                    text = _("Cloud Profiles / Sources…"),
                    callback = function()
                        UIManager:close(dlg)
                        self:showProfilesMenu()
                    end,
                },
            },
            {
                {
                    text = _("RAM & Streaming Preferences…"),
                    callback = function()
                        UIManager:close(dlg)
                        self:showPreferencesMenu()
                    end,
                },
                {
                    text = _("Self-Diagnostics (Tier 1)…"),
                    callback = function()
                        UIManager:close(dlg)
                        self:showDiagnosticsDialog()
                    end,
                },
            },
            {
                {
                    text = string.format(_("Check for Plugin Updates (v%s)…"), self:getUpdater():getInstalledVersion()),
                    callback = function()
                        UIManager:close(dlg)
                        self:checkForUpdates()
                    end,
                },
            },
            {
                {
                    text = _("Disconnect / Reset Credentials"),
                    callback = function()
                        UIManager:close(dlg)
                        UIManager:show(ConfirmBox:new{
                            text = _("Clear saved cloud credentials and purge RAM stream buffer?"),
                            ok_text = _("Reset"),
                            ok_callback = function()
                                self.config:clearAuth()
                                RamBuffer.purgeAll()
                                self.stack = {}
                                self:close()
                                UIManager:show(InfoMessage:new{
                                    text = _("Cloud account disconnected and RAM buffer cleared."),
                                    timeout = 2,
                                })
                            end,
                        })
                    end,
                },
            },
        },
    }
    UIManager:show(dlg)
end

function Browser:promptWebDavSetup(preset)
    local cur_url = self.config:get("webdav_url") or ""
    if (cur_url == "") and preset and preset.example_url then
        cur_url = preset.example_url
    end
    local title_str = (preset and preset.name)
        and (preset.name .. (preset.note and ("\n" .. preset.note) or ""))
        or _("WebDAV / Nextcloud / NAS Setup")
    local dlg
    dlg = MultiInputDialog:new{
        title = title_str,
        fields = {
            {
                text = cur_url,
                hint = (preset and preset.example_url) or _("Server URL (e.g. https://cloud.example.com/remote.php/dav/files/user)"),
            },
            {
                text = self.config:get("webdav_username") or "",
                hint = _("Username (optional for public LAN servers)"),
            },
            {
                text = self.config:get("webdav_password") or "",
                hint = _("Password / App Password"),
            },
            {
                text = (self.config.getProvider and self.config:getProvider() == Config.PROVIDERS.WEBDAV)
                    and (self.config:get("root_folder_id") or "/") or (preset and preset.default_root or "/"),
                hint = _("Subfolder path (default '/')"),
            },
        },
        buttons = {
            {
                {
                    text = _("Cancel"),
                    id = "close",
                    callback = function()
                        UIManager:close(dlg)
                    end,
                },
                {
                    text = _("Save & Connect"),
                    callback = function()
                        local fields = dlg:getFields()
                        UIManager:close(dlg)
                        local ok, err = self.config:applyCredentialsTable({
                            provider = Config.PROVIDERS.WEBDAV,
                            auth_mode = Config.AUTH_MODES.WEBDAV,
                            webdav_url = fields[1],
                            webdav_username = fields[2],
                            webdav_password = fields[3],
                            folder_url = fields[4],
                        })
                        if not ok then
                            UIManager:show(InfoMessage:new{ text = tostring(err) })
                            return
                        end
                        self:invalidateFolderCache()
                        self.stack = {}
                        LibraryHook.refreshFileManager()
                        self:open()
                    end,
                },
            },
        },
    }
    UIManager:show(dlg)
    dlg:onShowKeyboard()
end

function Browser:launchWebSetup(opts)
    opts = opts or {}
    local auto_qr = opts.auto_show_qr ~= false
    self:_runOnline(function()
        if self.web_setup then
            self.web_setup:stop()
        end
        local WebSetup = require("gds_web_setup")
        self.web_setup = WebSetup:new(self.config, function()
            self.web_setup = nil
            self:invalidateFolderCache()
            self.stack = {}
            UIManager:show(InfoMessage:new{
                text = _("Cloud source connected!\n") .. self.config:getStatusSummary(),
                timeout = 2,
            })
            self:open()
        end, { api = self.api })
        self.web_setup:start({ auto_show_qr = auto_qr })
    end)
    return true
end

function Browser:launchPhoneCompanion()
    if not self.config or not self.config:hasAnyConfiguredProfile() then
        return self:launchWebSetup({ auto_show_qr = true })
    end
    self:_runOnline(function()
        if self.phone_companion then
            self.phone_companion:stop()
        end
        local PhoneCompanion = require("gds_phone_companion")
        local eff_api = self:getEffectiveApi()
        self.phone_companion = PhoneCompanion:new{
            config = self.config,
            api = eff_api,
            progress = self.progress,
            audio = self.audio_ui and self.audio_ui.engine or nil,
            browser = self,
            plugin_dir = self.audio_ui and self.audio_ui.plugin_dir or self.plugin_dir,
        }
        self.phone_companion:start()
    end)
    return true
end

function Browser:promptFolderLink()
    local provider = self.config.getProvider and self.config:getProvider() or Config.PROVIDERS.GDRIVE
    local pname = Config.getProviderDisplayName(provider)
    local def_id, def_name = Config.defaultRootForProvider(provider)
    local dlg
    dlg = InputDialog:new{
        title = string.format(_("Link %s Folder"), pname),
        description = _("Paste a folder URL, Folder ID, or subfolder path (e.g. 'root', '/Books', '/')."),
        input = self.config:get("root_folder_id") or def_id,
        buttons = {
            {
                {
                    text = _("Cancel"),
                    id = "close",
                    callback = function()
                        UIManager:close(dlg)
                    end,
                },
                {
                    text = _("Save"),
                    is_enter_default = true,
                    callback = function()
                        local raw = dlg:getInputText()
                        UIManager:close(dlg)
                        local parsed, err = Config.parseRootFolderForProvider(provider, raw)
                        if not parsed then
                            UIManager:show(InfoMessage:new{ text = tostring(err) })
                            return
                        end
                        self.config:set("root_folder_id", parsed, true)
                        self.config:set("root_folder_name", parsed == def_id and def_name or "Linked Folder", true)
                        self.config:flush()
                        self:invalidateFolderCache()
                        self.stack = { { id = parsed, name = self.config:get("root_folder_name") } }
                        if self.config:isConfigured() then
                            self:loadCurrentFolder(false)
                        else
                            UIManager:show(InfoMessage:new{
                                text = _("Linked folder saved: ") .. parsed,
                                timeout = 2,
                            })
                        end
                    end,
                },
            },
        },
    }
    UIManager:show(dlg)
    dlg:onShowKeyboard()
end

function Browser:promptApiKeySetup()
    local dlg
    dlg = MultiInputDialog:new{
        title = _("Shared Google Drive Folder (API Key)"),
        fields = {
            {
                text = self.config:get("api_key") or "",
                hint = _("Google Drive API Key (AIza...)"),
            },
            {
                text = self.config:get("root_folder_id") ~= "root" and self.config:get("root_folder_id") or "",
                hint = _("Shared Folder URL or Folder ID"),
            },
        },
        buttons = {
            {
                {
                    text = _("Cancel"),
                    id = "close",
                    callback = function()
                        UIManager:close(dlg)
                    end,
                },
                {
                    text = _("Connect"),
                    callback = function()
                        local fields = dlg:getFields()
                        UIManager:close(dlg)
                        local ok, err = self.config:applyCredentialsTable({
                            provider = Config.PROVIDERS.GDRIVE,
                            auth_mode = Config.AUTH_MODES.API_KEY,
                            api_key = fields[1],
                            folder_url = fields[2],
                        })
                        if not ok then
                            UIManager:show(InfoMessage:new{ text = tostring(err) })
                            return
                        end
                        self:invalidateFolderCache()
                        self.stack = {}
                        self:open()
                    end,
                },
            },
        },
    }
    UIManager:show(dlg)
    dlg:onShowKeyboard()
end

function Browser:promptManualOAuth()
    local provider = self.config.getProvider and self.config:getProvider() or Config.PROVIDERS.GDRIVE
    local pname = Config.getProviderDisplayName(provider)
    local def_id = Config.defaultRootForProvider(provider)
    local dlg
    dlg = MultiInputDialog:new{
        title = string.format(_("Private %s (OAuth 2.0)"), pname),
        fields = {
            {
                text = self.config:get("client_id") or "",
                hint = _("OAuth Client ID / App Key"),
            },
            {
                text = self.config:get("client_secret") or "",
                hint = _("OAuth Client Secret (optional)"),
            },
            {
                text = self.config:get("refresh_token") or "",
                hint = _("OAuth Refresh Token"),
            },
            {
                text = self.config:get("root_folder_id") or def_id,
                hint = _("Folder URL / ID / Path"),
            },
        },
        buttons = {
            {
                {
                    text = _("Cancel"),
                    id = "close",
                    callback = function()
                        UIManager:close(dlg)
                    end,
                },
                {
                    text = _("Save & Connect"),
                    callback = function()
                        local fields = dlg:getFields()
                        UIManager:close(dlg)
                        local ok, err = self.config:applyCredentialsTable({
                            provider = provider,
                            auth_mode = Config.AUTH_MODES.OAUTH,
                            client_id = fields[1],
                            client_secret = fields[2],
                            refresh_token = fields[3],
                            folder_url = fields[4],
                        })
                        if not ok then
                            UIManager:show(InfoMessage:new{ text = tostring(err) })
                            return
                        end
                        self:invalidateFolderCache()
                        self.stack = {}
                        self:open()
                    end,
                },
            },
        },
    }
    UIManager:show(dlg)
    dlg:onShowKeyboard()
end

function Browser:showPreferencesMenu()
    local function yn(v)
        return v and _("ON") or _("OFF")
    end
    local dlg
    dlg = ButtonDialog:new{
        title = _("RAM & Streaming Preferences\n") .. RamBuffer.getStatusLine(self.config),
        buttons = {
            {
                {
                    text = _("Strict RAM-Only (/tmp tmpfs): ") .. yn(self.config:get("strict_ram_only")),
                    callback = function()
                        UIManager:close(dlg)
                        self.config:set("strict_ram_only", not self.config:get("strict_ram_only"))
                        self:showPreferencesMenu()
                    end,
                },
            },
            {
                {
                    text = string.format(_("Max RAM Stream Cap: %d MB"), tonumber(self.config:get("max_ram_mb")) or 24),
                    callback = function()
                        UIManager:close(dlg)
                        self:promptMaxRamMb()
                    end,
                },
            },
            {
                {
                    text = _("Remember Progress & Bookmarks: ") .. yn(self.config:get("save_progress")),
                    callback = function()
                        UIManager:close(dlg)
                        self.config:set("save_progress", not self.config:get("save_progress"))
                        self:showPreferencesMenu()
                    end,
                },
            },
            {
                {
                    text = _("Sync Progress to Drive AppData: ") .. yn(self.config:get("sync_progress_to_drive")),
                    callback = function()
                        UIManager:close(dlg)
                        self.config:set("sync_progress_to_drive", not self.config:get("sync_progress_to_drive"))
                        self:showPreferencesMenu()
                    end,
                },
            },
            {
                {
                    text = _("Reopen Drive Browser on Close: ") .. yn(self.config:get("reopen_browser_on_close")),
                    callback = function()
                        UIManager:close(dlg)
                        self.config:set("reopen_browser_on_close", not self.config:get("reopen_browser_on_close"))
                        self:showPreferencesMenu()
                    end,
                },
            },
            {
                {
                    text = _("Sort By: ") .. (self.config:get("sort_by") == "modified" and _("Modified") or _("Name")),
                    callback = function()
                        UIManager:close(dlg)
                        local next_sort = self.config:get("sort_by") == "modified" and "name" or "modified"
                        self.config:set("sort_by", next_sort)
                        self:showPreferencesMenu()
                    end,
                },
                {
                    text = _("Show All Files: ") .. yn(self.config:get("show_all_files")),
                    callback = function()
                        UIManager:close(dlg)
                        self.config:set("show_all_files", not self.config:get("show_all_files"))
                        self:showPreferencesMenu()
                    end,
                },
            },
            {
                {
                    text = _("Purge RAM on Device Sleep: ") .. yn(self.config:get("purge_on_suspend")),
                    callback = function()
                        UIManager:close(dlg)
                        self.config:set("purge_on_suspend", not self.config:get("purge_on_suspend"))
                        self:showPreferencesMenu()
                    end,
                },
            },
            {
                {
                    text = _("Book Download Folder: ") .. self:getDownloadDir(),
                    callback = function()
                        UIManager:close(dlg)
                        self:promptDownloadDir()
                    end,
                },
            },
            {
                {
                    text = _("Auto-Delete Finished Downloaded Books: ") .. yn(self.config:get("auto_delete_finished_books")),
                    callback = function()
                        UIManager:close(dlg)
                        self.config:set("auto_delete_finished_books", not self.config:get("auto_delete_finished_books"))
                        self:showPreferencesMenu()
                    end,
                },
            },
        },
    }
    UIManager:show(dlg)
end

function Browser:promptMaxRamMb()
    local dlg
    dlg = InputDialog:new{
        title = _("Max RAM Stream Buffer (MB)"),
        description = _("Recommended: 16–32 MB on older Kindles (256–512 MB RAM), up to 64 MB on newer Kindles."),
        input = tostring(self.config:get("max_ram_mb") or 24),
        input_type = "number",
        buttons = {
            {
                {
                    text = _("Cancel"),
                    id = "close",
                    callback = function()
                        UIManager:close(dlg)
                        self:showPreferencesMenu()
                    end,
                },
                {
                    text = _("Save"),
                    is_enter_default = true,
                    callback = function()
                        local val = tonumber(dlg:getInputText())
                        UIManager:close(dlg)
                        if val and val >= 4 and val <= 512 then
                            self.config:set("max_ram_mb", math.floor(val))
                        else
                            UIManager:show(InfoMessage:new{
                                text = _("Please enter a number between 4 and 512 MB."),
                            })
                        end
                        self:showPreferencesMenu()
                    end,
                },
            },
        },
    }
    UIManager:show(dlg)
    dlg:onShowKeyboard()
end

function Browser:openFolderPicker(kind, on_picked)
    if not self.config:isConfigured() then
        self:showSetupMenu()
        return nil
    end

    local norm_kind = (kind == "audiobooks" or kind == "audio") and "audiobooks" or "books"
    local kind_label = (norm_kind == "audiobooks") and _("Audiobooks") or _("Books")
    local browser = self

    local eff_api = self:getEffectiveApi()
    local eff_cfg = (eff_api and eff_api.config) or self.config
    local provider = (eff_cfg.getProvider and eff_cfg:getProvider()) or Config.PROVIDERS.GDRIVE
    local def_id, def_name = Config.defaultRootForProvider(provider)
    local mode = eff_cfg:get("auth_mode")
    local root_id = def_id
    local root_name = def_name
    if mode == Config.AUTH_MODES.API_KEY or provider == Config.PROVIDERS.WEBDAV then
        local raw_rid = Config.trim(eff_cfg:get("root_folder_id"))
        if raw_rid ~= "" then
            root_id = raw_rid
        end
        local raw_rname = Config.trim(eff_cfg:get("root_folder_name"))
        if raw_rname ~= "" then
            root_name = raw_rname
        elseif mode == Config.AUTH_MODES.API_KEY then
            root_name = "Shared Folder"
        end
    end

    local picker_stack = { { id = root_id, name = root_name } }
    local picker_items = {}
    local picker_next_token = nil

    if self.picker_menu then
        UIManager:close(self.picker_menu)
        self.picker_menu = nil
    end

    local function formatPickerBreadcrumb()
        local names = {}
        for _idx, entry in ipairs(picker_stack) do
            table.insert(names, entry.name)
        end
        local full = table.concat(names, " / ")
        if #full > 46 then
            full = "…" .. full:sub(-44)
        end
        return full
    end

    local function selectChosenFolder(folder_id, folder_name)
        browser.config:setLibraryFolder(norm_kind, folder_id, folder_name)
        LibraryHook.refreshFileManager()
        if browser.picker_menu then
            local pm = browser.picker_menu
            browser.picker_menu = nil
            UIManager:close(pm)
        end
        UIManager:show(InfoMessage:new{
            text = string.format(
                _("Library %s folder set to:\n%s\n\nNow visible in KOReader Library tab."),
                kind_label,
                folder_name
            ),
            timeout = 2,
        })
        if on_picked then
            on_picked({ id = folder_id, name = folder_name, kind = norm_kind })
        end
    end

    local function buildPickerRows()
        local top = picker_stack[#picker_stack]
        local rows = {
            {
                text = _("+ Select THIS folder: ") .. top.name,
                mandatory = _("Confirm"),
                bold = true,
                _picker_action = "confirm_current",
            },
        }
        if #picker_stack > 1 then
            table.insert(rows, {
                text = _(".. (Parent Folder)"),
                mandatory = _("Up"),
                _picker_action = "parent",
            })
        end
        for _idx, item in ipairs(picker_items) do
            table.insert(rows, {
                text = "" .. item.name .. "/",
                mandatory = _("Open · Hold to select"),
                _folder_item = item,
            })
        end
        if #picker_items == 0 then
            table.insert(rows, {
                text = _("(No subfolders inside this folder)"),
                mandatory = "",
                _picker_action = "noop",
            })
        end
        if picker_next_token and picker_next_token ~= "" then
            table.insert(rows, {
                text = _("Load More Folders…"),
                mandatory = _("Next page"),
                _picker_action = "load_more",
            })
        end
        return rows
    end

    local picker_menu
    local function refreshPickerMenu()
        if not picker_menu then
            return
        end
        picker_menu:switchItemTable(
            string.format(_("Pick %s Folder (Google Drive)"), kind_label),
            buildPickerRows(),
            1,
            nil,
            formatPickerBreadcrumb()
        )
    end

    local function loadPickerFolder(append)
        local top = picker_stack[#picker_stack]
        if not append and browser.folder_cache then
            local ckey = "sub|" .. tostring(top.id) .. "|" .. tostring(browser.config:get("auth_mode") or "oauth")
            local cached = browser.folder_cache[ckey]
            if cached and (os.time() - (cached.cached_at or 0)) < FOLDER_CACHE_TTL then
                picker_items = cached.items
                picker_next_token = cached.next_page_token
                refreshPickerMenu()
                return
            end
        end

        browser:_runOnline(function()
            local loading = InfoMessage:new{
                text = _("Loading Google Drive folders…"),
            }
            UIManager:show(loading)
            local function fetch()
                local token = append and picker_next_token or nil
                local res, err = browser.api:listSubfolders(top.id, token)
                UIManager:close(loading)
                if not res then
                    UIManager:show(InfoMessage:new{
                        text = _("Failed to load folders:\n") .. tostring(err),
                    })
                    return
                end
                if append then
                    for _, it in ipairs(res.items) do
                        table.insert(picker_items, it)
                    end
                else
                    picker_items = res.items
                end
                picker_next_token = res.next_page_token
                if browser.folder_cache then
                    local ckey = "sub|" .. tostring(top.id) .. "|" .. tostring(browser.config:get("auth_mode") or "oauth")
                    browser:_cacheFolder(ckey, {
                        items = picker_items,
                        next_page_token = picker_next_token,
                        cached_at = os.time(),
                    })
                end
                refreshPickerMenu()
            end
            UIManager:nextTick(fetch)
        end)
    end

    local function onPickerSelect(row)
        if not row then
            return
        end
        if row._picker_action == "confirm_current" then
            local top = picker_stack[#picker_stack]
            if top then
                selectChosenFolder(top.id, top.name)
            end
        elseif row._picker_action == "parent" then
            if #picker_stack > 1 then
                table.remove(picker_stack)
                loadPickerFolder(false)
            end
        elseif row._picker_action == "load_more" then
            loadPickerFolder(true)
        elseif row._folder_item then
            table.insert(picker_stack, { id = row._folder_item.id, name = row._folder_item.name })
            loadPickerFolder(false)
        end
    end

    local function onPickerHold(row)
        if row and row._folder_item then
            local f = row._folder_item
            selectChosenFolder(f.id, f.name)
        elseif row and row._picker_action == "confirm_current" then
            local top = picker_stack[#picker_stack]
            if top then
                selectChosenFolder(top.id, top.name)
            end
        end
    end

    picker_menu = Menu:new{
        title = string.format(_("Pick %s Folder (Google Drive)"), kind_label),
        subtitle = formatPickerBreadcrumb(),
        item_table = {},
        is_borderless = true,
        is_popout = false,
        width = Screen:getWidth(),
        height = Screen:getHeight(),
        single_line = true,
        multilines_forced = false,
        onMenuSelect = function(_, row)
            onPickerSelect(row)
        end,
        onMenuHold = function(_, row)
            onPickerHold(row)
        end,
        close_callback = function()
            if browser.picker_menu == picker_menu then
                browser.picker_menu = nil
            end
        end,
    }
    picker_menu.picker_stack = picker_stack
    picker_menu._pickerOnSelect = onPickerSelect
    picker_menu._pickerOnHold = onPickerHold
    self.picker_menu = picker_menu
    UIManager:show(picker_menu)
    loadPickerFolder(false)
    return picker_menu
end

function Browser:promptLibraryFolderLink(kind)
    local norm_kind = (kind == "audiobooks" or kind == "audio") and "audiobooks" or "books"
    local kind_label = (norm_kind == "audiobooks") and _("Audiobooks") or _("Books")
    local existing = self.config:getLibraryFolder(norm_kind)
    local provider = self.config.getProvider and self.config:getProvider() or Config.PROVIDERS.GDRIVE
    local pname = Config.getProviderDisplayName(provider)
    local def_id, def_name = Config.defaultRootForProvider(provider)
    local dlg
    dlg = InputDialog:new{
        title = string.format(_("Set Library %s Folder (%s)"), kind_label, pname),
        description = _("Paste a folder URL, Folder ID, or subfolder path ('root', '/Books', '/')."),
        input = existing and existing.id or "",
        buttons = {
            {
                {
                    text = _("Cancel"),
                    id = "close",
                    callback = function()
                        UIManager:close(dlg)
                        self:showLibraryFoldersMenu()
                    end,
                },
                {
                    text = _("Save"),
                    is_enter_default = true,
                    callback = function()
                        local raw = dlg:getInputText()
                        UIManager:close(dlg)
                        local parsed, err = Config.parseRootFolderForProvider(provider, raw)
                        if not parsed then
                            UIManager:show(InfoMessage:new{ text = tostring(err) })
                            return
                        end
                        local folder_name = (parsed == def_id) and def_name
                            or (norm_kind == "audiobooks" and (pname .. " Audiobooks") or (pname .. " Books"))
                        if parsed ~= def_id and self.api and self.config:isConfigured()
                            and GdsNetwork.isOnline() then
                            local meta = self.api:getFileMetadata(parsed)
                            if meta and meta.name and meta.name ~= "" then
                                folder_name = meta.name
                            end
                        end
                        self.config:setLibraryFolder(norm_kind, parsed, folder_name)
                        LibraryHook.refreshFileManager()
                        UIManager:show(InfoMessage:new{
                            text = string.format(_("Library %s folder set to:\n%s"), kind_label, folder_name),
                            timeout = 2,
                        })
                        self:showLibraryFoldersMenu()
                    end,
                },
            },
        },
    }
    UIManager:show(dlg)
    dlg:onShowKeyboard()
end

function Browser:showLibraryLocationMenu()
    local current_mount = Config.trim(self.config:get("library_mount_dir") or "")
    local active_fm_dir = LibraryHook.getCurrentFileManagerPath()
    local target_dir = LibraryHook.getTargetDir(self.config)
    local dlg
    dlg = ButtonDialog:new{
        title = _("Library Folders Location\nCurrently shown in:\n") .. (target_dir ~= "" and target_dir or _("(Default Home folder)")),
        buttons = {
            {
                {
                    text = _("Auto: KOReader Home Folder (Default)") .. (current_mount == "" and " +" or ""),
                    callback = function()
                        UIManager:close(dlg)
                        self.config:set("library_mount_dir", "")
                        LibraryHook.refreshFileManager()
                        self:showLibraryFoldersMenu()
                    end,
                },
            },
            {
                {
                    text = active_fm_dir and (_("Use Current Folder: ") .. active_fm_dir) or _("Use Current Folder (open File Browser first)"),
                    enabled = active_fm_dir ~= nil and active_fm_dir ~= "",
                    callback = function()
                        UIManager:close(dlg)
                        if active_fm_dir then
                            self.config:set("library_mount_dir", active_fm_dir)
                            LibraryHook.refreshFileManager()
                        end
                        self:showLibraryFoldersMenu()
                    end,
                },
            },
            {
                {
                    text = _("Enter Custom Device Path…"),
                    callback = function()
                        UIManager:close(dlg)
                        local idlg
                        idlg = InputDialog:new{
                            title = _("Custom Library Mount Folder"),
                            description = _("Local directory on device where the two Drive folders should appear (blank = KOReader Home folder)."),
                            input = target_dir,
                            buttons = {
                                {
                                    {
                                        text = _("Cancel"),
                                        id = "close",
                                        callback = function()
                                            UIManager:close(idlg)
                                            self:showLibraryFoldersMenu()
                                        end,
                                    },
                                    {
                                        text = _("Save"),
                                        is_enter_default = true,
                                        callback = function()
                                            local p = LibraryHook.normalizePath(idlg:getInputText())
                                            UIManager:close(idlg)
                                            self.config:set("library_mount_dir", p)
                                            LibraryHook.refreshFileManager()
                                            self:showLibraryFoldersMenu()
                                        end,
                                    },
                                },
                            },
                        }
                        UIManager:show(idlg)
                        idlg:onShowKeyboard()
                    end,
                },
            },
        },
    }
    UIManager:show(dlg)
end

function Browser:showLibraryFoldersMenu()
    local books = self.config:getLibraryFolder("books")
    local audio = self.config:getLibraryFolder("audiobooks")
    local books_hidden = self.config:get("library_books_hidden") == true
    local audio_hidden = self.config:get("library_audio_hidden") == true
    local visible = self.config:get("library_show_folders") ~= false
    local target_dir = LibraryHook.getTargetDir(self.config)
    local active_fm_dir = LibraryHook.getCurrentFileManagerPath()
    local mismatch = active_fm_dir and active_fm_dir ~= "" and (target_dir == "" or not LibraryHook.pathsMatch(active_fm_dir, target_dir))
    local books_status = books and books.name or (books_hidden and _("Hidden") or _("Google Drive Books (Tap to pick)"))
    local audio_status = audio and audio.name or (audio_hidden and _("Hidden") or _("Google Drive Audiobooks (Tap to pick)"))
    local title_text = string.format(
        _("Library Tab Folders\nShown in: %s\nBooks: %s\nAudiobooks: %s"),
        target_dir ~= "" and target_dir or _("(Home folder)"),
        books_status,
        audio_status
    )
    if mismatch then
        title_text = title_text .. "\n" .. string.format(_("Active File Browser: %s"), active_fm_dir)
    end

    local buttons = {
        {
            {
                text = _("Show in Library Tab: ") .. (visible and _("ON") or _("OFF")),
                callback = function()
                    local dlg = self._lib_folders_dlg
                    UIManager:close(dlg)
                    local new_visible = not visible
                    self.config:set("library_show_folders", new_visible, true)
                    if new_visible and books_hidden and audio_hidden then
                        self.config:set("library_books_hidden", false, true)
                        self.config:set("library_audio_hidden", false, true)
                    end
                    self.config:flush()
                    LibraryHook.refreshFileManager()
                    self:showLibraryFoldersMenu()
                end,
            },
        },
        {
            {
                text = _("Select Books Folder from Drive…"),
                callback = function()
                    UIManager:close(self._lib_folders_dlg)
                    self:openFolderPicker("books")
                end,
            },
        },
        {
            {
                text = _("Books URL / ID…"),
                callback = function()
                    UIManager:close(self._lib_folders_dlg)
                    self:promptLibraryFolderLink("books")
                end,
            },
            {
                text = books and _("Clear Books") or _("Hide Books"),
                enabled = (books ~= nil) or (not books_hidden),
                callback = function()
                    UIManager:close(self._lib_folders_dlg)
                    self.config:clearLibraryFolder("books", true)
                    LibraryHook.refreshFileManager()
                    self:showLibraryFoldersMenu()
                end,
            },
        },
        {
            {
                text = _("Select Audiobooks Folder from Drive…"),
                callback = function()
                    UIManager:close(self._lib_folders_dlg)
                    self:openFolderPicker("audiobooks")
                end,
            },
        },
        {
            {
                text = _("Audiobooks URL / ID…"),
                callback = function()
                    UIManager:close(self._lib_folders_dlg)
                    self:promptLibraryFolderLink("audiobooks")
                end,
            },
            {
                text = audio and _("Clear Audio") or _("Hide Audio"),
                enabled = (audio ~= nil) or (not audio_hidden),
                callback = function()
                    UIManager:close(self._lib_folders_dlg)
                    self.config:clearLibraryFolder("audiobooks", true)
                    LibraryHook.refreshFileManager()
                    self:showLibraryFoldersMenu()
                end,
            },
        },
        {
            {
                text = _("Library Location: ") .. (Config.trim(self.config:get("library_mount_dir") or "") == "" and _("Home Folder") or target_dir),
                callback = function()
                    UIManager:close(self._lib_folders_dlg)
                    self:showLibraryLocationMenu()
                end,
            },
        },
    }
    if mismatch then
        table.insert(buttons, {
            {
                text = string.format(_("Show in Active Folder Now (%s)"), active_fm_dir),
                callback = function()
                    UIManager:close(self._lib_folders_dlg)
                    self.config:set("library_mount_dir", active_fm_dir)
                    LibraryHook.refreshFileManager()
                    self:showLibraryFoldersMenu()
                end,
            },
        })
    end
    self._lib_folders_dlg = ButtonDialog:new{
        title = title_text,
        buttons = buttons,
    }
    UIManager:show(self._lib_folders_dlg)
end

function Browser:showLibraryEntryDialog(item)
    if not item or not item._gds_library_kind then
        return
    end
    local kind = item._gds_library_kind
    local label = item._gds_folder_name or ((kind == "audiobooks") and _("Google Drive Audiobooks") or _("Google Drive Books"))
    local kind_desc = (kind == "audiobooks") and _("Google Drive Audiobooks Folder") or _("Google Drive Books Folder")
    local buttons = {
        {
            {
                text = _("Open Folder"),
                callback = function()
                    UIManager:close(self._lib_entry_dlg)
                    self:openLibraryFolder(kind)
                end,
            },
        },
    }
    if kind == "audiobooks" and self.audio_ui and self.audio_ui.engine:currentTrack() then
        table.insert(buttons, {
            {
                text = _("Now Playing"),
                callback = function()
                    UIManager:close(self._lib_entry_dlg)
                    self.audio_ui:showNowPlaying()
                end,
            },
        })
    end
    table.insert(buttons, {
        {
            text = _("Change Google Drive Folder…"),
            callback = function()
                UIManager:close(self._lib_entry_dlg)
                self:openFolderPicker(kind)
            end,
        },
    })
    table.insert(buttons, {
        {
            text = _("Manage Library Tab Folders…"),
            callback = function()
                UIManager:close(self._lib_entry_dlg)
                self:showLibraryFoldersMenu()
            end,
        },
    })
    table.insert(buttons, {
        {
            text = _("Remove from Library Tab"),
            callback = function()
                UIManager:close(self._lib_entry_dlg)
                self.config:clearLibraryFolder(kind, true)
                LibraryHook.refreshFileManager()
            end,
        },
    })
    self._lib_entry_dlg = ButtonDialog:new{
        title = label .. "\n" .. kind_desc,
        buttons = buttons,
    }
    UIManager:show(self._lib_entry_dlg)
end

function Browser:getDownloadDir()
    local custom = self.config and Config.trim(self.config:get("download_dir") or "") or ""
    if custom ~= "" then
        return LibraryHook.normalizePath(custom)
    end
    local lib_dir = LibraryHook.getTargetDir(self.config)
    if lib_dir ~= "" then
        return lib_dir
    end
    local data_dir = DataStorage and DataStorage.getDataDir and DataStorage:getDataDir() or ""
    if data_dir ~= "" then
        return LibraryHook.normalizePath(data_dir)
    end
    return "/mnt/us"
end

function Browser:getDownloadFilePath(item)
    local dir = self:getDownloadDir()
    local fallback_ext = (item and item.is_gdoc) and "epub" or (item and item.ext)
    local safe_name = RamBuffer.sanitizeFilename(item and item.name, fallback_ext)
    return dir .. "/" .. safe_name
end

function Browser:promptDownloadDir()
    local current = self:getDownloadDir()
    local dlg
    dlg = InputDialog:new{
        title = _("Book Download Folder"),
        description = _("Folder on device where downloaded books/text files are saved (blank = KOReader Home / Library folder). Audiobooks stay streaming-only."),
        input = Config.trim(self.config:get("download_dir") or "") ~= "" and current or "",
        input_hint = current,
        buttons = {
            {
                {
                    text = _("Cancel"),
                    id = "close",
                    callback = function()
                        UIManager:close(dlg)
                        self:showPreferencesMenu()
                    end,
                },
                {
                    text = _("Reset to Home"),
                    callback = function()
                        UIManager:close(dlg)
                        self.config:set("download_dir", "")
                        self:showPreferencesMenu()
                    end,
                },
                {
                    text = _("Save"),
                    is_enter_default = true,
                    callback = function()
                        local val = LibraryHook.normalizePath(dlg:getInputText())
                        UIManager:close(dlg)
                        self.config:set("download_dir", val)
                        self:showPreferencesMenu()
                    end,
                },
            },
        },
    }
    UIManager:show(dlg)
    dlg:onShowKeyboard()
end

--- Download a text/ebook file to device storage (never audiobooks).
function Browser:downloadBook(item, overwrite)
    if not DriveAPI.isDownloadableBook(item) then
        UIManager:show(InfoMessage:new{
            text = _("Only text/ebook files can be downloaded. Audiobooks remain streaming-only."),
            timeout = 3,
        })
        return false
    end

    local dest_dir = self:getDownloadDir()
    local dest_path = self:getDownloadFilePath(item)

    if not overwrite and lfs.attributes(dest_path, "mode") == "file" then
        self._overwrite_confirm = ConfirmBox:new{
            text = string.format(_("Book already exists on device:\n%s\n\nOverwrite with latest copy from Google Drive?"), dest_path),
            ok_text = _("Overwrite"),
            cancel_text = _("Cancel"),
            ok_callback = function()
                self:downloadBook(item, true)
            end,
        }
        UIManager:show(self._overwrite_confirm)
        return false
    end

    self:_runOnline(function()
        local ok_dir, dir_err = RamBuffer.ensureDir(dest_dir)
        if not ok_dir then
            UIManager:show(InfoMessage:new{
                text = _("Cannot create download folder:\n") .. tostring(dir_err),
            })
            return
        end

        local status_msg = InfoMessage:new{
            text = string.format(
                _("Downloading book to device…\n\n%s\n> %s"),
                item.name,
                dest_path
            ),
        }
        UIManager:show(status_msg)

        UIManager:nextTick(function()
            local eff_api = self:getEffectiveApi()
            local ok, bytes_or_err = eff_api:downloadBookToFile(item, dest_path)
            UIManager:close(status_msg)

            if not ok then
                UIManager:show(InfoMessage:new{
                    text = _("Book download failed:\n") .. tostring(bytes_or_err),
                })
                return
            end

            local pid = self.active_profile_id or (self.config and self.config.getActiveProfileId and self.config:getActiveProfileId()) or ""
            if self.config and self.config.trackDownloadedBook then
                self.config:trackDownloadedBook(dest_path, {
                    file_id = item.id,
                    file_name = item.name,
                    profile_id = pid,
                    mimeType = item.mimeType,
                    ext = item.ext,
                    size = tonumber(bytes_or_err) or item.size or 0,
                })
            end

            if self.progress then
                local orig_api = self.progress.api
                self.progress.api = eff_api
                local saved_pct = self.progress:getPercentFinished(item.id)
                if (saved_pct and saved_pct > 0) or self.config:get("sync_progress_to_drive") then
                    pcall(function()
                        self.progress:restoreBeforeOpen(item.id, dest_path)
                    end)
                end
                self.progress.api = orig_api
            end

            LibraryHook.refreshFileManager()
            self._last_download_path = dest_path
            self:_refreshMenuWidget()

            local open_dlg
            open_dlg = ConfirmBox:new{
                text = string.format(
                    _("Downloaded (%s):\n%s\n\nOpen book now?"),
                    RamBuffer.formatBytes(tonumber(bytes_or_err) or 0),
                    dest_path
                ),
                ok_text = _("Open Book"),
                cancel_text = _("Keep Browsing"),
                ok_callback = function()
                    self:close()
                    local ReaderUI = require("apps/reader/readerui")
                    local pending_frac = self.progress and self.progress.getPendingFraction
                        and self.progress:getPendingFraction(item.id) or nil
                    local after_open
                    if pending_frac then
                        after_open = function()
                            local ok_ev, Event = pcall(require, "ui/event")
                            local ui = ReaderUI.instance
                            if ok_ev and ui and ui.handleEvent then
                                pcall(function()
                                    ui:handleEvent(Event:new("GotoPercent", pending_frac * 100))
                                end)
                            end
                            self.progress:clearPendingFraction(item.id)
                        end
                    end
                    ReaderUI:showReader(dest_path, nil, nil, nil, after_open)
                end,
            }
            self._last_download_confirm = open_dlg
            UIManager:show(open_dlg)
        end)
    end)
    return true
end

function Browser:getUpdater()
    if not self.updater then
        local Updater = require("gds_updater")
        self.updater = Updater:new{
            config = self.config,
            api = self.api,
            plugin_dir = self.plugin_dir,
        }
    end
    return self.updater
end

function Browser:_restartKOReader()
    if UIManager.restartKOReader then
        local ok = pcall(function() UIManager:restartKOReader() end)
        if ok then
            return true
        end
    end
    local ok_ev, Event = pcall(require, "ui/event")
    if ok_ev and Event and UIManager.broadcastEvent then
        pcall(function() UIManager:broadcastEvent(Event:new("Restart")) end)
        return true
    end
    return false
end

function Browser:performPluginUpdate(info)
    if not info then
        return false
    end
    local updater = self:getUpdater()
    local status_msg = InfoMessage:new{
        text = string.format(
            _("Downloading & installing Google Drive Stream v%s…\n\n(Your credentials and Library folder choices are preserved.)"),
            tostring(info.latest_version or "")
        ),
    }
    UIManager:show(status_msg)

    UIManager:nextTick(function()
        local res, err = updater:installUpdate(info)
        UIManager:close(status_msg)

        if not res then
            UIManager:show(InfoMessage:new{
                text = _("Plugin update failed:\n") .. tostring(err),
            })
            return
        end

        local restart_dlg
        restart_dlg = ConfirmBox:new{
            text = string.format(
                _("Updated Google Drive Stream to v%s!\n\nRestart KOReader now to load the new version."),
                tostring(res.version or info.latest_version or "")
            ),
            ok_text = _("Restart KOReader"),
            cancel_text = _("Later"),
            ok_callback = function()
                self:_restartKOReader()
            end,
        }
        self._restart_confirm_dlg = restart_dlg
        UIManager:show(restart_dlg)
    end)
    return true
end

function Browser:checkForUpdates()
    self:_runOnline(function()
        local updater = self:getUpdater()
        local checking_msg = InfoMessage:new{
            text = string.format(
                _("Checking GitHub for updates…\n(Installed: v%s)"),
                updater:getInstalledVersion()
            ),
        }
        UIManager:show(checking_msg)

        UIManager:nextTick(function()
            local info, err = updater:checkForUpdate()
            UIManager:close(checking_msg)

            if not info then
                UIManager:show(InfoMessage:new{
                    text = _("Update check failed:\n") .. tostring(err),
                })
                return
            end

            self._last_update_info = info
            if info.has_update then
                local notes = (info.release_notes and info.release_notes ~= "")
                    and ("\n\n" .. info.release_notes)
                    or ""
                local dlg = ConfirmBox:new{
                    text = string.format(
                        _("Google Drive Stream update available!\n\nInstalled: v%s\nLatest: v%s%s\n\nDownload and install now?"),
                        tostring(info.current_version),
                        tostring(info.latest_version),
                        notes
                    ),
                    ok_text = _("Update Now"),
                    cancel_text = _("Later"),
                    ok_callback = function()
                        self:performPluginUpdate(info)
                    end,
                }
                self._update_confirm_dlg = dlg
                UIManager:show(dlg)
            else
                local dlg = ConfirmBox:new{
                    text = string.format(
                        _("Google Drive Stream is up to date.\n\nInstalled: v%s\nLatest release: v%s\n\nReinstall this version?"),
                        tostring(info.current_version),
                        tostring(info.latest_version)
                    ),
                    ok_text = string.format(_("Reinstall v%s"), tostring(info.latest_version)),
                    cancel_text = _("Close"),
                    ok_callback = function()
                        self:performPluginUpdate(info)
                    end,
                }
                self._update_confirm_dlg = dlg
                UIManager:show(dlg)
            end
        end)
    end)
    return true
end

--- Batch download unread/queued text ebooks in current folder (audiobooks are strictly skipped).
function Browser:batchDownloadBooks(max_count, items_override)
    local source_items = items_override or self.current_items or {}
    local candidates = {}
    local skipped = 0
    for _, item in ipairs(source_items) do
        if DriveAPI.isDownloadableBook(item) then
            if self:isBookDownloaded(item) then
                skipped = skipped + 1
            else
                local pct = self.progress and self.progress:getPercentFinished(item.id) or 0
                if max_count == nil or pct < 0.98 then
                    table.insert(candidates, item)
                end
            end
        end
    end

    if #candidates == 0 then
        UIManager:show(InfoMessage:new{
            text = skipped > 0
                and string.format(_("All %d ebooks in this folder are already downloaded."), skipped)
                or _("No downloadable ebooks found here. (Audiobooks remain streaming-only.)"),
            timeout = 3,
        })
        return false
    end

    if max_count and #candidates > max_count then
        local sliced = {}
        for i = 1, max_count do
            sliced[i] = candidates[i]
        end
        candidates = sliced
    end

    self:_runOnline(function()
        local dest_dir = self:getDownloadDir()
        local ok_dir, dir_err = RamBuffer.ensureDir(dest_dir)
        if not ok_dir then
            UIManager:show(InfoMessage:new{
                text = _("Cannot create download folder:\n") .. tostring(dir_err),
            })
            return
        end

        local status_msg = InfoMessage:new{
            text = string.format(_("Downloading %d ebook(s) to %s…"), #candidates, dest_dir),
        }
        UIManager:show(status_msg)

        UIManager:nextTick(function()
            local eff_api = self:getEffectiveApi()
            local pid = self.active_profile_id or (self.config and self.config.getActiveProfileId and self.config:getActiveProfileId()) or ""
            local downloaded, failed = 0, 0
            local last_err = nil
            for _, item in ipairs(candidates) do
                local dest_path = self:getDownloadFilePath(item)
                local ok, b_or_err = eff_api:downloadBookToFile(item, dest_path)
                if ok then
                    downloaded = downloaded + 1
                    if self.config and self.config.trackDownloadedBook then
                        self.config:trackDownloadedBook(dest_path, {
                            file_id = item.id,
                            file_name = item.name,
                            profile_id = pid,
                            mimeType = item.mimeType,
                            ext = item.ext,
                            size = tonumber(b_or_err) or item.size or 0,
                        })
                    end
                    if self.progress then
                        local orig_api = self.progress.api
                        self.progress.api = eff_api
                        pcall(function() self.progress:restoreBeforeOpen(item.id, dest_path) end)
                        self.progress.api = orig_api
                    end
                else
                    failed = failed + 1
                    last_err = b_or_err
                end
            end

            UIManager:close(status_msg)
            LibraryHook.refreshFileManager()
            if self.menu then
                self:_refreshMenuWidget()
            end

            self._last_batch_result = { downloaded = downloaded, skipped = skipped, failed = failed }
            local msg = string.format(_("Downloaded %d ebook(s) to:\n%s"), downloaded, dest_dir)
            if skipped > 0 then
                msg = msg .. "\n" .. string.format(_("Skipped already on device: %d"), skipped)
            end
            if failed > 0 then
                msg = msg .. "\n" .. string.format(_("Failed: %d (%s)"), failed, tostring(last_err or "?"))
            end
            UIManager:show(InfoMessage:new{ text = msg, timeout = 4 })
        end)
    end)
    return true
end

function Browser:exportBookHighlights(item, local_doc_path)
    if not item or not item.id or not self.progress then
        return false
    end
    local eff_api = self:getEffectiveApi()
    local orig_api = self.progress.api
    self.progress.api = eff_api

    local folder_parent = self.stack and self.stack[#self.stack] and self.stack[#self.stack].id or nil
    local res, err = self.progress:exportHighlights(item.id, local_doc_path, item.name, {
        dest_dir = self:getDownloadDir(),
        drive_folder_id = folder_parent,
    })
    self.progress.api = orig_api

    if not res then
        UIManager:show(InfoMessage:new{ text = tostring(err), timeout = 3 })
        return false
    end
    self._last_highlights_export = res
    local lines = {
        string.format(_("Exported %d highlight(s) / note(s):"), res.count),
    }
    if res.local_path then
        table.insert(lines, _("Local file: ") .. res.local_path)
    end
    if res.appdata_synced then
        table.insert(lines, _("Synced to Drive AppData +"))
    end
    if res.drive_file then
        table.insert(lines, _("Uploaded Markdown to Drive folder +"))
    end
    LibraryHook.refreshFileManager()
    UIManager:show(InfoMessage:new{ text = table.concat(lines, "\n"), timeout = 4 })
    return true
end

function Browser:syncOfflineProgressNow()
    if not self.progress then
        return false
    end
    self:_runOnline(function()
        local res = self.progress:syncAllDownloadedBooks(self.config, function(pid)
            return self:getApiForProfile(pid)
        end)
        local reading_synced = tonumber(res.synced) or 0
        if self.config:get("sync_progress_to_drive") and self.progress.syncReadingIndex then
            pcall(function() self.progress:syncReadingIndex() end)
        end
        local audio_synced = 0
        if self.config:get("sync_progress_to_drive") then
            if self.progress.pullAudioIndex then
                pcall(function() self.progress:pullAudioIndex() end)
            end
            for _, entry in ipairs(self.config:listRecentAudio() or {}) do
                local ok = self.progress:syncAudioProgress(entry.key, entry.rec, { skip_index = true })
                if ok then
                    audio_synced = audio_synced + 1
                end
            end
            if self.progress.syncAudioIndex then
                self.progress:syncAudioIndex()
            end
        end
        self._last_sync_result = { books = reading_synced, audio = audio_synced }
        UIManager:show(InfoMessage:new{
            text = string.format(
                _("Cross-device sync complete:\n• Ebooks synced: %d\n• Audiobooks synced: %d"),
                reading_synced,
                audio_synced
            ),
            timeout = 3,
        })
    end)
    return true
end

function Browser:showProfilesMenu()
    local list = self.config:listProfiles()
    local cur_id = self.config:getActiveProfileId()
    local cur_p = self.config:getProfile(cur_id)
    local buttons = {}
    for _, p in ipairs(list) do
        local prof = self.config:getProfile(p.id) or {}
        local prov = p.provider or prof.provider or Config.PROVIDERS.GDRIVE
        local prov_name = Config.getProviderDisplayName(prov)
        local badge = p.is_active and "+ " or ""
        local mode_str = (prov == Config.PROVIDERS.WEBDAV or p.auth_mode == Config.AUTH_MODES.WEBDAV) and "WebDAV"
            or ((p.auth_mode == Config.AUTH_MODES.API_KEY) and "API Key" or "OAuth")
        local cfg_str = p.is_configured and (prov_name .. " · " .. mode_str) or (prov_name .. " · " .. _("Not connected"))
        local _, def_root_name = Config.defaultRootForProvider(prov)
        table.insert(buttons, {
            {
                text = string.format("%s%s (%s · %s)", badge, p.name, cfg_str, p.root_folder_name or def_root_name),
                callback = function()
                    UIManager:close(self._profiles_dlg)
                    self.config:switchProfile(p.id)
                    self:invalidateFolderCache()
                    self.active_profile_id = nil
                    self.stack = {}
                    LibraryHook.refreshFileManager()
                    UIManager:show(InfoMessage:new{
                        text = string.format(_("Switched active profile to:\n%s (%s)"), p.name, prov_name),
                        timeout = 2,
                    })
                    if self.menu then
                        self:open()
                    end
                end,
            },
        })
    end
    local function openCreateProfileDialog(chosen_provider)
        local prov_name = Config.getProviderDisplayName(chosen_provider)
        local idlg
        idlg = InputDialog:new{
            title = string.format(_("New %s Profile"), prov_name),
            description = string.format(_("Name this %s source (e.g. Personal %s, Audiobooks, Family Library):"), prov_name, prov_name),
            input = "",
            buttons = {
                {
                    {
                        text = _("Cancel"),
                        id = "close",
                        callback = function() UIManager:close(idlg) end,
                    },
                    {
                        text = _("Create"),
                        is_enter_default = true,
                        callback = function()
                            local name = idlg:getInputText()
                            UIManager:close(idlg)
                            self.config:createProfile(name, chosen_provider)
                            self:invalidateFolderCache()
                            self.stack = {}
                            if chosen_provider == Config.PROVIDERS.WEBDAV then
                                self:promptWebDavSetup()
                            else
                                self:showSetupMenu()
                            end
                        end,
                    },
                },
            },
        }
        UIManager:show(idlg)
        idlg:onShowKeyboard()
    end
    table.insert(buttons, {
        {
            text = _("+ Add New Cloud Profile / Account…"),
            callback = function()
                UIManager:close(self._profiles_dlg)
                local prov_dlg
                prov_dlg = ButtonDialog:new{
                    title = _("Choose Cloud Storage Provider"),
                    buttons = {
                        {
                            {
                                text = _("Google Drive"),
                                callback = function()
                                    UIManager:close(prov_dlg)
                                    openCreateProfileDialog(Config.PROVIDERS.GDRIVE)
                                end,
                            },
                            {
                                text = _("Dropbox"),
                                callback = function()
                                    UIManager:close(prov_dlg)
                                    openCreateProfileDialog(Config.PROVIDERS.DROPBOX)
                                end,
                            },
                        },
                        {
                            {
                                text = _("OneDrive"),
                                callback = function()
                                    UIManager:close(prov_dlg)
                                    openCreateProfileDialog(Config.PROVIDERS.ONEDRIVE)
                                end,
                            },
                            {
                                text = _("WebDAV / Nextcloud"),
                                callback = function()
                                    UIManager:close(prov_dlg)
                                    openCreateProfileDialog(Config.PROVIDERS.WEBDAV)
                                end,
                            },
                        },
                        {
                            {
                                text = _("Cancel"),
                                callback = function() UIManager:close(prov_dlg) end,
                            },
                        },
                    },
                }
                UIManager:show(prov_dlg)
            end,
        },
    })
    if cur_p then
        table.insert(buttons, {
            {
                text = _("Rename Current Profile…"),
                callback = function()
                    UIManager:close(self._profiles_dlg)
                    local idlg
                    idlg = InputDialog:new{
                        title = _("Rename Profile"),
                        input = cur_p.name or "",
                        buttons = {
                            {
                                { text = _("Cancel"), id = "close", callback = function() UIManager:close(idlg) end },
                                {
                                    text = _("Save"),
                                    is_enter_default = true,
                                    callback = function()
                                        self.config:renameProfile(cur_id, idlg:getInputText())
                                        UIManager:close(idlg)
                                        LibraryHook.refreshFileManager()
                                        self:showProfilesMenu()
                                    end,
                                },
                            },
                        },
                    }
                    UIManager:show(idlg)
                    idlg:onShowKeyboard()
                end,
            },
            {
                text = _("Delete Profile"),
                enabled = #list > 1,
                callback = function()
                    UIManager:close(self._profiles_dlg)
                    self.config:deleteProfile(cur_id)
                    self:invalidateFolderCache()
                    self.stack = {}
                    LibraryHook.refreshFileManager()
                    self:showProfilesMenu()
                end,
            },
        })
    end
    self._profiles_dlg = ButtonDialog:new{
        title = string.format(_("Cloud Profiles / Sources\nActive: %s (%s)"),
            cur_p and cur_p.name or cur_id,
            Config.getProviderDisplayName(cur_p and cur_p.provider)),
        buttons = buttons,
    }
    UIManager:show(self._profiles_dlg)
    return self._profiles_dlg
end

return Browser
