-- Automated LuaJIT 2.1 test suite for gdrivestream.koplugin
-- Exercises Config, RamBuffer, DriveAPI, ProgressStore, WebSetup, Browser, and main.lua
-- using lightweight KOReader mocks + real filesystem operations in a temporary test sandbox.

local plugin_dir = arg[1] or "gdrivestream.koplugin"
package.path = plugin_dir .. "/?.lua;" .. package.path

local function assert_eq(actual, expected, msg)
    if actual ~= expected then
        error(string.format("ASSERT_EQ FAILED (%s): expected %s, got %s",
            tostring(msg or ""), tostring(expected), tostring(actual)), 2)
    end
end

local function assert_true(val, msg)
    if not val then
        error("ASSERT_TRUE FAILED: " .. tostring(msg or ""), 2)
    end
end

local function assert_false(val, msg)
    if val then
        error("ASSERT_FALSE FAILED: " .. tostring(msg or ""), 2)
    end
end

-- Create isolated temporary directories for settings & RAM mock
local test_root = "/tmp/gds_test_suite_" .. tostring(os.time()) .. "_" .. tostring(math.random(1000, 9999))
os.execute("rm -rf '" .. test_root .. "' && mkdir -p '" .. test_root .. "/settings' '" .. test_root .. "/data'")

-- Pure Lua minimal JSON encode/decode sufficient for unit tests
local MockJSON = {}
local function escape_json_str(s)
    return '"' .. tostring(s):gsub('\\', '\\\\'):gsub('"', '\\"'):gsub('\n', '\\n'):gsub('\r', '\\r'):gsub('\t', '\\t') .. '"'
end

function MockJSON.encode(val)
    local t = type(val)
    if t == "nil" then return "null" end
    if t == "boolean" then return val and "true" or "false" end
    if t == "number" then return tostring(val) end
    if t == "string" then return escape_json_str(val) end
    if t == "table" then
        local is_arr = true
        local max_i = 0
        for k in pairs(val) do
            if type(k) ~= "number" or k < 1 or math.floor(k) ~= k then
                is_arr = false
                break
            end
            if k > max_i then max_i = k end
        end
        if is_arr and max_i > 0 then
            local out = {}
            for i = 1, max_i do
                out[i] = MockJSON.encode(val[i])
            end
            return "[" .. table.concat(out, ",") .. "]"
        else
            local out = {}
            for k, v in pairs(val) do
                table.insert(out, escape_json_str(k) .. ":" .. MockJSON.encode(v))
            end
            return "{" .. table.concat(out, ",") .. "}"
        end
    end
    error("Unsupported JSON type: " .. t)
end

function MockJSON.decode(str)
    local pos = 1
    local len = #str
    local function skip_ws()
        while pos <= len and str:sub(pos, pos):match("%s") do
            pos = pos + 1
        end
    end
    local parse_value
    local function parse_string()
        assert(str:sub(pos, pos) == '"', "Expected quote")
        pos = pos + 1
        local out = {}
        while pos <= len do
            local c = str:sub(pos, pos)
            if c == '"' then
                pos = pos + 1
                return table.concat(out)
            elseif c == "\\" then
                pos = pos + 1
                local esc = str:sub(pos, pos)
                if esc == "n" then table.insert(out, "\n")
                elseif esc == "r" then table.insert(out, "\r")
                elseif esc == "t" then table.insert(out, "\t")
                else table.insert(out, esc) end
                pos = pos + 1
            else
                table.insert(out, c)
                pos = pos + 1
            end
        end
        error("Unterminated string")
    end
    local function parse_number()
        local s = str:match("^%-?%d+%.?%d*[eE]?[%+%-]?%d*", pos)
        assert(s and #s > 0, "Invalid number")
        pos = pos + #s
        return tonumber(s)
    end
    local function parse_array()
        pos = pos + 1
        local arr = {}
        skip_ws()
        if str:sub(pos, pos) == "]" then
            pos = pos + 1
            return arr
        end
        while true do
            skip_ws()
            table.insert(arr, parse_value())
            skip_ws()
            local c = str:sub(pos, pos)
            if c == "]" then
                pos = pos + 1
                return arr
            end
            assert(c == ",", "Expected ',' in array")
            pos = pos + 1
        end
    end
    local function parse_object()
        pos = pos + 1
        local obj = {}
        skip_ws()
        if str:sub(pos, pos) == "}" then
            pos = pos + 1
            return obj
        end
        while true do
            skip_ws()
            local k = parse_string()
            skip_ws()
            assert(str:sub(pos, pos) == ":", "Expected ':' in object")
            pos = pos + 1
            skip_ws()
            obj[k] = parse_value()
            skip_ws()
            local c = str:sub(pos, pos)
            if c == "}" then
                pos = pos + 1
                return obj
            end
            assert(c == ",", "Expected ',' in object")
            pos = pos + 1
        end
    end
    parse_value = function()
        skip_ws()
        local c = str:sub(pos, pos)
        if c == '"' then return parse_string()
        elseif c == "{" then return parse_object()
        elseif c == "[" then return parse_array()
        elseif str:sub(pos, pos + 3) == "true" then pos = pos + 4; return true
        elseif str:sub(pos, pos + 4) == "false" then pos = pos + 5; return false
        elseif str:sub(pos, pos + 3) == "null" then pos = pos + 4; return nil
        else return parse_number() end
    end
    local res = parse_value()
    return res
end

-- Pure Lua minimal serializer for LuaSettings mock
local function serialize_lua(val, indent)
    indent = indent or ""
    local t = type(val)
    if t == "string" then return string.format("%q", val)
    elseif t == "number" or t == "boolean" then return tostring(val)
    elseif t == "nil" then return "nil"
    elseif t == "table" then
        local parts = { "{\n" }
        for k, v in pairs(val) do
            local ks = type(k) == "string" and ("[" .. string.format("%q", k) .. "]") or ("[" .. tostring(k) .. "]")
            table.insert(parts, indent .. "  " .. ks .. " = " .. serialize_lua(v, indent .. "  ") .. ",\n")
        end
        table.insert(parts, indent .. "}")
        return table.concat(parts)
    end
    return "nil"
end

-- Mock filesystem (libs/libkoreader-lfs) using POSIX commands + io
local MockLFS = {}
function MockLFS.attributes(path, field)
    if not path then return nil end
    local p = io.popen("stat -c '%F|%s' '" .. tostring(path):gsub("'", "'\\''") .. "' 2>/dev/null", "r")
    if not p then return nil end
    local out = p:read("*a")
    p:close()
    if not out or out == "" then return nil end
    local ftype, sz = out:match("^([^|]+)|(%d+)")
    if not ftype then return nil end
    local mode = "file"
    if ftype:find("directory", 1, true) then mode = "directory"
    elseif ftype:find("link", 1, true) then mode = "link" end
    local attr = { mode = mode, size = tonumber(sz) or 0 }
    if field then return attr[field] end
    return attr
end
function MockLFS.mkdir(path)
    local rc = os.execute("mkdir -p '" .. tostring(path):gsub("'", "'\\''") .. "' 2>/dev/null")
    return rc == 0 or rc == true
end
function MockLFS.rmdir(path)
    local rc = os.execute("rmdir '" .. tostring(path):gsub("'", "'\\''") .. "' 2>/dev/null")
    return rc == 0 or rc == true
end
function MockLFS.dir(path)
    local p = io.popen("ls -a '" .. tostring(path):gsub("'", "'\\''") .. "' 2>/dev/null", "r")
    local entries = {}
    if p then
        for line in p:lines() do
            table.insert(entries, line)
        end
        p:close()
    end
    local idx = 0
    return function()
        idx = idx + 1
        return entries[idx]
    end
end

-- Mock KOReader core modules
local next_ticks = {}
local shown_widgets = {}
local history_removed = {}
local opened_reader_paths = {}
local docsettings_store = {}
local purged_sidecars = {}

local function flush_next_ticks()
    local guard = 0
    while #next_ticks > 0 and guard < 20 do
        guard = guard + 1
        local fn = table.remove(next_ticks, 1)
        fn()
    end
end

package.preload["gettext"] = function() return function(s) return s end end
package.preload["logger"] = function()
    return { dbg = function() end, info = function() end, warn = function() end, err = function() end }
end
package.preload["rapidjson"] = function() return MockJSON end
package.preload["libs/libkoreader-lfs"] = function() return MockLFS end
package.preload["datastorage"] = function()
    return {
        getSettingsDir = function() return test_root .. "/settings" end,
        getDataDir = function() return test_root .. "/data" end,
    }
end
package.preload["luasettings"] = function()
    local LS = {}
    function LS:open(path)
        local data = {}
        local fh = io.open(path, "r")
        if fh then
            local raw = fh:read("*a")
            fh:close()
            local chunk = loadstring(raw)
            if chunk then
                local ok, res = pcall(chunk)
                if ok and type(res) == "table" then data = res end
            end
        end
        local obj = { path = path, data = data }
        function obj:readSetting(k) return self.data[k] end
        function obj:saveSetting(k, v) self.data[k] = v end
        function obj:flush()
            local f = assert(io.open(self.path, "w"))
            f:write("return " .. serialize_lua(self.data) .. "\n")
            f:close()
        end
        return obj
    end
    return LS
end
package.preload["readhistory"] = function()
    return {
        removeItemByPath = function(_, p) table.insert(history_removed, p) end,
    }
end
package.preload["docsettings"] = function()
    local DS = {}
    function DS:open(path)
        if not docsettings_store[path] then
            docsettings_store[path] = {}
        end
        local obj = { data = docsettings_store[path] }
        function obj:saveSetting(k, v) self.data[k] = v end
        function obj:flush() end
        return obj
    end
    function DS:purgeSidecar(path)
        docsettings_store[path] = nil
        table.insert(purged_sidecars, path)
    end
    return DS
end
package.preload["ltn12"] = function()
    return {
        source = {
            string = function(s)
                local sent = false
                return function()
                    if sent then return nil end
                    sent = true
                    return s
                end
            end,
        },
        sink = {
            table = function(t)
                t = t or {}
                return function(chunk)
                    if chunk then table.insert(t, chunk) end
                    return 1
                end, t
            end,
        },
    }
end
package.preload["ui/uimanager"] = function()
    return {
        show = function(_, w) table.insert(shown_widgets, w) end,
        close = function(_, w) w._closed = true end,
        nextTick = function(_, fn) table.insert(next_ticks, fn) end,
        scheduleIn = function(_, _, fn) table.insert(next_ticks, fn) end,
        unschedule = function() end,
    }
end
package.preload["device"] = function()
    return { screen = { getWidth = function() return 1072 end, getHeight = function() return 1448 end } }
end
package.preload["ui/network/manager"] = function()
    return { runWhenOnline = function(_, fn) fn() end }
end
package.preload["dispatcher"] = function()
    return { registered = {}, registerAction = function(self, id, spec) self.registered[id] = spec end }
end
local function make_widget_class()
    local C = {}
    function C:extend(sub)
        sub = sub or {}
        setmetatable(sub, { __index = self })
        return sub
    end
    function C:new(o)
        o = o or {}
        setmetatable(o, { __index = self })
        if o.init then o:init() end
        return o
    end
    return C
end
package.preload["ui/widget/container/widgetcontainer"] = make_widget_class
package.preload["ui/widget/infomessage"] = make_widget_class
package.preload["ui/widget/buttondialog"] = make_widget_class
package.preload["ui/widget/confirmbox"] = make_widget_class
package.preload["ui/widget/inputdialog"] = function()
    local C = make_widget_class()
    function C:getInputText() return self.input or "" end
    function C:onShowKeyboard() end
    return C
end
package.preload["ui/widget/multiinputdialog"] = function()
    local C = make_widget_class()
    function C:getFields()
        local out = {}
        for i, f in ipairs(self.fields or {}) do out[i] = f.text or "" end
        return out
    end
    function C:onShowKeyboard() end
    return C
end
package.preload["ui/widget/menu"] = function()
    local C = make_widget_class()
    function C:switchItemTable(title, items, _, _, subtitle)
        self.title = title
        self.item_table = items
        self.subtitle = subtitle
    end
    return C
end
local MockReaderUI = {
    instance = nil,
    showReader = function(self, path)
        table.insert(opened_reader_paths, path)
        self.instance = { document = { file = path } }
    end,
}
package.preload["apps/reader/readerui"] = function() return MockReaderUI end

--------------------------------------------------------------------------------
-- TEST 1: Config & Folder URL parsing
--------------------------------------------------------------------------------
print("[TEST 1] Config & Folder URL parsing")
local Config = require("gds_config")
assert_eq(Config.parseFolderId(""), "root", "empty -> root")
assert_eq(Config.parseFolderId("root"), "root", "root -> root")
assert_eq(Config.parseFolderId("https://drive.google.com/drive/folders/1AbCdEfGhIjKlMnOpQrS?usp=sharing"), "1AbCdEfGhIjKlMnOpQrS", "folder URL")
assert_eq(Config.parseFolderId("https://drive.google.com/drive/u/0/folders/1XyZ9876543210_-ab"), "1XyZ9876543210_-ab", "u/0 folder URL")
assert_eq(Config.parseFolderId("https://drive.google.com/open?id=1OpenIdExample12345"), "1OpenIdExample12345", "open?id URL")
assert_eq(Config.parseFolderId("1RawFolderIdExample99"), "1RawFolderIdExample99", "raw ID")
local bad_id, bad_err = Config.parseFolderId("not a valid folder!!")
assert_eq(bad_id, nil, "invalid folder rejected")
assert_true(bad_err ~= nil, "invalid folder returns error")

local cfg = Config:new()
assert_false(cfg:isConfigured(), "fresh config not configured")

-- Import nested Google Cloud credentials JSON
local auth_json_path = test_root .. "/settings/gdrivestream_auth.json"
local fh = assert(io.open(auth_json_path, "w"))
fh:write(MockJSON.encode({
    installed = { client_id = "cid-123.apps.googleusercontent.com", client_secret = "sec-456" },
    refresh_token = "1//refresh-xyz",
    folder_url = "https://drive.google.com/drive/folders/1MyBooksFolder99999?usp=sharing",
}))
fh:close()

local imp_ok, imp_path = cfg:importCredentialsFromDisk(plugin_dir)
assert_true(imp_ok, "importCredentialsFromDisk succeeded")
assert_eq(imp_path, auth_json_path, "imported exact file")
assert_true(cfg:isConfigured(), "configured after import")
assert_eq(cfg:get("client_id"), "cid-123.apps.googleusercontent.com", "nested client_id extracted")
assert_eq(cfg:get("root_folder_id"), "1MyBooksFolder99999", "folder_url parsed")
os.remove(auth_json_path)

--------------------------------------------------------------------------------
-- TEST 2: RamBuffer strict tmpfs verification, BusyBox df parsing & byte-capped sink
--------------------------------------------------------------------------------
print("[TEST 2] RamBuffer tmpfs verification, df parsing & byte-capped streaming")
local RamBuffer = require("gds_ram_buffer")

-- Verify mount matching rejects ext4 flash and accepts tmpfs
local fake_mounts_flash_only = {
    { mountpoint = "/", fstype = "ext4" },
    { mountpoint = "/mnt/us", fstype = "vfat" },
}
local dir_fail, is_ram_fail = RamBuffer.detectBaseDir(true, { mounts = fake_mounts_flash_only, candidates = { "/tmp" } })
assert_eq(dir_fail, nil, "strict RAM-only refuses non-tmpfs /tmp")
assert_false(is_ram_fail, "not ram backed")

local fake_mounts_kindle = {
    { mountpoint = "/", fstype = "ext4" },
    { mountpoint = "/mnt/us", fstype = "vfat" },
    { mountpoint = "/tmp", fstype = "tmpfs" },
}
local dir_ok, is_ram_ok, fstype_ok = RamBuffer.detectBaseDir(true, { mounts = fake_mounts_kindle, candidates = { "/tmp" } })
assert_true(dir_ok ~= nil and dir_ok:find("/tmp/gdrivestream_ram", 1, true) ~= nil, "strict RAM-only accepts tmpfs /tmp")
assert_true(is_ram_ok, "is_ram_backed true")
assert_eq(fstype_ok, "tmpfs", "fstype tmpfs")

-- Verify df parsing (standard single-line AND wrapped 2-line BusyBox Kindle output)
local t1, u1, a1 = RamBuffer.parseDfOutput(
    "Filesystem 1024-blocks Used Available Capacity Mounted on\n" ..
    "tmpfs 65536 4096 61440 7% /tmp\n"
)
assert_eq(t1, 65536 * 1024, "df total")
assert_eq(u1, 4096 * 1024, "df used")
assert_eq(a1, 61440 * 1024, "df avail")

local t2, u2, a2 = RamBuffer.parseDfOutput(
    "Filesystem 1K-blocks Used Available Use% Mounted on\n" ..
    "very-long-kindle-tmpfs-device-name\n" ..
    "        32768 2048 30720 6% /tmp\n"
)
assert_eq(t2, 32768 * 1024, "busybox wrapped df total")
assert_eq(a2, 30720 * 1024, "busybox wrapped df avail")

-- Verify byte-capped sink writes cleanly within cap and aborts+deletes on overflow
local test_sink_path = dir_ok .. "/cap_test.epub"
local sink, tracker = RamBuffer.createCappedFileSink(test_sink_path, 10)
assert_true(sink ~= nil, "sink created")
assert_eq(sink("12345"), 1, "chunk 1 ok")
local ok2, err2 = sink("678901") -- total 11 > cap 10
assert_eq(ok2, nil, "chunk 2 rejected over cap")
assert_true(err2:find("RAM buffer limit", 1, true) ~= nil, "cap error message")
assert_eq(MockLFS.attributes(test_sink_path), nil, "partial file deleted immediately on cap overflow")

--------------------------------------------------------------------------------
-- TEST 3: DriveAPI OAuth refresh, 401 retry, folder listing, redirect stripping & RAM stream
--------------------------------------------------------------------------------
print("[TEST 3] DriveAPI OAuth refresh, listing, redirects & RAM streaming")
local DriveAPI = require("gds_api")

local http_calls = {}
local token_refresh_count = 0
local first_list_401 = true

local api = DriveAPI:new(cfg, {
    now_fn = function() return 1000000 end,
    http_request = function(req)
        table.insert(http_calls, req)

        -- OAuth token endpoint
        if req.url == DriveAPI.DEFAULT_TOKEN_URL then
            token_refresh_count = token_refresh_count + 1
            local body = MockJSON.encode({
                access_token = "fresh-token-" .. tostring(token_refresh_count),
                expires_in = 3600,
            })
            req.sink(body)
            req.sink(nil)
            return 1, 200, {}
        end

        -- List folder endpoint (simulate expired token 401 on very first call!)
        if req.url:find("/files?", 1, true) then
            if first_list_401 then
                first_list_401 = false
                req.sink('{"error":{"message":"Invalid Credentials"}}')
                req.sink(nil)
                return 1, 401, {}
            end
            assert_eq(req.headers["Authorization"], "Bearer fresh-token-2", "retried with refreshed token")
            local body = MockJSON.encode({
                files = {
                    { id = "folder1", name = "Sci-Fi", mimeType = DriveAPI.FOLDER_MIME },
                    { id = "book1", name = "Dune.epub", mimeType = "application/epub+zip", size = "12" },
                    { id = "doc1", name = "Reading Notes", mimeType = DriveAPI.GDOC_MIME },
                    {
                        id = "short1",
                        name = "Shortcut Book.pdf",
                        mimeType = DriveAPI.SHORTCUT_MIME,
                        shortcutDetails = { targetId = "realPdf99", targetMimeType = "application/pdf" },
                    },
                    { id = "ignore1", name = "photo.jpg", mimeType = "image/jpeg", size = "5000" },
                },
            })
            req.sink(body)
            req.sink(nil)
            return 1, 200, {}
        end

        -- Stream binary EPUB with 302 redirect to cross-host googleusercontent.com
        if req.url:find("/files/book1?", 1, true) then
            req.sink("<html>302 redirect body that must NOT corrupt book</html>")
            req.sink(nil)
            return 1, 302, { Location = "https://doc-00-docs.googleusercontent.com/signed-book1" }
        end
        if req.url == "https://doc-00-docs.googleusercontent.com/signed-book1" then
            -- Authorization header MUST NOT be leaked to cross-host signed URL
            assert_eq(req.headers["Authorization"], nil, "Authorization stripped on cross-host redirect")
            req.sink("PK\003\004EPUBDATA")
            req.sink(nil)
            return 1, 200, { ["Content-Length"] = "12" }
        end

        -- Stream Google Doc exported as EPUB
        if req.url:find("/files/doc1/export", 1, true) then
            assert_true(req.url:find("application%2Fepub%2Bzip", 1, true) ~= nil, "exports gdoc as epub")
            req.sink("GDOC_EPUB_BYTES")
            req.sink(nil)
            return 1, 200, {}
        end

        return nil, "unexpected URL: " .. tostring(req.url)
    end,
})

local listed, list_err = api:listFolder("1MyBooksFolder99999")
assert_eq(list_err, nil, "listFolder succeeded after 401 auto-refresh")
assert_eq(#listed.items, 4, "jpg filtered out; folder + epub + gdoc + shortcut kept")
assert_eq(listed.items[1].is_folder, true, "folder flagged")
assert_eq(listed.items[3].is_gdoc, true, "gdoc flagged")
assert_eq(listed.items[3].ext, "epub", "gdoc ext epub")
assert_eq(listed.items[4].id, "realPdf99", "shortcut targetId resolved")

-- Stream book1 through 302 redirect into RAM tmpfs
local session = assert(RamBuffer.prepareSession(listed.items[2], cfg))
local sok, sbytes = api:streamFileToRam(listed.items[2], session.ram_path, 1024 * 1024)
assert_true(sok, "streamFileToRam succeeded")
assert_eq(sbytes, 12, "exact 12 bytes written")
local bfh = assert(io.open(session.ram_path, "rb"))
assert_eq(bfh:read("*a"), "PK\003\004EPUBDATA", "302 body discarded, exact EPUB bytes in RAM")
bfh:close()

-- Stream Google Doc export as EPUB into RAM tmpfs (automatically purges book1!)
local gdoc_session = assert(RamBuffer.prepareSession(listed.items[3], cfg))
assert_eq(MockLFS.attributes(session.ram_path), nil, "previous RAM book purged before streaming next book")
assert_true(gdoc_session.ram_path:sub(-5) == ".epub", "gdoc RAM file gets .epub extension")
local gok, gbytes = api:streamFileToRam(listed.items[3], gdoc_session.ram_path, 1024 * 1024)
assert_true(gok and gbytes == 15, "gdoc exported to RAM")

--------------------------------------------------------------------------------
-- TEST 4: ProgressStore + Full Plugin Lifecycle (Stream -> Read -> Close -> Auto-Purge!)
--------------------------------------------------------------------------------
print("[TEST 4] ProgressStore & full Main/Browser stream-to-close auto-purge lifecycle")
local ProgressStore = require("gds_progress")
local progress = ProgressStore:new(cfg, api)

-- Simulate user reading gdoc_session to 64% with a bookmark
docsettings_store[gdoc_session.ram_path] = {
    last_xpointer = "/body/DocFragment[5]/p[12]",
    percent_finished = 0.64,
    annotations = { { chapter = "Ch 2", text = "Great quote" } },
    some_junk_path_field = "/tmp/should_not_persist",
}
local pct = progress:captureOnClose(gdoc_session.file_id, gdoc_session.ram_path, gdoc_session.file_name)
assert_eq(pct, 0.64, "captured 64% progress")

-- Purge RAM + sidecar completely
progress:purgeEphemeralSidecar(gdoc_session.ram_path)
RamBuffer.purgeSession(gdoc_session.ram_path)
assert_eq(MockLFS.attributes(gdoc_session.ram_path), nil, "RAM book deleted")
assert_eq(docsettings_store[gdoc_session.ram_path], nil, "ephemeral sidecar purged")

-- Re-stream same file_id and verify progress restores cleanly
local gdoc_session2 = assert(RamBuffer.prepareSession(listed.items[3], cfg))
assert_true(progress:restoreBeforeOpen(gdoc_session2.file_id, gdoc_session2.ram_path), "progress restored")
assert_eq(docsettings_store[gdoc_session2.ram_path].last_xpointer, "/body/DocFragment[5]/p[12]", "xpointer restored")
assert_eq(docsettings_store[gdoc_session2.ram_path].percent_finished, 0.64, "percent restored")
assert_eq(docsettings_store[gdoc_session2.ram_path].some_junk_path_field, nil, "unlisted junk keys not persisted")

-- Full main.lua plugin lifecycle test
local GDriveStream = require("main")
local menu_items = {}
local plugin = GDriveStream:new{
    path = plugin_dir,
    ui = {
        menu = {
            registerToMainMenu = function(_, p) p:addToMainMenu(menu_items) end,
        },
        document = { file = gdoc_session2.ram_path },
    },
}
assert_true(menu_items.gdrive_stream ~= nil, "registered Tools -> Google Drive Stream menu")
assert_eq(menu_items.gdrive_stream.sorting_hint, "tools", "menu in tools tab")

-- Write dummy file at gdoc_session2.ram_path so we can assert onCloseDocument deletes it
local dfh = assert(io.open(gdoc_session2.ram_path, "wb"))
dfh:write("TEMP_STREAM_DATA")
dfh:close()
RamBuffer.setActiveSession(gdoc_session2)
cfg:set("reopen_browser_on_close", false)

-- Fire onCloseDocument!
MockReaderUI.instance = nil
plugin:onCloseDocument()
flush_next_ticks()

assert_eq(MockLFS.attributes(gdoc_session2.ram_path), nil, "onCloseDocument auto-purged RAM book file!")
assert_eq(RamBuffer.getActiveSession(), nil, "active session cleared on close")
assert_true(#history_removed >= 1, "ephemeral /tmp path scrubbed from KOReader ReadHistory")

--------------------------------------------------------------------------------
-- TEST 5: WebSetup Portal PIN security & JSON/Form config save
--------------------------------------------------------------------------------
print("[TEST 5] WebSetup Portal PIN check & credential push")
local WebSetup = require("gds_web_setup")
local saved_callback_fired = false
local ws = WebSetup:new(cfg, function() saved_callback_fired = true end)

-- Reject missing PIN
local st403 = ws:_handleRequest("GET", "/", {}, "")
assert_eq(st403, "403 Forbidden", "rejects request without PIN")

-- Accept valid PIN GET
local st200, ctype, html = ws:_handleRequest("GET", "/?pin=" .. ws.pin, {}, "")
assert_eq(st200, "200 OK", "serves setup HTML with valid PIN")
assert_true(html:find("Google Drive Stream for KOReader", 1, true) ~= nil, "HTML title present")

-- Accept valid PIN JSON push (from tools/gdrive_auth.py --push)
local push_body = MockJSON.encode({
    auth_mode = "api_key",
    api_key = "AIzaSyTestKey12345",
    folder_url = "https://drive.google.com/drive/folders/1SharedFolderABCDE?usp=sharing",
    max_ram_mb = 32,
})
local pst, _, presp = ws:_handleRequest("POST", "/api/config?pin=" .. ws.pin, {}, push_body)
assert_eq(pst, "200 OK", "JSON config push accepted")
assert_true(presp:find('"ok":true', 1, true) ~= nil, "JSON response ok")
flush_next_ticks()
assert_true(saved_callback_fired, "on_saved callback fired")
assert_eq(cfg:get("auth_mode"), "api_key", "switched to api_key mode")
assert_eq(cfg:get("api_key"), "AIzaSyTestKey12345", "saved api_key")
assert_eq(cfg:get("root_folder_id"), "1SharedFolderABCDE", "saved shared folder ID")
assert_eq(cfg:get("max_ram_mb"), 32, "saved max_ram_mb")

-- Clean up all test files
RamBuffer.purgeAll()
os.execute("rm -rf '" .. test_root .. "'")
print("ALL LUAJIT TESTS PASSED!")
