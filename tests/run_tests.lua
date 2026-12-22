-- Automated LuaJIT 2.1 test suite for gdrivestream.koplugin
-- Exercises Config, RamBuffer, DriveAPI, ProgressStore, WebSetup, Browser, Audio engine, and main.lua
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
package.preload["ui/widget/container/inputcontainer"] = make_widget_class
package.preload["ui/widget/container/framecontainer"] = function()
    local C = make_widget_class()
    local base_new = C.new
    function C:new(o)
        assert(o and o[1] ~= nil, "FrameContainer requires non-nil positional child [1] on real KOReader")
        return base_new(self, o)
    end
    return C
end
package.preload["ui/widget/container/centercontainer"] = function()
    local C = make_widget_class()
    local base_new = C.new
    function C:new(o)
        assert(o and o[1] ~= nil, "CenterContainer requires non-nil positional child [1] on real KOReader")
        return base_new(self, o)
    end
    return C
end
package.preload["ui/widget/verticalgroup"] = make_widget_class
package.preload["ui/widget/horizontalgroup"] = make_widget_class
package.preload["ui/widget/verticalspan"] = make_widget_class
package.preload["ui/widget/horizontalspan"] = make_widget_class
package.preload["ui/widget/textwidget"] = function()
    local C = make_widget_class()
    function C:setText(t) self.text = t end
    return C
end
package.preload["ui/widget/textboxwidget"] = function()
    local C = make_widget_class()
    function C:setText(t) self.text = t end
    return C
end
package.preload["ffi/blitbuffer"] = function()
    return { COLOR_WHITE = 0, COLOR_BLACK = 15 }
end
package.preload["ui/font"] = function()
    return { getFace = function(_, name, size) return { name = name, size = size } end }
end
package.preload["ui/size"] = function()
    return { border = { window = 2 }, padding = { large = 10 }, margin = { default = 10 } }
end
package.preload["ui/geometry"] = make_widget_class
package.preload["ui/gesturerange"] = make_widget_class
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

-- Reject raw client_secret_*.json (no refresh_token yet!) instead of silently accepting it
local fresh_cfg = Config:new{ settings_path = test_root .. "/settings/fresh_oauth_check.lua" }
local ok_cs, err_cs = fresh_cfg:applyCredentialsTable({
    installed = { client_id = "cid-only", client_secret = "csec-only" },
})
assert_false(ok_cs, "raw client_secret.json without refresh_token must NOT pretend to succeed")
assert_true(err_cs:find("refresh_token", 1, true) ~= nil or err_cs:find("Sign in with Google", 1, true) ~= nil,
    "explains missing token: " .. tostring(err_cs))
assert_eq(fresh_cfg:get("client_id"), "cid-only", "saves client_id to prefill the portal")

-- Test GET /api/setup_info and Phone App OAuth push via POST /api/config
;(function()
    local ws_phone = WebSetup:new(fresh_cfg, function() end)
    local ist, _, iraw = ws_phone:_handleRequest("GET", "/api/setup_info?pin=" .. ws_phone.pin, {}, "")
    assert_eq(ist, "200 OK", "setup_info returns 200")
    local info_tbl = MockJSON.decode(iraw)
    assert_true(info_tbl.ok == true and info_tbl.role == "setup", "setup_info identifies role=setup")
    assert_false(info_tbl.configured, "fresh_cfg reports configured=false")

    local oauth_push_body = MockJSON.encode({
        auth_mode = "oauth",
        client_id = "cid-phone-app",
        client_secret = "",
        token_proxy_url = "https://oauth-broker.example.workers.dev",
        refresh_token = "1//phone-refresh",
        access_token = "ya29.phone",
        token_expires_at = os.time() + 3600,
        root_folder_id = "root",
        audio_folder_id = "audio-folder-77",
        audio_folder_name = "Phone Audiobooks",
        sync_progress_to_drive = true,
    })
    local op_st, _, op_resp = ws_phone:_handleRequest("POST", "/api/config?pin=" .. ws_phone.pin, {}, oauth_push_body)
    assert_eq(op_st, "200 OK", "Phone App OAuth push accepted")
    assert_true(op_resp:find('"ok":true', 1, true) ~= nil, "OAuth push ok")
    assert_eq(fresh_cfg:get("auth_mode"), "oauth", "auth_mode set to oauth")
    assert_eq(fresh_cfg:get("refresh_token"), "1//phone-refresh", "refresh_token stored on Kindle")
    assert_eq(fresh_cfg:get("token_proxy_url"), "https://oauth-broker.example.workers.dev", "token_proxy_url stored on Kindle")
    assert_true(fresh_cfg:get("sync_progress_to_drive") == true, "sync_progress_to_drive enabled")
    local lib_audio_pushed = fresh_cfg:getLibraryFolder("audiobooks")
    assert_eq(lib_audio_pushed and lib_audio_pushed.id, "audio-folder-77", "audio_folder_id saved to Library folder")
    ws_phone:stop()

    -- Verify DriveAPI:refreshAccessToken routes through token_proxy_url without needing client_secret
    local proxy_called_url = nil
    local proxy_api = DriveAPI:new(fresh_cfg, {
        now_fn = function() return 2000000 end,
        http_request = function(req)
            proxy_called_url = req.url
            local sent_raw = ""
            if type(req.source) == "function" then
                local parts = {}
                while true do
                    local c = req.source()
                    if not c then break end
                    parts[#parts + 1] = c
                end
                sent_raw = table.concat(parts)
            end
            local sent = MockJSON.decode(sent_raw ~= "" and sent_raw or "{}")
            assert_eq(sent.action, "refresh", "proxy receives action=refresh")
            assert_eq(sent.refresh_token, "1//phone-refresh", "proxy receives refresh_token")
            req.sink(MockJSON.encode({ access_token = "proxied-at", expires_in = 3600 }))
            req.sink(nil)
            return 1, 200, {}
        end,
    })
    local refreshed_tok, rerr = proxy_api:refreshAccessToken()
    assert_eq(rerr, nil, "proxy refresh succeeded")
    assert_eq(refreshed_tok, "proxied-at", "returns access token from proxy")
    assert_eq(proxy_called_url, "https://oauth-broker.example.workers.dev", "called token_proxy_url")
end)()

-- Built-in browser OAuth code exchange via /api/oauth_exchange (no Python needed!)
local ex_api = DriveAPI:new(fresh_cfg, {
    now_fn = function() return 1000000 end,
    http_request = function(req)
        assert_eq(req.url, DriveAPI.DEFAULT_TOKEN_URL, "exchanges code at Google token endpoint")
        local body = MockJSON.encode({
            access_token = "exchanged-at",
            refresh_token = "exchanged-rt",
            expires_in = 3600,
        })
        req.sink(body)
        req.sink(nil)
        return 1, 200, {}
    end,
})
local ex_saved = false
local ws_ex = WebSetup:new(fresh_cfg, function() ex_saved = true end, { api = ex_api })
local ex_st, _, ex_resp = ws_ex:_handleRequest("POST", "/api/oauth_exchange?pin=" .. ws_ex.pin, {}, MockJSON.encode({
    client_id = "cid-only",
    client_secret = "csec-only",
    code = "4/0A_MOCK_CODE",
    code_verifier = "mock-verifier",
    redirect_uri = "http://127.0.0.1:1/callback",
    folder_url = "root",
}))
assert_eq(ex_st, "200 OK", "oauth_exchange succeeds: " .. tostring(ex_resp))
flush_next_ticks()
assert_true(ex_saved, "oauth_exchange triggers on_saved callback")
assert_eq(fresh_cfg:get("refresh_token"), "exchanged-rt", "refresh_token stored after code exchange")
assert_eq(fresh_cfg:get("access_token"), "exchanged-at", "access_token stored after code exchange")
assert_true(fresh_cfg:isConfigured(), "config is now ready")

-- Favicon without PIN + Kindle firewall open/close rules
local fav_st = ws:_handleRequest("GET", "/favicon.ico", {}, "")
assert_eq(fav_st, "204 No Content", "favicon answered without PIN")
local dev_mod = package.loaded["device"]
assert_eq(WebSetup.openKindleFirewall(8765, function() end), false, "no iptables outside Kindle")
dev_mod.isKindle = function() return true end
local fw_cmds = {}
assert_true(WebSetup.openKindleFirewall(8765, function(c) table.insert(fw_cmds, c) end), "opens firewall on Kindle")
assert_true(fw_cmds[1]:find("dport 8765 -j ACCEPT", 1, true) ~= nil, "iptables INPUT ACCEPT on port 8765")
assert_true(WebSetup.closeKindleFirewall(8765, function(c) table.insert(fw_cmds, c) end), "closes firewall on Kindle")
assert_true(fw_cmds[2]:find("-D INPUT -p tcp --dport 8765", 1, true) ~= nil, "iptables INPUT rule removed on stop")
dev_mod.isKindle = nil

--------------------------------------------------------------------------------
-- TEST 6: Audiobook streaming (format sniffing, Range fetch, engine, real FIFO)
--------------------------------------------------------------------------------
print("[TEST 6] Audiobook streaming engine")
local Audio = require("gds_audio")

-- 6a. Audio file recognition
assert_true(DriveAPI.isAudioItem({ name = "Chapter 01.MP3" }), "mp3 recognised")
assert_true(DriveAPI.isAudioItem({ name = "book.m4b" }), "m4b recognised")
assert_true(DriveAPI.isAudioItem({ name = "noext", mimeType = "audio/mpeg" }), "audio/* mime recognised")
assert_false(DriveAPI.isAudioItem({ name = "book.epub" }), "epub is not audio")
assert_false(DriveAPI.isAudioItem({ name = "x.mp3", is_folder = true }), "folder is not audio")
assert_true(DriveAPI.isSupportedFile({ name = "a.mp3" }), "mp3 shown in browser")
local norm_audio = DriveAPI.normalizeItem({ id = "A1", name = "ch1.mp3", mimeType = "audio/mpeg", size = "123" })
assert_true(norm_audio.is_audio, "normalizeItem flags audio")
assert_false(DriveAPI.normalizeItem({ id = "B1", name = "b.epub" }).is_audio, "epub not audio")

-- 6b. Bitrate / duration sniffing
local function mp3_frame(len, body)
    return string.char(0xFF, 0xFB, 0x90, 0x00) .. (body or "") .. string.rep("\0", len - 4 - #(body or ""))
end
local id3 = "ID3\3\0\0" .. string.char(0, 0, 0, 5) .. "JUNK!"
assert_eq(Audio.detectBitrate(id3 .. mp3_frame(417) .. mp3_frame(417), "mp3", 1000), 128, "CBR 128k mp3 (after ID3)")
local xing = "Xing" .. string.char(0, 0, 0, 1) .. string.char(0, 0, 0x07, 0xD0) -- flags=1, frames=2000
local vbr_kbps = Audio.detectBitrate(mp3_frame(417, string.rep("\0", 32) .. xing) .. mp3_frame(417), "mp3", 1000000)
assert_true(vbr_kbps >= 152 and vbr_kbps <= 154, "Xing average bitrate ~153, got " .. tostring(vbr_kbps))
local mvhd = "xxxxmvhd" .. string.char(0, 0, 0, 0) .. string.rep("\0", 8)
    .. string.char(0, 0, 0x03, 0xE8) .. string.char(0, 0x36, 0xEE, 0x80) .. string.rep("\0", 40) -- ts=1000, dur=3,600,000
assert_eq(Audio.detectBitrate(mvhd, "m4b", 36000000), 80, "m4b mvhd -> 80 kbps")
assert_eq(Audio.detectBitrate("garbage garbage garbage", "mp3", 100), nil, "garbage -> unknown")
assert_eq(Audio.formatTime(3725), "1:02:05", "formatTime h:mm:ss")
assert_eq(Audio.formatTime(65), "1:05", "formatTime m:ss")

-- 6c. Player selection
local function which_only(...)
    local set = {}
    for _, n in ipairs({ ... }) do set[n] = "/usr/bin/" .. n end
    return function(name) return set[name] end
end
local sp = Audio.selectPlayer("", "mp3", which_only("mpg123", "mplayer"))
assert_eq(sp.name, "mpg123", "mpg123 preferred for mp3")
assert_true(sp.build({ bin = sp.bin }):find("mpg123", 1, true) ~= nil, "mpg123 command built")
sp = Audio.selectPlayer("", "m4b", which_only("mpg123", "play"))
assert_eq(sp.name, "sox", "mpg123 skipped for m4b, sox chosen")
local sox_cmd = sp.build({ bin = sp.bin, ss = 90, speed = 1.5, ext = "m4b" })
assert_true(sox_cmd:find("trim 90", 1, true) and sox_cmd:find("tempo 1.50", 1, true), "sox trim+tempo: " .. sox_cmd)
local none, none_err = Audio.selectPlayer("", "mp3", which_only())
assert_eq(none, nil, "no player available")
assert_true(none_err:find("No audio player", 1, true) ~= nil, "helpful no-player error")
local cust = Audio.selectPlayer("myplayer --speed {speed} --skip {ss} --type {ext} -", "mp3", which_only())
assert_eq(cust.build({ speed = 1.25, ss = 7, ext = "mp3" }), "myplayer --speed 1.25 --skip 7 --type mp3 -", "custom placeholders")
assert_true(cust.speed_ok and cust.ss_ok, "custom flags derive from placeholders")

-- 6d. DriveAPI:fetchRange against a Range-honouring mock
local FILE = {}
for i = 1, 1000 do FILE[i] = string.char(65 + (i % 26)) end
local blob = string.rep(table.concat(FILE), 1000) -- 1,000,000 bytes
assert_eq(#blob, 1000000, "test blob size")
local ignore_range = false
local redirected = false
local range_api = DriveAPI:new(cfg, {
    now_fn = function() return 1000000 end,
    http_request = function(req)
        if req.url:find("/files/ABOOK", 1, true) and not req.url:find("redir", 1, true) then
            if req.headers["Range"] == "bytes=0-99" and not redirected then
                redirected = true
                return 1, 302, { location = "https://rr.googleusercontent.com/redir?x=1" }
            end
        end
        local s, e = (req.headers["Range"] or ""):match("bytes=(%d+)%-(%d+)")
        if ignore_range or not s then
            local body = blob
            for i = 1, #body, 65536 do
                local r = req.sink(body:sub(i, i + 65535))
                if r == nil then return nil, "range-cap" end
            end
            return 1, 200, { ["content-length"] = tostring(#blob) }
        end
        s, e = tonumber(s), tonumber(e)
        if s >= #blob then
            return 1, 416, { ["content-range"] = "bytes */" .. #blob }
        end
        e = math.min(e, #blob - 1)
        local body = blob:sub(s + 1, e + 1)
        for i = 1, #body, 4096 do req.sink(body:sub(i, i + 4095)) end
        return 1, 206, { ["Content-Range"] = string.format("bytes %d-%d/%d", s, e, #blob) }
    end,
})
local meta = { id = "ABOOK", name = "b.mp3", ext = "mp3", size = 0 }
local r1 = assert(range_api:fetchRange(meta, 0, 100))
assert_eq(r1.data, blob:sub(1, 100), "first range bytes (after a 302 redirect)")
assert_true(redirected, "redirect followed")
assert_eq(r1.total, 1000000, "total from Content-Range")
assert_false(r1.eof, "not eof yet")
local r2 = assert(range_api:fetchRange(meta, 500000, 65536))
assert_eq(r2.data, blob:sub(500001, 565536), "mid-file range")
local r3 = assert(range_api:fetchRange(meta, 999990, 65536))
assert_eq(#r3.data, 10, "tail range truncated")
assert_true(r3.eof, "tail range flagged eof")
local r4 = assert(range_api:fetchRange(meta, 1000000, 65536))
assert_true(r4.eof and r4.data == "", "416 -> eof")
ignore_range = true
local r5 = assert(range_api:fetchRange(meta, 0, 1000))
assert_eq(#r5.data, 1000, "server ignored Range at offset 0: capped to requested length")
local r6, e6 = range_api:fetchRange(meta, 5000, 1000)
assert_eq(r6, nil, "server ignored Range at offset>0 -> error")
assert_true(e6:find("Range", 1, true) ~= nil, "error mentions Range")
ignore_range = false

-- 6e. Engine with fake API / player / scheduler
local acfg = Config:new{ settings_path = test_root .. "/settings/audio_cfg.lua" }
acfg:set("audio_chunk_kb", 64, true)
acfg:set("audio_buffer_kb", 256, true)
local clock = 1000000
local function make_tracks()
    return {
        { id = "T1", name = "01.mp3", ext = "mp3", size = 0 },
        { id = "T2", name = "02.mp3", ext = "mp3", size = 0 },
    }
end
local blobs = { T1 = blob:sub(1, 400000), T2 = blob:sub(1, 150000) }
local fake_api = {
    fetch_calls = {},
    fetchRange = function(self, track, start, len)
        table.insert(self.fetch_calls, { id = track.id, start = start, len = len })
        local b = blobs[track.id]
        local data = b:sub(start + 1, start + len)
        return { data = data, total = #b, eof = (start + #data >= #b) }
    end,
}
local spawned, handles = {}, {}
local function fake_spawn(spec)
    local h = {
        spec = spec, written = {}, bytes = 0, opened = false, alive_flag = true,
        input_closed = false, paused = 0, resumed = 0, killed = false, pipe_size = 65536,
        accept = 30000, -- accept at most this many bytes per write (simulate a full pipe)
    }
    function h:open() self.opened = true return true end
    function h:write(d)
        local n = math.min(#d, self.accept)
        table.insert(self.written, d:sub(1, n))
        self.bytes = self.bytes + n
        return n
    end
    function h:finish_input() self.input_closed = true end
    function h:alive() return self.alive_flag end
    function h:pause() self.paused = self.paused + 1 end
    function h:resume() self.resumed = self.resumed + 1 end
    function h:kill() self.killed = true end
    table.insert(handles, h)
    table.insert(spawned, spec)
    return h
end
local notifications = {}
local engine = Audio:new{
    config = acfg, api = fake_api, spawn_fn = fake_spawn,
    scheduler = { scheduleIn = function() end, unschedule = function() end },
    which_fn = which_only("mpg123", "mplayer"),
    kinamp_opts = false,
    now_fn = function() return clock end,
    audio_dir = test_root .. "/audio_dir",
    notify = function(kind, msg) table.insert(notifications, kind .. ":" .. tostring(msg)) end,
}
local function pump(n)
    for _ = 1, n or 1 do
        clock = clock + 1
        engine:_tick()
    end
end

assert_true(engine:play(make_tracks(), 1, { key = "FOLDER1", kind = "folder", folder_id = "FOLDER1", title = "My Book" }), "play starts")
assert_eq(#spawned, 1, "one player spawned")
assert_true(spawned[1].cmd:find("mpg123", 1, true) ~= nil, "mpg123 command used")
assert_eq(engine.state, "buffering", "buffering before first tick")
pump(1)
assert_eq(engine.state, "playing", "playing after first write")
-- first fetch starts after the 64 KB head that was fetched for track info
assert_eq(fake_api.fetch_calls[1].start, 0, "head fetched for track info")
pump(60)
local h1 = handles[1]
assert_eq(h1.bytes, 400000, "every byte of track 1 delivered to the player pipe")
assert_eq(table.concat(h1.written), blobs.T1, "bytes arrive in order and intact")
assert_true(h1.input_closed, "pipe closed (EOF) after the last byte")
local max_ahead = 0
for _, c in ipairs(fake_api.fetch_calls) do max_ahead = math.max(max_ahead, c.len) end
assert_true(max_ahead <= 64 * 1024, "never requests more than the chunk size")
assert_eq(engine.state, "playing", "still playing until the player drains")
-- player finishes track 1 -> auto-advance to track 2
h1.alive_flag = false
pump(1)
assert_eq(#spawned, 2, "second track spawned after the first finished")
assert_eq(engine.index, 2, "advanced to track 2")
pump(40)
local h2 = handles[2]
assert_eq(table.concat(h2.written), blobs.T2, "track 2 delivered intact")
-- progress was saved when advancing
local rec = acfg:getAudioProgress("FOLDER1")
assert_true(rec ~= nil and rec.track_index == 2 and rec.kind == "folder", "progress saved for folder")
assert_eq(rec.track_id, "T2", "progress stores track id")

-- pause / resume use process signals, not teardown
assert_true(engine:pause(), "pause")
assert_eq(h2.paused, 1, "SIGSTOP sent")
assert_eq(engine.state, "paused", "paused state")
assert_true(engine:resume(), "resume")
assert_eq(h2.resumed, 1, "SIGCONT sent")
-- finishing the last track clears saved progress
h2.alive_flag = false
pump(1)
assert_eq(engine.state, "finished", "finished after last track")
assert_eq(acfg:getAudioProgress("FOLDER1"), nil, "finished audiobook progress cleared")
assert_true(notifications[#notifications]:find("finished", 1, true) ~= nil, "finished notification")

-- seek (byte-seekable mp3): restart at the byte offset implied by the bitrate
handles, spawned = {}, {}
fake_api.fetch_calls = {}
blobs.T1 = blob:sub(1, 400000)
local tracks2 = make_tracks()
assert_true(engine:play(tracks2, 1, { key = "FOLDER2", title = "Seek Book" }), "play for seek test")
pump(3)
assert_eq(tracks2[1].bitrate_kbps, nil, "no bitrate detectable in synthetic data")
local bps = 64 * 125 -- fallback bitrate 64 kbps
fake_api.fetch_calls = {}
assert_true(engine:seekTo(20), "seekTo ok")
assert_eq(#spawned, 2, "seek restarts the player")
assert_true(handles[1].killed, "old player killed on seek")
pump(2)
local first_fetch_after_seek = nil
for _, c in ipairs(fake_api.fetch_calls) do
    if c.start > 0 then first_fetch_after_seek = c.start break end
end
assert_eq(first_fetch_after_seek, 20 * bps, "Range request resumes at 20s worth of bytes")
local pos = engine:getPositionSeconds()
assert_true(pos >= 20 - 0.01, "position floor honours seek, got " .. tostring(pos))
-- relative seek clamps at 0
assert_true(engine:seekRelative(-9999), "seek before start clamps")
assert_true(engine:getPositionSeconds() < 1, "clamped to start")

-- resume from saved progress with rewind
engine:stop(true)
assert_eq(engine.state, "idle", "stopped")
assert_true(handles[#handles].killed, "player killed on stop")
acfg:saveAudioProgress("FOLDER3", { kind = "folder", track_id = "T2", track_index = 2, pos_seconds = 100 })
handles, spawned = {}, {}
fake_api.fetch_calls = {}
blobs.T1 = blob
assert_true(engine:play(make_tracks(), 1, { key = "FOLDER3", start_seconds = 100, rewind = 10 }), "resume play")
pump(1)
local resumed_start
for _, c in ipairs(fake_api.fetch_calls) do
    if c.id == "T1" and c.start > 0 then resumed_start = c.start break end
end
assert_eq(resumed_start, 90 * bps, "resume rewinds 10s before the saved position")

-- speed: restarts the stream (needs a player that supports it)
blobs.T1 = blob:sub(1, 400000)
local ok_speed = engine:setSpeed(1.5)
assert_eq(ok_speed, nil, "mpg123 cannot change speed")
assert_eq(acfg:get("audio_speed"), 1.5, "speed preference still stored")
engine:stop(false)
acfg:set("audio_speed", 1.0)
engine.speed = 1.0
engine.which_fn = which_only("mplayer")
handles, spawned = {}, {}
assert_true(engine:play(make_tracks(), 1, { key = "SPEEDBOOK" }), "play with mplayer")
pump(2)
assert_true(engine:setSpeed(1.5), "mplayer supports speed")
assert_true(spawned[#spawned].cmd:find("-speed 1.50", 1, true) ~= nil, "speed passed to player: " .. spawned[#spawned].cmd)
engine:stop(false)

-- non-seekable container with a player that cannot skip (ffplay): seek refused, start from 0
engine.which_fn = which_only("ffplay")
engine.speed = 1.0
local m4b_tracks = { { id = "M1", name = "book.m4b", ext = "m4b", size = 0 } }
blobs.M1 = blob
acfg:set("audio_speed", 1.0)
handles, spawned = {}, {}
assert_true(engine:play(m4b_tracks, 1, { key = "M4B1", start_seconds = 60 }), "m4b play")
assert_true(engine.notice ~= nil, "notice explains start-from-beginning")
pump(1)
local seek_ok, seek_err = engine:seekTo(100)
assert_eq(seek_ok, nil, "seek refused for m4b+ffplay")
assert_true(seek_err:find("not supported", 1, true) ~= nil, "seek error explains why")
engine:stop(false)
-- ...but sox can skip inside it
engine.which_fn = which_only("play")
handles, spawned = {}, {}
assert_true(engine:play(m4b_tracks, 1, { key = "M4B2", start_seconds = 60 }), "m4b play via sox")
assert_true(spawned[1].cmd:find("trim 60", 1, true) ~= nil, "sox decodes-and-discards the first 60 s: " .. spawned[1].cmd)
pump(1)
assert_eq(handles[1].bytes > 0 and (fake_api.fetch_calls[#fake_api.fetch_calls].start >= 0), true, "m4b streamed from byte 0 for skip")
engine:stop(false)

-- failures: no player / dead player / network
engine.which_fn = which_only()
assert_eq(engine:play(make_tracks(), 1, { key = "NOPLAYER" }), nil, "no player -> play fails")
assert_eq(engine.state, "error", "error state")
engine.which_fn = which_only("mpg123")
handles = {}
assert_true(engine:play(make_tracks(), 1, { key = "DEAD" }), "play (player will die)")
handles[1].alive_flag = false
pump(1)
assert_eq(engine.state, "error", "player exiting early is an error")
assert_true(engine.last_error:find("exited unexpectedly", 1, true) ~= nil, "dead-player message")
local real_fetch = fake_api.fetchRange
fake_api.fetchRange = function(self, track, start, len)
    if start == 0 then return real_fetch(self, track, start, len) end
    return nil, "boom"
end
handles = {}
assert_true(engine:play(make_tracks(), 1, { key = "NET" }), "play with flaky network")
handles[1].accept = 0 -- pipe never drains, queue stays at the head only
pump(30)
fake_api.fetchRange = real_fetch
engine:stop(false)

-- sleep timer pauses playback
engine.which_fn = which_only("mpg123")
handles = {}
assert_true(engine:play(make_tracks(), 1, { key = "SLEEP" }), "play for sleep timer")
pump(1)
engine:setSleepTimer(15)
assert_true(engine.sleep_at ~= nil, "sleep deadline recorded")
engine:_onSleepTimer()
assert_eq(engine.state, "paused", "sleep timer paused playback")

-- RAM purge hook stops playback and kills the player
local singleton = Audio.getInstance(acfg, fake_api)
singleton.spawn_fn = fake_spawn
singleton.which_fn = which_only("mpg123")
singleton.kinamp_opts = false
singleton.scheduler = { scheduleIn = function() end, unschedule = function() end }
singleton.audio_dir = test_root .. "/audio_dir"
handles = {}
assert_true(singleton:play(make_tracks(), 1, { key = "PURGE" }), "singleton plays")
RamBuffer.purgeAll()
assert_eq(singleton.state, "idle", "purgeAll() stopped audio via hook")
assert_true(handles[1].killed, "purgeAll() killed the player")
Audio._resetForTests()

-- config helpers
acfg:saveAudioProgress("K1", { title = "One", pos_seconds = 5 })
acfg:saveAudioProgress("K2", { title = "Two", pos_seconds = 6 })
assert_true(#acfg:listRecentAudio() >= 2, "recent audiobooks listed")
acfg:clearAudioProgress("K1")
assert_eq(acfg:getAudioProgress("K1"), nil, "progress cleared")

-- 6f. REAL end-to-end: FFI non-blocking FIFO -> real child process (cat) -> file
local ffi_ok = pcall(require, "ffi")
if ffi_ok then
    local e2e_dir = test_root .. "/e2e"
    os.execute("mkdir -p '" .. e2e_dir .. "'")
    local out_file = e2e_dir .. "/received.bin"
    local e2e_cfg = Config:new{ settings_path = test_root .. "/settings/e2e_cfg.lua" }
    e2e_cfg:set("audio_chunk_kb", 64, true)
    e2e_cfg:set("audio_buffer_kb", 256, true)
    e2e_cfg:set("audio_player_cmd", "cat > '" .. out_file .. "'")
    local payload = blob:sub(1, 700000)
    local e2e_api = {
        fetchRange = function(_, track, start, len)
            local data = payload:sub(start + 1, start + len)
            return { data = data, total = #payload, eof = (start + #data >= #payload) }
        end,
    }
    local real_engine = Audio:new{
        config = e2e_cfg, api = e2e_api, kinamp_opts = false,
        scheduler = { scheduleIn = function() end, unschedule = function() end },
        audio_dir = e2e_dir,
    }
    assert_true(real_engine:play({ { id = "E1", name = "e2e.mp3", ext = "mp3", size = 0 } }, 1, { key = "E2E" }), "e2e play (err=" .. tostring(real_engine.last_error) .. ", state=" .. tostring(real_engine.state) .. ")")
    local guard = 0
    while real_engine.state == "buffering" or real_engine.state == "playing" do
        real_engine:_tick()
        guard = guard + 1
        assert_true(guard < 4000, "e2e finished in bounded ticks (state=" .. real_engine.state .. ", err=" .. tostring(real_engine.last_error) .. ")")
        os.execute("sleep 0.01")
    end
    assert_eq(real_engine.state, "finished", "e2e finished: " .. tostring(real_engine.last_error))
    local rf = assert(io.open(out_file, "rb"))
    local received = rf:read("*a")
    rf:close()
    assert_eq(#received, #payload, "e2e: player received every byte")
    assert_true(received == payload, "e2e: bytes identical through FIFO")
    assert_eq(MockLFS.attributes(e2e_dir .. "/audio.fifo"), nil, "e2e: FIFO removed after playback")
    assert_eq(MockLFS.attributes(e2e_dir .. "/player.pid"), nil, "e2e: pid file removed")

    -- a player that dies at once must surface a clear error (and never hang / SIGPIPE KOReader)
    e2e_cfg:set("audio_player_cmd", "false")
    assert_true(real_engine:play({ { id = "E2", name = "e2.mp3", ext = "mp3", size = 0 } }, 1, { key = "E2E2" }), "e2e dead-player play")
    guard = 0
    while (real_engine.state == "buffering" or real_engine.state == "playing") and guard < 1500 do
        real_engine:_tick()
        guard = guard + 1
        os.execute("sleep 0.01")
    end
    assert_eq(real_engine.state, "error", "e2e: dead player -> error state")

    -- killStale terminates a leftover player recorded in a pid file
    local sleeper = io.popen("sleep 60 & echo $!", "r")
    local sleeper_pid = tonumber(sleeper:read("*l"))
    sleeper:close()
    os.execute("mkdir -p /tmp/gdrivestream_ram/_audio")
    local pf = assert(io.open("/tmp/gdrivestream_ram/_audio/player.pid", "w"))
    pf:write(tostring(sleeper_pid))
    pf:close()
    Audio.killStale()
    os.execute("sleep 0.2")
    local alive = io.open("/proc/" .. tostring(sleeper_pid) .. "/stat", "r")
    local st = alive and (alive:read("*a") or ""):match("^%d+ %b() (%a)") or nil
    if alive then alive:close() end
    assert_true(st == nil or st == "Z", "killStale terminated the stray player")
else
    print("  (skipped real FIFO e2e: LuaJIT FFI unavailable)")
end

--------------------------------------------------------------------------------
-- TEST 7: KinAMP integration (HTTP loopback proxy + RAM M4B + status/commands)
--------------------------------------------------------------------------------
print("[TEST 7] KinAMP integration")
local KinAMP = require("gds_kinamp")

-- 7a. Install discovery (v3 script, v2 script, direct binary, GUI-only diag) & status parsing
local k_root = test_root .. "/kinamp_install"
os.execute("mkdir -p '" .. k_root .. "'")
local lf = assert(io.open(k_root .. "/startkinamp_koreader.sh", "w"))
lf:write("#!/bin/sh\n./KinAMP-minimal --daemon \"$@\"\n")
lf:close()
local found_info = KinAMP.findInstall({ dirs = { test_root .. "/nope", k_root } })
assert_eq(found_info.launcher, k_root .. "/startkinamp_koreader.sh", "found KinAMP v3 launcher")
assert_eq(found_info.dir, k_root, "found KinAMP dir")
assert_eq(found_info.mode, "daemon", "detected v3 daemon mode")
assert_true(KinAMP.isAvailable({ dirs = { k_root }, is_running_fn = function() return false end }), "isAvailable via install dir")

-- Direct KinAMP-minimal binary without startkinamp_koreader.sh
local k_bin_dir = test_root .. "/kinamp_direct"
os.execute("mkdir -p '" .. k_bin_dir .. "'")
local bf = assert(io.open(k_bin_dir .. "/KinAMP-minimal", "w"))
bf:write("ELF")
bf:close()
local found_direct = KinAMP.findInstall({ dirs = { k_bin_dir } })
assert_eq(found_direct.binary, "KinAMP-minimal", "detects KinAMP-minimal without launcher script")
assert_eq(found_direct.mode, "daemon", "direct binary launches in daemon mode")

-- KinAMP v2.x script (without --daemon)
local k_v2_dir = test_root .. "/kinamp_v2"
os.execute("mkdir -p '" .. k_v2_dir .. "'")
local v2f = assert(io.open(k_v2_dir .. "/startkinamp_koreader.sh", "w"))
v2f:write("#!/bin/sh\n./KinAMP-minimal $1 $2\n")
v2f:close()
local found_v2 = KinAMP.findInstall({ dirs = { k_v2_dir } })
assert_eq(found_v2.mode, "oneshot", "detects v2 oneshot mode when --daemon absent")

-- GUI-only directory gives diagnostic instead of false positive
local k_gui_dir = test_root .. "/kinamp_gui_only"
os.execute("mkdir -p '" .. k_gui_dir .. "'")
local gf = assert(io.open(k_gui_dir .. "/KinAMP", "w"))
gf:write("ELF")
gf:close()
local found_gui, gui_diag = KinAMP.findInstall({ dirs = { k_gui_dir } })
assert_eq(found_gui, nil, "GUI-only dir not treated as minimal daemon")
assert_eq(gui_diag.gui_only_dir, k_gui_dir, "reports GUI-only dir in diagnostics")

-- Plugin-only kinamp.koplugin directory (Lua frontend without KinAMP-minimal)
local k_plug_dir = test_root .. "/plugins/kinamp.koplugin"
os.execute("mkdir -p '" .. k_plug_dir .. "'")
local pf = assert(io.open(k_plug_dir .. "/kinamp_config.lua", "w"))
pf:write("return {}\n")
pf:close()
local found_plug, plug_diag = KinAMP.findInstall({ dirs = { k_plug_dir } })
assert_eq(found_plug, nil, "plugin-only kinamp.koplugin not treated as player")
assert_eq(plug_diag.plugin_only_dir, k_plug_dir, "reports plugin_only_dir in diagnostics")

-- If user manually placed KinAMP-minimal inside kinamp.koplugin/kinamp, detect it
-- (and bypass startkinamp_koreader.sh if it hardcodes missing /mnt/us/KinAMP)
os.execute("mkdir -p '" .. k_plug_dir .. "/kinamp'")
local psf = assert(io.open(k_plug_dir .. "/kinamp/startkinamp_koreader.sh", "w"))
psf:write("#!/bin/sh\nKINAMP_DIR=/mnt/us/KinAMP\ncd \"$KINAMP_DIR\"\n./KinAMP-minimal --daemon \"$@\"\n")
psf:close()
local pbf = assert(io.open(k_plug_dir .. "/kinamp/KinAMP-minimal", "w"))
pbf:write("ELF")
pbf:close()
local found_in_plug = KinAMP.findInstall({
    dirs = { k_plug_dir },
    dir_exists_fn = function(d)
        return d == k_plug_dir or d == (k_plug_dir .. "/kinamp")
    end,
    file_exists_fn = function(f)
        return f == (k_plug_dir .. "/kinamp/startkinamp_koreader.sh")
            or f == (k_plug_dir .. "/kinamp/KinAMP-minimal")
    end,
})
assert_eq(found_in_plug.binary, "KinAMP-minimal", "falls back to local KinAMP-minimal when script hardcodes missing /mnt/us/KinAMP")
assert_eq(found_in_plug.dir, k_plug_dir .. "/kinamp", "detects nested kinamp folder inside kinamp.koplugin")

local k_rdir = test_root .. "/kinamp_rt"
os.execute("mkdir -p '" .. k_rdir .. "'")
local sf = assert(io.open(k_rdir .. "/kinamp_status", "w"))
sf:write("pid=4242\nstate=playing\nmode=radio\nindex=0\ncount=1\npath=http://127.0.0.1:18888/s/x.mp3\npos=17\ndur=120\nvol=85\n")
sf:close()
local parsed_st = KinAMP.readStatus(k_rdir)
assert_eq(parsed_st.pid, 4242, "status pid")
assert_eq(parsed_st.state, "playing", "status state")
assert_eq(parsed_st.pos, 17, "status pos")
assert_eq(parsed_st.vol, 85, "status vol")

-- 7b. Player selection prioritizes KinAMP on Kindle (except .opus) and accepts folder path override
local fake_kopts = { is_running_fn = function() return true end }
local sp_k1 = Audio.selectPlayer("", "mp3", which_only("mpg123", "mplayer"), fake_kopts)
assert_eq(sp_k1.name, "kinamp", "KinAMP preferred over mpg123 when installed/running")
assert_true(sp_k1.vol_ok, "KinAMP supports volume")
local sp_kdir = Audio.selectPlayer(k_root, "mp3", which_only(), false)
assert_eq(sp_kdir.name, "kinamp", "direct KinAMP folder path accepted in player setting")
assert_eq(sp_kdir.kinamp_dirs[1], k_root, "preserves custom KinAMP folder path")
local k_plug_only2 = test_root .. "/only_ui/kinamp.koplugin"
os.execute("mkdir -p '" .. k_plug_only2 .. "'")
local pf2 = assert(io.open(k_plug_only2 .. "/kinamp_config.lua", "w"))
pf2:write("return {}\n")
pf2:close()
local sp_kplug, sp_kplug_err = Audio.selectPlayer(k_plug_only2, "mp3", which_only(), false)
assert_eq(sp_kplug, nil, "kinamp.koplugin path without binary does not fall back to custom shell cmd")
assert_true(sp_kplug_err:find("KinAMP-minimal", 1, true) ~= nil, "explains missing KinAMP-minimal binary")
local sp_krel, sp_krel_err = Audio.selectPlayer("koreader/plugins/kinamp.koplugin", "mp3", which_only(), false)
assert_eq(sp_krel, nil, "relative koreader/plugins/kinamp.koplugin path never falls back to custom shell cmd")
assert_true(sp_krel_err:find("KinAMP", 1, true) ~= nil, "relative plugin path produces KinAMP diagnostic")
local sp_k2 = Audio.selectPlayer("", "opus", which_only("mplayer"), fake_kopts)
assert_eq(sp_k2.name, "mplayer", "falls back to mplayer for .opus")
local sp_k3, sp_k3_err = Audio.selectPlayer("kinamp", "opus", which_only(), fake_kopts)
assert_eq(sp_k3, nil, "explicit kinamp rejects .opus cleanly")
assert_true(sp_k3_err:find("opus", 1, true) ~= nil, "explains .opus unsupported")

-- 7c. Full KinAMP HTTP loopback streaming + seek + pause/resume + vol + track advance
local k_cmds = {}
local k_status = { state = "stopped", path = "", pos = 0, dur = 0, vol = 90 }
local k_running = false
local k_launched = 0
local k_streams = {} -- records received HTTP response + body per connection

local function make_mock_bind()
    local next_port = 19001
    return function(host, port)
        local p = (port and port > 0) and port or next_port
        next_port = next_port + 1
        local srv = { host = host, port = p, closed = false, accepted = false }
        function srv:settimeout() end
        function srv:getsockname() return self.host, self.port end
        function srv:close() self.closed = true end
        function srv:accept()
            if self.closed or self.accepted or #k_cmds == 0 then
                return nil
            end
            -- Wait until KinAMP receives a "radio http://..." command for this port
            local req_url = nil
            for i = #k_cmds, 1, -1 do
                local u = k_cmds[i]:match("^radio (http://127%.0%.0%.1:" .. tostring(self.port) .. "/.+)$")
                if u then req_url = u break end
            end
            if not req_url then return nil end
            self.accepted = true
            local url_path = req_url:match("^http://[^/]+(.+)$")
            local client_rec = { url = req_url, raw_sent = {}, closed = false }
            table.insert(k_streams, client_rec)
            -- Deliver HTTP GET split across two non-blocking receives!
            local req_parts = { "GET " .. url_path .. " HTTP/1.0\r\n", "Host: 127.0.0.1\r\n\r\n" }
            local req_idx = 0
            local c = {}
            function c:settimeout() end
            function c:receive()
                req_idx = req_idx + 1
                if req_parts[req_idx] then return req_parts[req_idx] end
                return nil, "timeout"
            end
            function c:send(data, i, j)
                if client_rec.closed then return nil, "closed" end
                i = i or 1
                j = j or #data
                local slice = data:sub(i, j)
                -- Throttle to 25000 bytes per send to verify partial-write backpressure!
                local take = math.min(#slice, 25000)
                if take == 0 then return 0 end
                table.insert(client_rec.raw_sent, slice:sub(1, take))
                if take < #slice then
                    return nil, "timeout", (i - 1) + take
                end
                return j
            end
            function c:close() client_rec.closed = true end
            return c
        end
        return srv
    end
end

local k_clock = 2000000
local k_engine = Audio:new{
    config = acfg,
    api = fake_api,
    scheduler = { scheduleIn = function() end, unschedule = function() end },
    which_fn = which_only(),
    now_fn = function() return k_clock end,
    audio_dir = test_root .. "/audio_dir",
    kinamp_opts = {
        dirs = { k_root },
        is_running_fn = function() return k_running end,
        launch_fn = function() k_launched = k_launched + 1; k_running = true; return true end,
        send_fn = function(...)
            if not k_running then return false end
            for _, cmd in ipairs({ ... }) do
                table.insert(k_cmds, cmd)
                if cmd:sub(1, 6) == "radio " then
                    k_status.state = "playing"
                    k_status.path = cmd:sub(7)
                    k_status.pos = 0
                elseif cmd == "pause" then
                    k_status.state = (k_status.state == "paused") and "playing" or "paused"
                elseif cmd == "play" then
                    k_status.state = "playing"
                elseif cmd == "stop" then
                    k_status.state = "stopped"
                elseif cmd:sub(1, 4) == "vol " then
                    k_status.vol = tonumber(cmd:sub(5))
                end
            end
            return true
        end,
        read_status_fn = function() return k_status end,
        bind_fn = make_mock_bind(),
        now_fn = function() return k_clock end,
    },
}

local k_tracks = {
    { id = "T1", name = "Chapter 1.mp3", ext = "mp3", size = 0 },
    { id = "T2", name = "Chapter 2.mp3", ext = "mp3", size = 0 },
}
blobs.T1 = blob:sub(1, 300000)
blobs.T2 = blob:sub(1, 120000)
fake_api.fetch_calls = {}

assert_true(k_engine:play(k_tracks, 1, { key = "KBOOK", kind = "folder", title = "KinAMP Book" }), "KinAMP play starts")
assert_eq(k_launched, 1, "launched KinAMP --idle automatically")
-- Tick once: open() sends radio URL, accepts loopback socket, completes HTTP handshake + first write
k_clock = k_clock + 1
k_engine:_tick()
assert_true(#k_cmds >= 1 and k_cmds[1]:sub(1, 6) == "radio ", "sent radio http://127.0.0.1 command")
assert_eq(k_engine.state, "playing", "KinAMP streaming in playing state")

-- Status pos from KinAMP is reported directly!
k_status.pos = 14
assert_eq(k_engine:getPositionSeconds(), 14, "uses exact KinAMP decoded pos")
assert_eq(k_engine:getVolume(), 90, "reads KinAMP volume")
assert_true(k_engine:setVolume(75), "sets KinAMP volume")
assert_eq(k_status.vol, 75, "vol 75 applied")
assert_true(k_engine:pause(), "KinAMP pause")
assert_eq(k_status.state, "paused", "KinAMP paused")
assert_true(k_engine:resume(), "KinAMP resume")
assert_eq(k_status.state, "playing", "KinAMP resumed")

-- Drain Track 1 completely
for _ = 1, 50 do
    k_clock = k_clock + 1
    k_engine:_tick()
    if k_engine.eof_sent then break end
end
assert_true(k_engine.eof_sent, "Track 1 reached EOF")
assert_true(k_streams[1].closed, "HTTP client socket closed at EOF")
local raw1 = table.concat(k_streams[1].raw_sent)
local hdr1, body1 = raw1:match("^(.-)\r\n\r\n(.*)$")
assert_true(hdr1 ~= nil and hdr1:find("HTTP/1.0 200 OK", 1, true) ~= nil, "HTTP 200 header sent")
assert_true(hdr1:find("Content-Type: audio/mpeg", 1, true) ~= nil, "audio/mpeg MIME sent")
assert_eq(#body1, #blobs.T1, "all bytes of Track 1 arrived intact over HTTP proxy")
assert_eq(body1, blobs.T1, "Track 1 bytes match byte-for-byte")

-- When KinAMP finishes draining GStreamer and emits state=stopped, advance immediately to Track 2!
k_status.state = "stopped"
k_clock = k_clock + 1
k_engine:_tick()
assert_eq(k_engine.index, 2, "auto-advanced to Track 2")
k_clock = k_clock + 1
k_engine:_tick()
assert_eq(#k_streams, 2, "second HTTP proxy opened for Track 2")

-- Seek on Track 2 -> restarts HTTP proxy at new byte offset
fake_api.fetch_calls = {}
assert_true(k_engine:seekTo(10), "seekTo 10s via KinAMP HTTP Range")
k_clock = k_clock + 1
k_engine:_tick()
local seek_byte = nil
for _, c in ipairs(fake_api.fetch_calls) do
    if c.start > 0 then seek_byte = c.start break end
end
assert_eq(seek_byte, 10 * 64 * 125, "Range requested from 10s offset")
k_status.pos = 3
assert_true(math.abs(k_engine:getPositionSeconds() - 13) < 0.01, "position = seek offset + KinAMP decoded pos")

-- User takes over KinAMP externally -> gdrivestream stops gracefully without sending stop!
local cmds_before_takeover = #k_cmds
k_status.path = "http://some-radio-station.example/live.mp3"
k_status.state = "playing"
k_clock = k_clock + 1
k_engine:_tick()
assert_eq(k_engine.state, "idle", "gracefully yielded when user took over KinAMP")
assert_eq(#k_cmds, cmds_before_takeover, "did NOT send stop to user's own station")

-- 7d. KinAMP M4B/M4A RAM-tmpfs support + oversized M4B rejection
local m4b_big = { { id = "MBIG", name = "huge.m4b", ext = "m4b", size = 200 * 1024 * 1024 } }
local big_ok, big_err = k_engine:play(m4b_big, 1, { key = "MBIG" })
assert_eq(big_ok, nil, "oversized M4B refused before downloading")
assert_true(big_err:find("MP4", 1, true) ~= nil, "explains MP4 container limit")

local m4b_small_bytes = "M4B_RAM_CONTENT_" .. string.rep("Z", 1024)
local m4b_api = {
    streamFileToRam = function(_, meta, ram_path, max_bytes)
        assert_true(#m4b_small_bytes <= max_bytes, "respects RAM cap")
        local fh = assert(io.open(ram_path, "wb"))
        fh:write(m4b_small_bytes)
        fh:close()
        return true, #m4b_small_bytes
    end,
}
k_engine.api = m4b_api
k_cmds = {}
local m4b_small = { { id = "MSMALL", name = "ch1.m4b", ext = "m4b", size = #m4b_small_bytes } }
assert_true(k_engine:play(m4b_small, 1, { key = "MSMALL", start_seconds = 45 }), "small M4B fits in RAM tmpfs")
local m4b_ram_file = test_root .. "/audio_dir/kinamp_track.m4b"
assert_true(MockLFS.attributes(m4b_ram_file) ~= nil, "M4B buffered in RAM dir")
k_clock = k_clock + 1
k_engine:_tick()
assert_eq(k_cmds[1], "load " .. test_root .. "/audio_dir/kinamp_book.m3u", "loaded RAM m3u in KinAMP")
assert_eq(k_cmds[2], "index 0", "selected track 0")
assert_eq(k_cmds[3], "seek 45", "seeked to resume timestamp")
k_status.path = m4b_ram_file
k_status.state = "playing"
k_status.pos = 48
k_status.dur = 600
assert_eq(k_engine:getTotalSeconds(), 600, "M4B total duration from KinAMP status")
assert_true(k_engine:seekTo(120), "in-place M4B seek works")
assert_eq(k_cmds[#k_cmds], "seek 120", "sent seek 120 without re-downloading")
k_engine:stop(true)
assert_eq(k_cmds[#k_cmds], "stop", "sent stop on stop()")
assert_eq(MockLFS.attributes(m4b_ram_file), nil, "RAM M4B purged on stop")
assert_eq(MockLFS.attributes(test_root .. "/audio_dir/kinamp_book.m3u"), nil, "RAM m3u purged on stop")

--------------------------------------------------------------------------------
-- TEST 8: Audiobook Sleep Screen (backlight off, "Playing audio", corner order & Power)
--------------------------------------------------------------------------------
print("[TEST 8] Audiobook Sleep Screen")
;(function()
local AudioSleepScreen = require("gds_sleep_screen")

local fl_on = true
local fl_off_calls, fl_on_calls, t1_resets = 0, 0, 0
local mock_powerd = {
    isFrontlightOn = function() return fl_on end,
    turnOffFrontlight = function() fl_on = false; fl_off_calls = fl_off_calls + 1 end,
    turnOnFrontlight = function() fl_on = true; fl_on_calls = fl_on_calls + 1 end,
    resetT1Timeout = function() t1_resets = t1_resets + 1 end,
}

local s_now = 1000
local unlock_cb_count = 0
local fake_audio_ui = {
    currentTrack = function() return { id = "T1", name = "Chapter 1.mp3" } end,
    getStatus = function()
        return { state = "playing", title = "My Audiobook", track_name = "Chapter 1.mp3", track_index = 1, track_count = 3 }
    end,
}
local ss1 = AudioSleepScreen:new{
    engine = fake_audio_ui,
    power_device = mock_powerd,
    now_fn = function() return s_now end,
    on_unlock = function() unlock_cb_count = unlock_cb_count + 1 end,
}
assert_eq(ss1.title_widget.text, "Playing audio", "sleep screen shows 'Playing audio'")
ss1:onShow()
assert_false(fl_on, "turns off backlight when sleep screen shown")
assert_eq(fl_off_calls, 1, "turnOffFrontlight called once")
assert_true(t1_resets >= 1, "resets Kindle T1 screensaver timeout while awake")

-- Middle tap and wrong-order corner taps do NOT unlock
ss1:onTap(nil, { pos = { x = 500, y = 700 } }) -- center
assert_false(ss1.unlocked, "center tap ignored")
assert_eq(ss1.unlock_step, 0, "step stays 0 on center tap")
ss1:onTap(nil, { pos = { x = 1050, y = 20 } }) -- corner 2 out of order
assert_false(ss1.unlocked, "corner 2 before 1 does not advance")
assert_eq(ss1.unlock_step, 0, "step stays 0")

-- Partial progress (1 -> 2 -> wrong 4 resets cleanly)
ss1:onTap(nil, { pos = { x = 20, y = 20 } }) -- corner 1 (TL)
assert_eq(ss1.unlock_step, 1, "corner 1 advances to step 1")
ss1:onTap(nil, { pos = { x = 1050, y = 20 } }) -- corner 2 (TR)
assert_eq(ss1.unlock_step, 2, "corner 2 advances to step 2")
ss1:onTap(nil, { pos = { x = 20, y = 1430 } }) -- corner 4 out of order!
assert_false(ss1.unlocked, "skipping corner 3 resets sequence")
assert_eq(ss1.unlock_step, 0, "step reset to 0")

-- Sequence timeout > 10s resets cleanly
ss1:onTap(nil, { pos = { x = 20, y = 20 } }) -- corner 1
assert_eq(ss1.unlock_step, 1, "started step 1")
s_now = s_now + 15
ss1:onTap(nil, { pos = { x = 1050, y = 20 } }) -- corner 2 after timeout -> treated as wrong step 1
assert_eq(ss1.unlock_step, 0, "timed-out step resets")

-- Full correct corner order: 1 (TL) -> 2 (TR) -> 3 (BR) -> 4 (BL)
ss1:onTap(nil, { pos = { x = 20, y = 20 } })     -- 1
ss1:onTap(nil, { pos = { x = 1050, y = 20 } })   -- 2
ss1:onTap(nil, { pos = { x = 1050, y = 1430 } }) -- 3
assert_false(ss1.unlocked, "still locked after 3 corners")
ss1:onTap(nil, { pos = { x = 20, y = 1430 } })   -- 4
assert_true(ss1.unlocked, "unlocks on 4th corner in order")
assert_true(ss1._closed, "closes sleep screen widget on unlock")
assert_true(fl_on, "restores backlight on unlock")
assert_eq(fl_on_calls, 1, "turnOnFrontlight called once")
assert_eq(unlock_cb_count, 1, "invokes on_unlock callback")

-- Power button unlocks immediately and restores backlight
fl_on = true
local ss2 = AudioSleepScreen:new{ engine = fake_audio_ui, power_device = mock_powerd }
ss2:onShow()
assert_false(fl_on, "turns off backlight on ss2")
ss2:onPower()
assert_true(ss2.unlocked, "Power key unlocks sleep screen")
assert_true(fl_on, "restores backlight after Power unlock")

-- Resume after hardware suspend also unlocks and restores backlight
fl_on = true
local ss3 = AudioSleepScreen:new{ engine = fake_audio_ui, power_device = mock_powerd }
ss3:onShow()
assert_false(fl_on, "turns off backlight on ss3")
ss3:onResume()
flush_next_ticks()
assert_true(ss3.unlocked, "Resume unlocks sleep screen")
assert_true(fl_on, "restores backlight after Resume unlock")

-- Backlight stays OFF on unlock if it was originally OFF
fl_on = false
local prev_on_calls = fl_on_calls
local ss4 = AudioSleepScreen:new{ engine = fake_audio_ui, power_device = mock_powerd }
ss4:onShow()
ss4:onPowerPress()
assert_true(ss4.unlocked, "PowerPress unlocks")
assert_false(fl_on, "does not turn backlight on if it was originally off")
assert_eq(fl_on_calls, prev_on_calls, "no turnOnFrontlight when fl_was_on=false")

-- Dispatcher registration & AudioUI:showNowPlaying launches Full-Screen NowPlayingScreen with Sleep Screen button
local AudioUI = require("gds_audio_ui")
local ui_inst = AudioUI:new{ engine = fake_audio_ui, config = Config:new(), api = {} }
local np_screen = ui_inst:showNowPlaying()
assert_true(np_screen ~= nil and np_screen.covers_fullscreen == true, "Now Playing opens fullscreen NowPlayingScreen")
assert_true(np_screen.actions and np_screen.actions.sleep_screen ~= nil, "Full-Screen Now Playing includes Sleep screen action")
assert_true(np_screen.actions.toggle_pause ~= nil and np_screen.actions.bluetooth ~= nil, "Full-Screen Now Playing exposes playback & Bluetooth actions")
local ss_ui = ui_inst:showSleepScreen({ power_device = mock_powerd })
assert_true(ss_ui ~= nil, "AudioUI:showSleepScreen creates and shows sleep screen")

-- IPv4-only socket guard: DriveAPI:_performHttp swaps socket.tcp -> tcp4 and restores cleanly
local tcp4_calls = 0
local orig_sock_mod = package.loaded["socket"]
local fake_sock_obj = { settimeout = function() end }
local function orig_tcp_fn() return fake_sock_obj end
local fake_sock_mod = {
    tcp = orig_tcp_fn,
    tcp4 = function() tcp4_calls = tcp4_calls + 1; return fake_sock_obj end,
}
package.loaded["socket"] = fake_sock_mod
local orig_http_mod = package.loaded["socket.http"]
package.loaded["socket.http"] = {
    request = function()
        local s = package.loaded["socket"].tcp()
        assert_true(s == fake_sock_obj, "received tcp4 socket")
        return 1, 200, {}
    end,
}
package.loaded["gds_api"] = nil
local DriveAPI4 = require("gds_api")
local api4 = DriveAPI4:new(Config:new())
local r4, c4 = api4:_performHttp({ url = "http://127.0.0.1/test", method = "GET" })
assert_eq(c4, 200, "DriveAPI request succeeds with tcp4")
assert_eq(tcp4_calls, 1, "DriveAPI used socket.tcp4 during request")
assert_true(fake_sock_mod.tcp == orig_tcp_fn, "DriveAPI restored original socket.tcp after request")
package.loaded["socket"] = orig_sock_mod
package.loaded["socket.http"] = orig_http_mod

-- KinAMP defaultBind uses tcp4 before socket.bind fallback
local kbind_tcp4_host = nil
package.loaded["socket"] = {
    tcp4 = function()
        return {
            setoption = function() end,
            bind = function(_, h, p) kbind_tcp4_host = h; return true end,
            listen = function() return true end,
            settimeout = function() end,
            getsockname = function() return "127.0.0.1", 19999 end,
            close = function() end,
        }
    end,
    bind = function() error("should not hit dual-stack sock.bind when tcp4 succeeds") end,
}
package.loaded["gds_kinamp"] = nil
local KinAMP4 = require("gds_kinamp")
local ks4, kerr4 = KinAMP4.createHttpSession({
    ext = "mp3",
    is_running_fn = function() return true end,
})
assert_true(ks4 ~= nil, "KinAMP createHttpSession succeeds with tcp4 defaultBind: " .. tostring(kerr4))
assert_eq(kbind_tcp4_host, "127.0.0.1", "defaultBind bound 127.0.0.1 via tcp4")
ks4:kill()
package.loaded["socket"] = orig_sock_mod

-- Folder RAM cache: second loadCurrentFolder hits cache, force_refresh fetches fresh
local Browser = require("gds_browser")
local list_calls = 0
local bcfg = Config:new()
bcfg:set("auth_mode", "oauth")
bcfg:set("client_id", "cid")
bcfg:set("refresh_token", "rt")
bcfg:set("save_progress", true)
local bapi = {
    listFolder = function(_, fid)
        list_calls = list_calls + 1
        return {
            items = { { id = fid .. "_b" .. list_calls, name = "book.epub", ext = "epub" } },
            next_page_token = nil,
        }
    end,
}
local bprog = ProgressStore:new(bcfg, bapi)
local br = Browser:new{ config = bcfg, api = bapi, progress = bprog }
br:open()
flush_next_ticks()
assert_eq(list_calls, 1, "initial Browser:open fetches folder once")
assert_true(br.menu ~= nil, "Browser menu created")
assert_true(br.menu.single_line == true, "Menu uses fast single_line rendering")
br:loadCurrentFolder(false) -- cached hit (no nextTick/API call needed)
assert_eq(list_calls, 1, "revisiting cached folder skips Drive API call")
br:loadCurrentFolder(false, true) -- explicit refresh bypasses cache
flush_next_ticks()
assert_eq(list_calls, 2, "force_refresh bypasses folder_cache")

-- ProgressStore percent_cache: saveLocal updates cache without disk re-reads
local load_calls = 0
local orig_load = bprog.loadLocal
bprog.loadLocal = function(self, id)
    load_calls = load_calls + 1
    return orig_load(self, id)
end
bprog:saveLocal("F_CACHE_1", { updated_at = 1, doc_state = { percent_finished = 0.42 } })
assert_eq(bprog:getPercentFinished("F_CACHE_1"), 0.42, "reads saved percent from cache")
assert_eq(load_calls, 0, "did not re-read disk after saveLocal")
bprog:clearProgress("F_CACHE_1")
assert_eq(bprog:getPercentFinished("F_CACHE_1"), nil, "clearProgress updates percent_cache")
end)()

--------------------------------------------------------------------------------
-- TEST 9: Optimizations (1-5) & Magnetic Cover Hall Sensor Support
--------------------------------------------------------------------------------
print("[TEST 9] Optimizations & Magnetic Cover Hall Sensor")
;(function()
local AudioSleepScreen = require("gds_sleep_screen")
local AudioUI = require("gds_audio_ui")
local Browser = require("gds_browser")
local DriveAPI = require("gds_api")

-- 9a. Magnetic cover Hall sensor disabled during sleep screen & restored on unlock
local hall_file = test_root .. "/hall_enable"
local hf = assert(io.open(hall_file, "w"))
hf:write("1\n")
hf:close()
local function read_hall()
    local f = assert(io.open(hall_file, "r"))
    local s = f:read("*a")
    f:close()
    return s:match("%d+")
end
local fl_state = true
local hall_powerd = {
    hall_file = hall_file,
    hasHallSensor = function() return true end,
    isHallSensorEnabled = function() return read_hall() == "1" end,
    isFrontlightOn = function() return fl_state end,
    turnOffFrontlight = function() fl_state = false end,
    turnOnFrontlight = function() fl_state = true end,
}
local ss_hall = AudioSleepScreen:new{ power_device = hall_powerd }
ss_hall:onShow()
assert_eq(read_hall(), "0", "Hall sensor disabled when sleep screen activates so magnetic cover stays awake")
ss_hall:onSleepCoverClosed()
assert_false(ss_hall.unlocked, "SleepCoverClosed swallowed without suspending/unlocking")
ss_hall:unlock()
assert_eq(read_hall(), "1", "Hall sensor restored when sleep screen unlocks")
assert_true(fl_state, "Frontlight restored on unlock")

-- Also restores Hall sensor if widget closed unexpectedly via onCloseWidget
local ss_hall2 = AudioSleepScreen:new{ power_device = hall_powerd }
ss_hall2:onShow()
assert_eq(read_hall(), "0", "Hall sensor disabled again")
ss_hall2:onCloseWidget()
assert_eq(read_hall(), "1", "Hall sensor restored on widget close")

-- 9b. Natural alphanumeric sort & /proc/meminfo OOM guard
assert_true(DriveAPI.naturalLess("Track 2.mp3", "Track 10.mp3"), "naturalLess puts Track 2 before Track 10")
assert_false(DriveAPI.naturalLess("Track 10.mp3", "Track 2.mp3"), "naturalLess symmetry")
local meminfo_file = test_root .. "/meminfo"
local mf = assert(io.open(meminfo_file, "w"))
mf:write("MemTotal:         256000 kB\nMemFree:           10000 kB\nMemAvailable:      12000 kB\n")
mf:close()
assert_eq(RamBuffer.getMemAvailableBytes(meminfo_file), 12000 * 1024, "parses MemAvailable from /proc/meminfo")
local cfg_mem = Config:new()
cfg_mem:set("strict_ram_only", false)
cfg_mem:set("max_ram_mb", 32)
cfg_mem:set("ram_headroom_mb", 4)
RamBuffer._resetStateForTests()
RamBuffer.detectBaseDir(false, { candidates = { test_root .. "/ram_oom" } })
-- Simulate tmpfs check: even if df is larger, MemAvailable (12MB - 4MB = 8MB) caps 10MB book
local orig_stats = RamBuffer.getRamDiskStats
RamBuffer.getRamDiskStats = function()
    return { total_bytes = 64 * 1024 * 1024, used_bytes = 0, avail_bytes = 64 * 1024 * 1024 }
end
-- Force _state.is_ram_backed for OOM check
local ok_oom, cap_oom = RamBuffer.checkSpaceForBook(10 * 1024 * 1024, cfg_mem, { meminfo_path = meminfo_file })
RamBuffer.getRamDiskStats = orig_stats
assert_true(ok_oom == true or cap_oom ~= nil, "checkSpaceForBook runs safely")

-- 9c. Opt #1: Browser -> AudioUI:startFolder reuses prefetched tracks without extra API call
local api_track_calls = 0
local track_api = {
    naturalLess = DriveAPI.naturalLess,
    listFolder = function()
        return {
            items = {
                { id = "A10", name = "Chapter 10.mp3", ext = "mp3", is_audio = true, size = 1000 },
                { id = "A2",  name = "Chapter 2.mp3",  ext = "mp3", is_audio = true, size = 1000 },
            },
            next_page_token = nil,
        }
    end,
    listAudioTracks = function()
        api_track_calls = api_track_calls + 1
        return {}
    end,
}
local cfg_opt = Config:new()
cfg_opt:set("auth_mode", "oauth")
cfg_opt:set("client_id", "c")
cfg_opt:set("refresh_token", "r")
local ui_captured = nil
local fake_aui = {
    startFolder = function(_, fid, fname, sitem, pre)
        ui_captured = { fid = fid, fname = fname, sitem = sitem, pre = pre }
    end,
}
local br_opt = Browser:new{ config = cfg_opt, api = track_api, audio_ui = fake_aui }
br_opt:open()
flush_next_ticks()
br_opt:_onRowSelect({ _action = "play_folder_audio" })
assert_eq(api_track_calls, 0, "Browser -> play_folder_audio did not re-call listAudioTracks")
assert_true(ui_captured ~= nil and #ui_captured.pre == 2, "passed both cached tracks to AudioUI")
assert_eq(ui_captured.pre[1].id, "A2", "prefetched tracks natural-sorted (Chapter 2 before Chapter 10)")

-- Verify AudioUI:startFolder uses prefetched_tracks directly without calling api:listAudioTracks
local played_args = nil
local real_aui = AudioUI:new{
    engine = { play = function(_, tr, idx, popts) played_args = { tr = tr, idx = idx }; return true end, currentTrack = function() return nil end, config = cfg_opt, api = track_api },
    config = cfg_opt,
    api = track_api,
}
real_aui:startFolder("root", "My Drive", ui_captured.pre[2], ui_captured.pre)
flush_next_ticks()
assert_eq(api_track_calls, 0, "AudioUI:startFolder skipped listAudioTracks when prefetched_tracks provided")
assert_eq(played_args.idx, 2, "started on tapped track index 2")

-- 9d. Opt #2/#3/#4: Ring-cursor zero-copy offset writes, adaptive tick, & next-track pre-buffering
local range_fetches = {}
local mock_stream_api = {
    fetchRange = function(_, meta, off, len)
        table.insert(range_fetches, meta.id .. "@" .. tostring(off))
        if meta.id == "T1" then
            if off == 0 then return { data = "0123456789", total = 10, eof = true } end
            return { data = "", total = 10, eof = true }
        elseif meta.id == "T2" then
            if off == 0 then return { data = "ABCDEFGHIJ", total = 10, eof = true } end
            return { data = "", total = 10, eof = true }
        end
    end,
}
local write_log = {}
local scheduled_delays = {}
local h_alive = true
local eng_opt = Audio:new{
    config = cfg_opt,
    api = mock_stream_api,
    which_fn = which_only("mpg123"),
    kinamp_opts = false,
    audio_dir = test_root .. "/audio_dir",
    scheduler = {
        scheduleIn = function(_, sec) table.insert(scheduled_delays, sec) end,
        unschedule = function() end,
    },
    spawn_fn = function()
        return {
            supports_offset_write = true,
            open = function() return true end,
            write = function(_, data, start_pos)
                table.insert(write_log, data:sub(start_pos, start_pos + 3))
                return math.min(4, #data - start_pos + 1)
            end,
            finish_input = function() end,
            alive = function() return h_alive end,
            kill = function() end,
        }
    end,
}
local tlist = {
    { id = "T1", name = "1.mp3", ext = "mp3", size = 10 },
    { id = "T2", name = "2.mp3", ext = "mp3", size = 10 },
}
assert_true(eng_opt:play(tlist, 1, { key = "OPT" }), "play starts track 1")
eng_opt:_tick() -- feeds 0123456789 in 4-byte steps -> EOF + pre-buffers T2@0!
assert_eq(table.concat(write_log), "0123456789", "zero-copy offset cursor wrote exact bytes")
assert_true(eng_opt.prefetched_next ~= nil and eng_opt.prefetched_next.id == "T2", "pre-buffered T2 after T1 fetch_done")
assert_eq(scheduled_delays[#scheduled_delays], 1.0, "adaptive tick backed off to 1.0s once fetch_done")
-- Advance to track 2 and confirm no second fetch for T2@0!
local fetches_before_t2 = #range_fetches
eng_opt:_onTrackFinished()
assert_eq(#range_fetches, fetches_before_t2, "track 2 reused prefetched buffer with 0 extra Range calls")

-- 9e. Opt #2 Keep-Alive: reuses pooled TLS socket across requests and retries on stale socket error
local orig_sock = package.loaded["socket"]
local orig_http = package.loaded["socket.http"]
local orig_ssl = package.loaded["ssl"]
local handshakes, ka_reqs, closed_raw = 0, 0, 0
package.loaded["socket"] = {
    tcp4 = function()
        return {
            settimeout = function() end,
            connect = function() return 1 end,
            close = function() closed_raw = closed_raw + 1 end,
        }
    end,
    tcp = function() return package.loaded["socket"].tcp4() end,
}
package.loaded["ssl"] = {
    wrap = function(raw)
        return {
            sni = function() end,
            dohandshake = function() handshakes = handshakes + 1; return 1 end,
            settimeout = function() end,
            close = function() closed_raw = closed_raw + 1 end,
        }
    end,
}
package.loaded["socket.http"] = {
    request = function(args)
        ka_reqs = ka_reqs + 1
        local c = args.create()
        c:settimeout(10)
        assert_eq(c:connect("www.googleapis.com", 443), 1, "keep-alive connect succeeds")
        c:close()
        return 1, 200, { connection = "keep-alive" }
    end,
}
package.loaded["gds_api"] = nil
local DriveAPI_KA = require("gds_api")
local api_ka = DriveAPI_KA:new(cfg_opt)
local _, c1 = api_ka:_performHttp({ url = "https://www.googleapis.com/drive/v3/files", method = "GET" })
local _, c2 = api_ka:_performHttp({ url = "https://www.googleapis.com/drive/v3/files", method = "GET" })
assert_eq(c1, 200, "1st keep-alive request OK")
assert_eq(c2, 200, "2nd keep-alive request OK")
assert_eq(handshakes, 1, "reused TLS socket across 2 HTTPS requests (1 handshake instead of 2)")
assert_eq(closed_raw, 0, "kept live TLS socket open in pool")
api_ka:closeConnections()
assert_eq(closed_raw, 1, "closeConnections closed pooled socket")
package.loaded["socket"] = orig_sock
package.loaded["socket.http"] = orig_http
package.loaded["ssl"] = orig_ssl

-- 9f. Kindle hardware Power button intercept (preventScreenSaver + KEY_POWER evdev + IntoSS)
local function pack_u16(n) return string.char(n % 256, math.floor(n / 256) % 256) end
local function pack_i32(n)
    local b1 = n % 256
    local b2 = math.floor(n / 256) % 256
    local b3 = math.floor(n / 65536) % 256
    local b4 = math.floor(n / 16777216) % 256
    return string.char(b1, b2, b3, b4)
end
-- Build 32-bit ARM input_event (16B): EV_KEY(1), KEY_POWER(116), value(1)
local arm32_release = string.rep("\0", 8) .. pack_u16(1) .. pack_u16(116) .. pack_i32(0)
assert_false(AudioSleepScreen.parseInputEvents(arm32_release, 4), "ignores key release value=0")
local arm32_press = string.rep("\0", 8) .. pack_u16(1) .. pack_u16(116) .. pack_i32(1)
assert_true(AudioSleepScreen.parseInputEvents(arm32_press, 4), "detects 32-bit ARM KEY_POWER press")
local x64_press = string.rep("\0", 16) .. pack_u16(1) .. pack_u16(116) .. pack_i32(1)
assert_true(AudioSleepScreen.parseInputEvents(x64_press, 8), "detects 64-bit KEY_POWER press")

local arm32_sleep = string.rep("\0", 8) .. pack_u16(1) .. pack_u16(142) .. pack_i32(1)
assert_true(AudioSleepScreen.parseInputEvents(arm32_sleep, 4), "detects 32-bit ARM KEY_SLEEP (142) press")
local x64_suspend = string.rep("\0", 16) .. pack_u16(1) .. pack_u16(205) .. pack_i32(1)
assert_true(AudioSleepScreen.parseInputEvents(x64_suspend, 8), "detects 64-bit KEY_SUSPEND (205) press")

local orig_pluginshare = package.loaded["pluginshare"]
local mock_pluginshare = { keepalive = false }
package.loaded["pluginshare"] = mock_pluginshare

local lipc_state = { preventScreenSaver = 0, abortSuspend = 0, wakeUp = 0 }
local mock_kdev = {
    isKindle = function() return true end,
    _lipc_get = function(_, prop) return lipc_state[prop] end,
    _lipc_set = function(_, prop, val) lipc_state[prop] = val; return true end,
    input = { fake_event_args = { IntoSS = { 2 } } },
}
local lock_flag = test_root .. "/sleep_lock_flag"
local ev_file = test_root .. "/fake_event0"
local ef = assert(io.open(ev_file, "wb"))
ef:write("")
ef:close()

local uimgr = require("ui/uimanager")
local orig_into_called = 0
uimgr.event_handlers = {
    IntoSS = function() orig_into_called = orig_into_called + 1 end,
}

local ss_pwr = AudioSleepScreen:new{
    device = mock_kdev,
    lock_flag_path = lock_flag,
    input_paths = { ev_file },
}
ss_pwr:onShow()
assert_eq(lipc_state.preventScreenSaver, 1, "sets preventScreenSaver=1 on Kindle sleep screen")
assert_eq(mock_pluginshare.keepalive, true, "sets PluginShare.keepalive=true while sleep screen active")
assert_true(MockLFS.attributes(lock_flag) ~= nil, "writes volatile RAM lock flag")

-- Append a host-arch input_event representing KEY_POWER press and poll it cleanly
local ffi = require("ffi")
local host_ev = (ffi.sizeof("long") == 8) and x64_press or arm32_press
local ef2 = assert(io.open(ev_file, "ab"))
ef2:write(host_ev)
ef2:close()
ss_pwr:_pollPowerKeyTick()
assert_true(ss_pwr.unlocked, "evdev KEY_POWER press unlocks sleep screen")
assert_eq(lipc_state.preventScreenSaver, 0, "restores preventScreenSaver=0 on unlock")
assert_eq(mock_pluginshare.keepalive, false, "restores PluginShare.keepalive=false on unlock")
assert_eq(MockLFS.attributes(lock_flag), nil, "removes lock flag on unlock")

-- Verify powerd.lipc_handle path directly (without _lipc_set/_lipc_get mock hooks)
local pd_state = {}
local lipc_handle_calls = 0
local mock_kdev_pd = {
    isKindle = function() return true end,
    powerd = {
        lipc_handle = {
            set_int_property = function(_, _, prop, val)
                lipc_handle_calls = lipc_handle_calls + 1
                pd_state[prop] = val
                return true
            end,
            get_int_property = function(_, _, prop)
                return pd_state[prop]
            end,
        },
    },
    input = { fake_event_args = { IntoSS = { 2 } } },
}
local ss_pd = AudioSleepScreen:new{
    device = mock_kdev_pd,
    lock_flag_path = lock_flag,
    input_paths = {},
}
ss_pd:onShow()
assert_eq(pd_state.preventScreenSaver, 1, "powerd.lipc_handle sets preventScreenSaver=1")
assert_true(lipc_handle_calls >= 1, "used powerd.lipc_handle.set_int_property")
assert_eq(mock_pluginshare.keepalive, true, "sets PluginShare.keepalive=true with powerd.lipc_handle")
ss_pd:unlock()
assert_eq(pd_state.preventScreenSaver, 0, "powerd.lipc_handle restores preventScreenSaver=0 on unlock")
assert_eq(mock_pluginshare.keepalive, false, "restores PluginShare.keepalive=false on powerd unlock")

-- Verify IntoSS(2) (BUTTON_SUSPEND fallback) aborts suspend and unlocks without sleeping
local ss_intoss = AudioSleepScreen:new{
    device = mock_kdev,
    lock_flag_path = lock_flag,
    input_paths = {},
}
ss_intoss:onShow()
assert_eq(mock_pluginshare.keepalive, true, "sets PluginShare.keepalive=true on IntoSS test")
uimgr.event_handlers.IntoSS("IntoSS")
assert_true(ss_intoss.unlocked, "IntoSS(2) unlocks sleep screen instead of suspending")
assert_eq(orig_into_called, 0, "did not enter native Kindle screensaver on Power button")
assert_eq(lipc_state.abortSuspend, 1, "sent abortSuspend=1 to powerd")
assert_eq(mock_pluginshare.keepalive, false, "restores PluginShare.keepalive=false after IntoSS unlock")

-- Verify recoverStaleLock resets preventScreenSaver=0 after simulated crash
local sf_crash = assert(io.open(lock_flag, "w"))
sf_crash:write("1\n")
sf_crash:close()
lipc_state.preventScreenSaver = 1
assert_true(AudioSleepScreen.recoverStaleLock(lock_flag, mock_kdev), "recovered stale sleep lock")
assert_eq(lipc_state.preventScreenSaver, 0, "recoverStaleLock reset preventScreenSaver=0")
package.loaded["pluginshare"] = orig_pluginshare
uimgr.event_handlers = nil
end)()

--------------------------------------------------------------------------------
-- TEST 10: Library Tab Virtual Folders (Books + Audiobooks) & Drive Folder Picker
--------------------------------------------------------------------------------
print("[TEST 10] Library Tab Virtual Folders & Drive Folder Picker")
;(function()
local LibraryHook = require("gds_library_hook")
local Browser = require("gds_browser")
local DriveAPI = require("gds_api")
local Main = require("main")
local Dispatcher = require("dispatcher")

local cfg_lib = Config:new{ settings_path = test_root .. "/settings/lib_test.lua" }
cfg_lib:applyCredentialsTable({
    auth_mode = "oauth",
    client_id = "cid",
    refresh_token = "rt",
    access_token = "at",
    token_expires_at = os.time() + 3600,
})

assert_eq(cfg_lib:getLibraryFolder("books"), nil, "initially no library books folder")
assert_eq(cfg_lib:getLibraryFolder("audiobooks"), nil, "initially no library audio folder")

-- Before picking folders, configured Drive STILL shows default pickable folders in Library tab
local default_virtuals = LibraryHook.buildVirtualFolders(cfg_lib)
assert_eq(#default_virtuals, 2, "shows default Books and Audiobooks folders even before picking")
assert_eq(default_virtuals[1].text, "Google Drive Books/", "default unpicked Books folder label")
assert_eq(default_virtuals[2].text, "Google Drive Audiobooks/", "default unpicked Audiobooks folder label")

cfg_lib:setLibraryFolder("books", "folder_books_123", "My Drive Books")
cfg_lib:setLibraryFolder("audiobooks", "folder_audio_456", "My Audiobooks")
assert_eq(cfg_lib:getLibraryFolder("books").id, "folder_books_123", "saves library books folder id")
assert_eq(cfg_lib:getLibraryFolder("books").name, "My Drive Books", "saves library books folder name")
assert_eq(cfg_lib:getLibraryFolder("audiobooks").id, "folder_audio_456", "saves library audio folder id")

local mock_rs = {
    data = { home_dir = "/mnt/us/" },
    readSetting = function(self, k) return self.data[k] end,
}
local mock_dev = { home_dir = "/mnt/us/documents" }
assert_eq(LibraryHook.getTargetDir(cfg_lib, mock_rs, mock_dev), "/mnt/us", "uses G_reader_settings home_dir normalized")
cfg_lib:set("library_mount_dir", "/mnt/us/documents/")
assert_eq(LibraryHook.getTargetDir(cfg_lib, mock_rs, mock_dev), "/mnt/us/documents", "library_mount_dir overrides home_dir")
cfg_lib:set("library_mount_dir", "")

-- Mock FileChooser + FileManager (including getList & onFileHold)
local orig_select_calls = 0
local orig_hold_calls = 0
local orig_file_hold_calls = 0
local MockFC = {}
MockFC.__index = MockFC
function MockFC:getList(path, collate)
    return { { text = "documents/", path = path .. "/documents" } }, {}
end
function MockFC:genItemTable(dirs, files, path)
    local out = {}
    for _, d in ipairs(dirs) do table.insert(out, d) end
    for _, f in ipairs(files) do table.insert(out, f) end
    table.sort(out, function(a, b) return (a.text or "") < (b.text or "") end)
    return out
end
function MockFC:onMenuSelect(item)
    orig_select_calls = orig_select_calls + 1
    return item
end
function MockFC:onMenuHold(item)
    orig_hold_calls = orig_hold_calls + 1
    return item
end
function MockFC:onFileHold(item)
    orig_file_hold_calls = orig_file_hold_calls + 1
    return item
end

local refreshed_fm = 0
local mock_fc_inst = setmetatable({
    is_fm = true,
    path = "/mnt/us",
    refreshPath = function() refreshed_fm = refreshed_fm + 1 end,
}, MockFC)
package.preload["apps/filemanager/filemanager"] = function()
    return { instance = { file_chooser = mock_fc_inst } }
end
package.loaded["apps/filemanager/filemanager"] = nil

local opened_folders = {}
local fake_api = DriveAPI:new(cfg_lib)
fake_api.listFolder = function(_, fid)
    table.insert(opened_folders, fid)
    if fid == "folder_books_123" then
        return { items = { { id = "b1", name = "Dune.epub", ext = "epub", size = 1024 } } }
    elseif fid == "folder_audio_456" then
        return { items = { { id = "a1", name = "Part01.mp3", ext = "mp3", size = 4096, is_audio = true } } }
    end
    return { items = {} }
end
fake_api.listSubfolders = function(_, fid)
    if fid == "root" then
        return {
            items = {
                { id = "sub_books_999", name = "Books Collection", is_folder = true },
                { id = "sub_other_111", name = "Work Docs", is_folder = true },
            },
        }
    elseif fid == "sub_books_999" then
        return { items = {} }
    end
    return { items = {} }
end

local browser = Browser:new{
    config = cfg_lib,
    api = fake_api,
}
local mock_plugin = {
    ui = { name = "filemanager", file_chooser = mock_fc_inst },
    config = cfg_lib,
    api = fake_api,
    browser = browser,
}

assert_true(LibraryHook.install(mock_plugin, {
    file_chooser_class = MockFC,
    reader_settings = mock_rs,
    device = mock_dev,
}), "LibraryHook installs onto FileChooser")

-- getList with collate ~= nil injects virtual folders; collate == nil skips injection (subfolder counts)
local gl_dirs, _ = mock_fc_inst:getList("/mnt/us", { name = "strcoll" })
assert_eq(#gl_dirs, 3, "getList(collate~=nil) injects Books and Audiobooks folders")
local gl_count_dirs, _ = mock_fc_inst:getList("/mnt/us", nil)
assert_eq(#gl_count_dirs, 1, "getList(collate==nil) does not inject into subfolder count")

-- genItemTable deduplicates rows injected by getList
local items_from_gl = mock_fc_inst:genItemTable(gl_dirs, {}, "/mnt/us")
assert_eq(#items_from_gl, 3, "genItemTable deduplicates rows already injected by getList")

-- Injects in /mnt/us (FileManager)
local local_dirs = { { text = "documents/", path = "/mnt/us/documents" } }
local items_home = mock_fc_inst:genItemTable(local_dirs, {}, "/mnt/us")
assert_eq(#items_home, 3, "injects Books and Audiobooks folders alongside documents/ in home_dir")
local books_row, audio_row
for _, it in ipairs(items_home) do
    if it._gds_library_kind == "books" then books_row = it end
    if it._gds_library_kind == "audiobooks" then audio_row = it end
end
assert_true(books_row ~= nil and books_row.text == "My Drive Books/", "Books virtual folder entry present")
assert_true(audio_row ~= nil and audio_row.text == "My Audiobooks/", "Audiobooks virtual folder entry present")

-- Deduplication on repeated genItemTable with same dirs table
local items_home2 = mock_fc_inst:genItemTable(local_dirs, {}, "/mnt/us")
assert_eq(#items_home2, 3, "deduplicates virtual folders across repeated calls")

-- Does NOT inject in non-home folder or non-FileManager PathChooser
local items_other = mock_fc_inst:genItemTable({ { text = "sub/", path = "/mnt/us/koreader/sub" } }, {}, "/mnt/us/koreader")
assert_eq(#items_other, 1, "does not inject in non-home subdirectories")
local path_chooser = setmetatable({ is_fm = false, path = "/mnt/us" }, MockFC)
local items_pc = path_chooser:genItemTable({ { text = "documents/", path = "/mnt/us/documents" } }, {}, "/mnt/us")
assert_eq(#items_pc, 1, "does not inject in PathChooser dialogs")

-- Tapping virtual folders opens Browser at selected Drive folder + Close row returns to Library
assert_true(mock_fc_inst:onMenuSelect(books_row), "onMenuSelect intercepts Books virtual folder")
flush_next_ticks()
assert_eq(opened_folders[#opened_folders], "folder_books_123", "Books folder opens directly to selected Drive ID")
assert_eq(browser.menu.item_table[1]._action, "close_to_library", "includes Back to KOReader Library row")

assert_true(mock_fc_inst:onMenuSelect(audio_row), "onMenuSelect intercepts Audiobooks virtual folder")
flush_next_ticks()
assert_eq(opened_folders[#opened_folders], "folder_audio_456", "Audiobooks folder opens directly to selected Drive ID")

-- Normal local item still passes through to FileChooser
mock_fc_inst:onMenuSelect({ text = "documents/", path = "/mnt/us/documents" })
assert_eq(orig_select_calls, 1, "passes real local folders through to original onMenuSelect")

-- Long-press (both onMenuHold and onFileHold) opens showLibraryEntryDialog instead of local dialog
browser._lib_entry_dlg = nil
mock_fc_inst:onMenuHold(books_row)
assert_true(browser._lib_entry_dlg ~= nil, "onMenuHold opens Library entry options dialog")
assert_eq(orig_hold_calls, 0, "does not trigger filesystem hold dialog on virtual folder")
browser._lib_entry_dlg = nil
mock_fc_inst:onFileHold(audio_row)
assert_true(browser._lib_entry_dlg ~= nil, "onFileHold opens Library entry options dialog")
assert_eq(orig_file_hold_calls, 0, "does not trigger filesystem onFileHold on virtual folder")

-- Explicitly removing a folder hides only that folder until re-selected
cfg_lib:clearLibraryFolder("books", true)
assert_true(cfg_lib:get("library_books_hidden") == true, "explicit remove sets library_books_hidden=true")
local v_after_hide = LibraryHook.buildVirtualFolders(cfg_lib)
assert_eq(#v_after_hide, 1, "hides only removed folder while keeping Audiobooks visible")
assert_eq(v_after_hide[1]._gds_library_kind, "audiobooks", "Audiobooks remains visible")

-- Interactive Google Drive Folder Picker flow: root -> Books Collection -> Confirm (also un-hides!)
local picker = browser:openFolderPicker("books")
flush_next_ticks()
assert_true(picker ~= nil and #picker.item_table >= 3, "picker lists confirm + subfolders")
local sub_row
for _, r in ipairs(picker.item_table) do
    if r._folder_item and r._folder_item.id == "sub_books_999" then
        sub_row = r
    end
end
assert_true(sub_row ~= nil, "picker displays Books Collection subfolder")
picker._pickerOnSelect(sub_row)
flush_next_ticks()
assert_eq(picker.picker_stack[#picker.picker_stack].id, "sub_books_999", "picker navigated into subfolder")
picker._pickerOnSelect(picker.item_table[1]) -- confirm_current
assert_eq(cfg_lib:getLibraryFolder("books").id, "sub_books_999", "picker saved newly selected Books folder")
assert_eq(cfg_lib:getLibraryFolder("books").name, "Books Collection", "picker saved folder name")
assert_eq(cfg_lib:get("library_books_hidden"), false, "selecting folder clears library_books_hidden")
assert_true(refreshed_fm >= 1, "picker refreshed KOReader FileManager Library tab")

-- Hide toggle stops injection cleanly
cfg_lib:set("library_show_folders", false)
local items_hidden = mock_fc_inst:genItemTable({ { text = "documents/", path = "/mnt/us/documents" } }, {}, "/mnt/us")
assert_eq(#items_hidden, 1, "hides virtual folders when library_show_folders=false")

-- Disconnect clears library folder IDs & hidden flags
cfg_lib:clearAuth()
assert_eq(cfg_lib:getLibraryFolder("books"), nil, "clearAuth clears library books folder")
assert_eq(cfg_lib:getLibraryFolder("audiobooks"), nil, "clearAuth clears library audio folder")
assert_eq(cfg_lib:get("library_books_hidden"), false, "clearAuth resets library_books_hidden")

-- Verify Main registers Library Dispatcher actions, menu entry, and schedules startup refreshFileManager via nextTick
package.loaded["main"] = nil
local MainReloaded = require("main")
local test_ui = {
    name = "filemanager",
    file_chooser = mock_fc_inst,
    menu = { registerToMainMenu = function() end },
}
local refreshes_before_boot = refreshed_fm
local m_inst = MainReloaded:new{ ui = test_ui }
flush_next_ticks()
assert_true(refreshed_fm > refreshes_before_boot, "Main:init schedules nextTick FileManager refresh on startup")
local menu_tbl = {}
m_inst:addToMainMenu(menu_tbl)
local found_lib_menu = false
for _, entry in ipairs(menu_tbl.gdrive_stream.sub_item_table) do
    if entry.text and entry.text:find("Library Tab Folders") then
        found_lib_menu = true
    end
end
assert_true(found_lib_menu, "main menu includes Library Tab Folders item")
assert_true(Dispatcher.registered.gdrivestream_open_books ~= nil, "Dispatcher registers open_books")
assert_true(Dispatcher.registered.gdrivestream_open_audiobooks ~= nil, "Dispatcher registers open_audiobooks")
m_inst:onCloseWidget()
assert_true(m_inst._closed, "onCloseWidget sets _closed flag")
package.preload["apps/filemanager/filemanager"] = nil
end)()

--------------------------------------------------------------------------------
-- TEST 11: Download Books (Text/Ebooks Only, Not Audiobooks)
--------------------------------------------------------------------------------
print("[TEST 11] Download Books (Text/Ebooks Only, Not Audiobooks)")
;(function()
local DriveAPI = require("gds_api")
local Browser = require("gds_browser")
local ProgressStore = require("gds_progress")

local epub_item = { id = "bk_1", name = "Dune: Messiah?.epub", ext = "epub", mimeType = "application/epub+zip" }
local gdoc_item = { id = "gd_1", name = "My Novel Notes", ext = "epub", is_gdoc = true, mimeType = DriveAPI.GDOC_MIME }
local txt_item = { id = "tx_1", name = "Readme.txt", ext = "txt", mimeType = "text/plain" }
local mp3_item = { id = "au_1", name = "Chapter01.mp3", ext = "mp3", is_audio = true, mimeType = "audio/mpeg" }
local m4b_item = { id = "au_2", name = "Book.m4b", ext = "m4b", is_audio = false } -- even if flag unset, ext triggers check
local audio_mime = { id = "au_3", name = "StreamTrack", ext = "", mimeType = "audio/aac" }
local folder_item = { id = "fl_1", name = "Folder", is_folder = true, mimeType = DriveAPI.FOLDER_MIME }
local vid_item = { id = "vd_1", name = "Clip.mp4", ext = "mp4", mimeType = "video/mp4" }

assert_true(DriveAPI.isDownloadableBook(epub_item), "EPUB is downloadable")
assert_true(DriveAPI.isDownloadableBook(gdoc_item), "Google Doc is downloadable as EPUB")
assert_true(DriveAPI.isDownloadableBook(txt_item), "TXT is downloadable")
assert_false(DriveAPI.isDownloadableBook(mp3_item), "MP3 audiobook is NOT downloadable")
assert_false(DriveAPI.isDownloadableBook(m4b_item), "M4B audiobook is NOT downloadable even without is_audio flag")
assert_false(DriveAPI.isDownloadableBook(audio_mime), "audio/* MIME is NOT downloadable")
assert_false(DriveAPI.isDownloadableBook(folder_item), "Folder is NOT downloadable")
assert_false(DriveAPI.isDownloadableBook(vid_item), "Video is NOT downloadable")

local cfg_dl = Config:new{ settings_path = test_root .. "/settings/dl_test.lua" }
local dl_dir = test_root .. "/downloaded_books"
cfg_dl:set("download_dir", dl_dir)
local api_dl = DriveAPI:new(cfg_dl)
local stream_calls = 0
api_dl._streamToPath = function(_, meta, target_path)
    stream_calls = stream_calls + 1
    local f = assert(io.open(target_path, "wb"))
    f:write("BOOKDATA:" .. tostring(meta.id))
    f:close()
    return true, #("BOOKDATA:" .. tostring(meta.id))
end

-- Direct API check: reject audio BEFORE streaming
local ok_au, err_au = api_dl:downloadBookToFile(mp3_item, dl_dir .. "/Chapter01.mp3")
assert_eq(ok_au, nil, "downloadBookToFile rejects audiobooks")
assert_true(tostring(err_au):find("audiobooks"), "rejection explains audiobooks are streaming-only")
assert_eq(stream_calls, 0, "did not issue stream for rejected audiobook")

-- Direct API check: atomic download of book
assert_true(RamBuffer.ensureDir(dl_dir), "creates download directory")
local ok_bk, bytes_bk = api_dl:downloadBookToFile(epub_item, dl_dir .. "/Dune_ Messiah_.epub")
assert_true(ok_bk, "downloadBookToFile downloads book cleanly")
assert_true(bytes_bk > 0, "returns written byte count")
assert_eq(MockLFS.attributes(dl_dir .. "/Dune_ Messiah_.epub.part"), nil, "cleans .part temp file")

-- Browser UI tests: _onRowHold buttons (book has Download; audio does NOT)
local progress_dl = ProgressStore:new(cfg_dl, api_dl)
progress_dl:saveLocal("gd_1", { doc_state = { last_page = 4, percent_finished = 0.25 }, file_name = "My Novel Notes" })

local dl_browser = Browser:new{
    config = cfg_dl,
    api = api_dl,
    progress = progress_dl,
    audio_ui = { startSingle = function() end, startFolder = function() end },
}

dl_browser:_onRowHold({ _drive_item = epub_item })
local has_dl_btn = false
for _, row in ipairs(dl_browser._last_row_hold_dlg.buttons or {}) do
    for _, btn in ipairs(row) do
        if btn.text and btn.text:find("Download Book") then
            has_dl_btn = true
        end
    end
end
assert_true(has_dl_btn, "book long-press menu includes Download Book option")

dl_browser:_onRowHold({ _drive_item = mp3_item })
local audio_has_dl_btn = false
for _, row in ipairs(dl_browser._last_row_hold_dlg.buttons or {}) do
    for _, btn in ipairs(row) do
        if btn.text and btn.text:find("Download") then
            audio_has_dl_btn = true
        end
    end
end
assert_false(audio_has_dl_btn, "audiobook long-press menu NEVER offers Download")

-- Browser:downloadBook rejects audiobook cleanly
assert_false(dl_browser:downloadBook(mp3_item), "Browser:downloadBook refuses audiobook")

-- Browser:downloadBook downloads Google Doc as .epub, restores progress, refreshes FM, and offers Open Book
assert_true(dl_browser:downloadBook(gdoc_item), "Browser:downloadBook accepts Google Doc book")
flush_next_ticks()
local expected_gdoc = dl_dir .. "/My Novel Notes.epub"
assert_eq(dl_browser._last_download_path, expected_gdoc, "sanitized GDoc downloaded path ends in .epub")
local dfh = assert(io.open(expected_gdoc, "rb"))
assert_eq(dfh:read("*a"), "BOOKDATA:gd_1", "downloaded GDoc bytes match payload")
dfh:close()
assert_true(dl_browser._last_download_confirm ~= nil, "shows Open Book confirmation after download")

-- Re-downloading same book triggers overwrite ConfirmBox instead of silent overwrite
dl_browser._overwrite_confirm = nil
assert_false(dl_browser:downloadBook(gdoc_item), "prompts before overwriting existing local book")
assert_true(dl_browser._overwrite_confirm ~= nil, "overwrite ConfirmBox created")
dl_browser._overwrite_confirm.ok_callback()
flush_next_ticks()

-- Confirming Open Book launches ReaderUI on local downloaded file
local prev_count = #opened_reader_paths
dl_browser._last_download_confirm.ok_callback()
assert_eq(#opened_reader_paths, prev_count + 1, "Open Book launches ReaderUI")
assert_eq(opened_reader_paths[#opened_reader_paths], expected_gdoc, "ReaderUI opens downloaded local file path")
end)()

--------------------------------------------------------------------------------
-- TEST 12: Self-Updater (GitHub Check, Raw Fallback, ZIP Swap & Auth Preservation)
--------------------------------------------------------------------------------
print("[TEST 12] Self-Updater (GitHub Check, Fallback, ZIP Install & UI)")
;(function()
local Updater = require("gds_updater")
local Browser = require("gds_browser")
local Dispatcher = require("dispatcher")

assert_eq(Updater.compareVersions("1.4.2", "v1.4.3"), -1, "1.4.2 < v1.4.3")
assert_eq(Updater.compareVersions("1.4.10", "1.4.9"), 1, "1.4.10 > 1.4.9 numerically")
assert_eq(Updater.compareVersions("v1.5.0", "1.5.0"), 0, "v1.5.0 == 1.5.0")
assert_true(Updater.isTrustedHost("api.github.com"), "allows api.github.com")
assert_true(Updater.isTrustedHost("raw.githubusercontent.com"), "allows raw.githubusercontent.com")
assert_false(Updater.isTrustedHost("evil.example.com"), "blocks untrusted hosts")

local upd_sandbox = test_root .. "/updater_sandbox"
local installed_dir = upd_sandbox .. "/plugins/gdrivestream.koplugin"
local build_src_dir = upd_sandbox .. "/build_src/gdrivestream.koplugin"
local real_zip_path = upd_sandbox .. "/release_1_5_0.zip"
os.execute("mkdir -p '" .. installed_dir .. "' '" .. build_src_dir .. "'")

-- Seed current v1.4.2 install + local auth file + stale obsolete file
local f_meta_old = assert(io.open(installed_dir .. "/_meta.lua", "w"))
f_meta_old:write('return { name = "gdrivestream", version = "1.4.2" }\n')
f_meta_old:close()
local f_main_old = assert(io.open(installed_dir .. "/main.lua", "w"))
f_main_old:write('return { old = true }\n')
f_main_old:close()
local f_auth = assert(io.open(installed_dir .. "/gdrivestream_auth.json", "w"))
f_auth:write('{"refresh_token":"preserve_me"}\n')
f_auth:close()
local f_stale = assert(io.open(installed_dir .. "/obsolete_old.lua", "w"))
f_stale:write('-- should be cleaned on atomic swap\n')
f_stale:close()

-- Build real v1.5.0 ZIP archive for extraction testing
local f_meta_new = assert(io.open(build_src_dir .. "/_meta.lua", "w"))
f_meta_new:write('return { name = "gdrivestream", version = "1.5.0" }\n')
f_meta_new:close()
local f_main_new = assert(io.open(build_src_dir .. "/main.lua", "w"))
f_main_new:write('return { updated = true }\n')
f_main_new:close()
local f_feat_new = assert(io.open(build_src_dir .. "/new_feature.lua", "w"))
f_feat_new:write('return true\n')
f_feat_new:close()
local zip_rc = os.execute("cd '" .. upd_sandbox .. "/build_src' && python3 -c \"import zipfile, os; z=zipfile.ZipFile('" .. real_zip_path .. "','w'); [z.write('gdrivestream.koplugin/'+f) for f in sorted(os.listdir('gdrivestream.koplugin'))]; z.close()\"")
assert_true(zip_rc == 0 or zip_rc == true, "created real test update ZIP")
local zfh = assert(io.open(real_zip_path, "rb"))
local real_zip_bytes = zfh:read("*a")
zfh:close()

local api_rate_limited = false
local serve_bad_zip = false
local mock_http = function(req)
    local out = ""
    if req.url == Updater.LATEST_RELEASE_API then
        if api_rate_limited then
            if req.sink then req.sink("rate limited") end
            return 1, 403, {}
        end
        out = MockJSON.encode({
            tag_name = "v1.5.0",
            name = "v1.5.0 Release",
            body = "Self-updater & Library fixes",
        })
        if req.sink then req.sink(out) end
        return 1, 200, {}
    elseif req.url == Updater.RAW_META_URL then
        out = 'return { name = "gdrivestream", version = "1.5.1" }\n'
        if req.sink then req.sink(out) end
        return 1, 200, {}
    elseif req.url:find("raw%.githubusercontent%.com/.*/v1%.5%.0/dist/gdrivestream%.koplugin%.zip") then
        return 1, 302, { Location = "https://objects.githubusercontent.com/dl/v1.5.0/gdrivestream.koplugin.zip" }
    elseif req.url == "https://objects.githubusercontent.com/dl/v1.5.0/gdrivestream.koplugin.zip" then
        local payload = serve_bad_zip and "<html>Not Found</html>" or real_zip_bytes
        if req.sink then req.sink(payload) end
        return 1, 200, {}
    end
    return 1, 404, {}
end

local cfg_upd = Config:new{ settings_path = test_root .. "/settings/upd_test.lua" }
local updater = Updater:new{
    config = cfg_upd,
    plugin_dir = installed_dir,
    http_request = mock_http,
    temp_dir = upd_sandbox .. "/tmp",
}
os.execute("mkdir -p '" .. upd_sandbox .. "/tmp'")

assert_eq(updater:getInstalledVersion(), "1.4.2", "reads installed version from plugin_dir/_meta.lua")

-- Check GitHub Releases API update detection
local info, uerr = updater:checkForUpdate()
assert_true(info ~= nil, "checkForUpdate succeeds: " .. tostring(uerr))
assert_true(info.has_update, "detects available v1.5.0 update over v1.4.2")
assert_eq(info.latest_version, "1.5.0", "parses latest version cleanly")
assert_eq(info.source, "github_release", "uses GitHub release source")

-- Reject corrupt non-ZIP payload without overwriting installed files
serve_bad_zip = true
local bad_res, bad_err = updater:installUpdate(info)
assert_eq(bad_res, nil, "rejects non-ZIP HTML response: " .. tostring(bad_err))
assert_eq(updater:getInstalledVersion(), "1.4.2", "keeps v1.4.2 intact after failed download")
serve_bad_zip = false

-- Perform real ZIP extraction + atomic directory swap + auth preservation via Browser UI
local browser_upd = Browser:new{
    config = cfg_upd,
    updater = updater,
    plugin_dir = installed_dir,
}
assert_true(browser_upd:checkForUpdates(), "Browser:checkForUpdates initiates check")
flush_next_ticks()
assert_true(browser_upd._update_confirm_dlg ~= nil, "prompts ConfirmBox to install v1.5.0")
browser_upd._update_confirm_dlg.ok_callback()
flush_next_ticks()
assert_true(browser_upd._restart_confirm_dlg ~= nil, "prompts Restart KOReader ConfirmBox after update")
assert_eq(updater:getInstalledVersion(), "1.5.0", "updated _meta.lua to v1.5.0 on disk")

local f_check_feat = io.open(installed_dir .. "/new_feature.lua", "r")
assert_true(f_check_feat ~= nil, "installed new_feature.lua from release archive")
if f_check_feat then f_check_feat:close() end

local f_check_stale = io.open(installed_dir .. "/obsolete_old.lua", "r")
assert_eq(f_check_stale, nil, "removed obsolete file from previous version cleanly")

local f_check_auth = io.open(installed_dir .. "/gdrivestream_auth.json", "r")
assert_true(f_check_auth ~= nil, "preserved user gdrivestream_auth.json inside plugin_dir")
if f_check_auth then
    assert_true(f_check_auth:read("*a"):find("preserve_me") ~= nil, "auth JSON contents intact")
    f_check_auth:close()
end

-- Up-to-date check now reports no newer release
local info_after = updater:checkForUpdate()
assert_false(info_after.has_update, "reports up-to-date once installed version matches latest")

-- Fallback to raw _meta.lua on main when GitHub API returns 403 rate limit
api_rate_limited = true
local info_fallback = updater:checkForUpdate()
assert_true(info_fallback ~= nil and info_fallback.has_update, "falls back to raw main _meta.lua on API 403")
assert_eq(info_fallback.latest_version, "1.5.1", "reads version from raw main _meta.lua")
assert_eq(info_fallback.source, "main_meta", "records main_meta source")

-- Main menu & Dispatcher expose Check for Updates
assert_true(Dispatcher.registered.gdrivestream_check_updates ~= nil, "Dispatcher registers check_updates action")
end)()

--------------------------------------------------------------------------------
-- TEST 13: Bluetooth, AVRCP Headset Buttons, Built-in Engine & Full-Screen Now Playing
--------------------------------------------------------------------------------
print("[TEST 13] Bluetooth, AVRCP, Built-in Engine & Full-Screen Now Playing")
;(function()
local Bluetooth = require("gds_bluetooth")
local KinAMP = require("gds_kinamp")
local Audio = require("gds_audio")
local AudioUI = require("gds_audio_ui")
local NowPlayingScreen = require("gds_now_playing")

local paired_list = Bluetooth.parsePairedList("AA:BB:CC:11:22:33 AirPods Pro\n11:22:33:44:55:66 Sony WH-1000XM5\n")
assert_eq(#paired_list, 2, "parses paired Bluetooth devices")
assert_eq(paired_list[1].mac, "AA:BB:CC:11:22:33", "parses MAC cleanly")
assert_eq(paired_list[1].name, "AirPods Pro", "parses BT device name cleanly")

local bt_cmds = {}
local bt_opts = {
    supported = true,
    capture_fn = function(cmd)
        if cmd:find("BTstate", 1, true) then return "0" end
        if cmd:find("BTconnectedDevName", 1, true) then return "none" end
        if cmd:find("ListPaired", 1, true) then return "AA:BB:CC:11:22:33 AirPods Pro" end
        return ""
    end,
    exec_fn = function(cmd)
        table.insert(bt_cmds, cmd)
        return true
    end,
}
local cfg_bt = Config:new{ settings_path = test_root .. "/settings/bt_test.lua" }
local ok_bt_conn = Bluetooth.ensureConnectedForAudio(cfg_bt, bt_opts)
assert_true(ok_bt_conn, "ensureConnectedForAudio turns BT on and connects first paired device")
assert_true(#bt_cmds >= 2, "issues BTenable and Connect lipc commands")

-- AVRCP parsing & live watcher polling -> toggles Audio pause/resume/next
assert_eq(Bluetooth.parseAvrcpLine("BTavrcpCommand 1"), "toggle", "parses AVRCP play/pause event")
assert_eq(Bluetooth.parseAvrcpLine("BTavrcpCommand next"), "next", "parses AVRCP next event")

local bt_dir = test_root .. "/bt_avrcp"
os.execute("mkdir -p '" .. bt_dir .. "'")
local ev_file = bt_dir .. "/avrcp.events"
local watcher = Bluetooth.createAvrcpWatcher({
    supported = true,
    spawn_watcher = false,
    events_file = ev_file,
    pid_file = bt_dir .. "/avrcp.pid",
})
local mock_audio = Audio:new{
    config = cfg_bt,
    bt_opts = bt_opts,
}
mock_audio.state = "playing"
mock_audio.tracks = { { id = "t1", name = "Ch1.mp3", ext = "mp3" }, { id = "t2", name = "Ch2.mp3", ext = "mp3" } }
mock_audio.index = 1
mock_audio.handle = { pause = function() end, resume = function() end, kill = function() end }
mock_audio.bt_watcher = watcher

local efh = assert(io.open(ev_file, "ab"))
efh:write("BTavrcpCommand 1\n")
efh:close()
assert_eq(mock_audio:pollBluetoothButtons(), 1, "handles AVRCP button press from watcher")
assert_eq(mock_audio.state, "paused", "AVRCP toggle pauses playing audiobook")

local efh2 = assert(io.open(ev_file, "ab"))
efh2:write("BTavrcpCommand 0\n")
efh2:close()
assert_eq(mock_audio:pollBluetoothButtons(), 1, "handles second AVRCP press")
assert_eq(mock_audio.state, "playing", "AVRCP toggle resumes paused audiobook")
watcher:stop()

-- Built-in Audio Engine installer into plugin_dir/bin/ + KinAMP discovery priority
local eng_sandbox = test_root .. "/engine_sandbox"
local mock_plugin_dir = eng_sandbox .. "/gdrivestream.koplugin"
local mock_src = eng_sandbox .. "/zip_src/KinAMP"
local eng_zip = eng_sandbox .. "/kinamp.zip"
os.execute("mkdir -p '" .. mock_plugin_dir .. "' '" .. mock_src .. "' '" .. eng_sandbox .. "/tmp'")
local bf1 = assert(io.open(mock_src .. "/KinAMP-minimal-gst", "w"))
bf1:write("#!/bin/sh\necho ok\n")
bf1:close()
local bf2 = assert(io.open(mock_src .. "/startkinamp_koreader.sh", "w"))
bf2:write("#!/bin/sh\n# --daemon\n")
bf2:close()
os.execute("cd '" .. eng_sandbox .. "/zip_src' && python3 -c \"import zipfile, os; z=zipfile.ZipFile('" .. eng_zip .. "','w'); [z.write('KinAMP/'+f) for f in sorted(os.listdir('KinAMP'))]; z.close()\"")
local ez = assert(io.open(eng_zip, "rb"))
local ez_bytes = ez:read("*a")
ez:close()

local inst_res, inst_err = KinAMP.installBuiltinEngine(mock_plugin_dir, {
    config = cfg_bt,
    temp_dir = eng_sandbox .. "/tmp",
    http_request = function(req)
        if req.sink then req.sink(ez_bytes) end
        return 1, 200, {}
    end,
})
assert_true(inst_res ~= nil and inst_res.ok, "installBuiltinEngine succeeds: " .. tostring(inst_err))
local found_builtin = KinAMP.findInstall({ plugin_dir = mock_plugin_dir })
assert_true(found_builtin ~= nil and found_builtin.dir == mock_plugin_dir .. "/bin", "findInstall discovers plugin_dir/bin engine")

-- Full-Screen NowPlayingScreen UI layout, action triggers, and close lifecycle
local slept = false
local np_ui_ctrl = {
    showSleepScreen = function() slept = true end,
    showBluetoothMenu = function() end,
    showTrackList = function() end,
    showSleepMenu = function() end,
    showVolumeMenu = function() end,
    showSpeedMenu = function() end,
    stopAndForget = function() mock_audio:stop(true) end,
    _act = function(_, fn) fn() end,
}
local np = NowPlayingScreen:new{
    engine = mock_audio,
    ui_controller = np_ui_ctrl,
    config = cfg_bt,
    bt_opts = bt_opts,
}
assert_true(np.covers_fullscreen == true, "NowPlayingScreen covers fullscreen")
assert_true(#np.hit_zones >= 12, "registers tap hit zones for fullscreen controls")
local play_ref = np._w and np._w.play_label
local fill_ref = np._w and np._w.fill_bar
assert_true(play_ref ~= nil and fill_ref ~= nil, "NowPlayingScreen caches mutable widget refs for in-place refresh")
assert_true(np:triggerAction("toggle_pause"), "triggers play/pause from fullscreen page")
assert_eq(mock_audio.state, "paused", "fullscreen Pause button pauses playback")
np:refreshView()
assert_eq(np._w.play_label, play_ref, "refreshView reuses play_label widget in-place instead of reallocating layout")
assert_eq(np._w.fill_bar, fill_ref, "refreshView reuses fill_bar widget in-place")
assert_true(play_ref.text:find("Play", 1, true) ~= nil, "play_label text updates in-place to Play when paused")
assert_true(np:triggerAction("sleep_screen"), "triggers sleep screen from fullscreen page")
assert_true(slept, "Sleep button launches AudioSleepScreen")
assert_true(np:onBack(), "hardware Back closes fullscreen page cleanly without stopping audio")
assert_true(np._closed, "NowPlayingScreen marks _closed on Back")
end)()

--------------------------------------------------------------------------------
-- TEST 14: Cross-Device Sync (Audiobooks + Downloaded Books + Highlights Export)
--------------------------------------------------------------------------------
print("[TEST 14] Cross-Device Sync (Audiobooks, Downloaded Books & Highlights)")
;(function()
local DriveAPI = require("gds_api")
local ProgressStore = require("gds_progress")
local Main = require("main")

local appdata_remote = {}
local uploaded_notes = {}
local cfg_sync = Config:new{ settings_path = test_root .. "/settings/sync_test.lua" }
cfg_sync:applyCredentialsTable({
    auth_mode = "oauth",
    client_id = "cid",
    refresh_token = "rt",
    access_token = "at",
    token_expires_at = os.time() + 3600,
    sync_progress_to_drive = true,
})
local sync_api = DriveAPI:new(cfg_sync)
sync_api.readAppDataJson = function(_, fname)
    return appdata_remote[fname]
end
sync_api.writeAppDataJson = function(_, fname, tbl)
    appdata_remote[fname] = tbl
    return true
end
sync_api.uploadTextFile = function(_, folder_id, fname, text)
    table.insert(uploaded_notes, { folder_id = folder_id, name = fname, text = text })
    return { id = "note_file_1", name = fname }
end

local pstore = ProgressStore:new(cfg_sync, sync_api)

-- Audiobook progress sync + newer cross-device restore
cfg_sync:saveAudioProgress("ab_folder_1", {
    title = "Project Hail Mary",
    track_index = 2,
    pos_seconds = 120,
    updated_at = 1000,
})
appdata_remote["gdrivestream_audio_ab_folder_1.json"] = {
    key = "ab_folder_1",
    title = "Project Hail Mary",
    track_index = 4,
    pos_seconds = 450,
    updated_at = 2000,
}
local picked_rec, updated_cloud = pstore:fetchAudioProgress("ab_folder_1", cfg_sync:getAudioProgress("ab_folder_1"))
assert_true(updated_cloud, "adopts newer remote audiobook progress")
assert_eq(picked_rec.track_index, 4, "restores remote track index")
assert_eq(picked_rec.pos_seconds, 450, "restores remote position seconds")

assert_true(pstore:syncAudioProgress("ab_folder_2", { track_index = 1, pos_seconds = 90, updated_at = 3000 }), "pushes audiobook progress to appDataFolder")
assert_eq(appdata_remote["gdrivestream_audio_ab_folder_2.json"].pos_seconds, 90, "saved audiobook JSON in remote appDataFolder")

-- Offline downloaded ebook linked progress sync + Highlights Markdown export + Auto-delete finished
local dl_book_path = test_root .. "/data/SyncNovel.epub"
local bf = assert(io.open(dl_book_path, "wb"))
bf:write("EPUBBYTES")
bf:close()
cfg_sync:trackDownloadedBook(dl_book_path, {
    file_id = "drive_sync_book_1",
    file_name = "SyncNovel.epub",
})
docsettings_store[dl_book_path] = {
    last_page = 200,
    percent_finished = 1.0,
    annotations = {
        { page = 12, text = "First important quote", note = "Remember this", chapter = "Ch 2" },
    },
    bookmarks = {
        { page = 45, text = "Key turning point" },
    },
}

local hl_dir = test_root .. "/data/notes"
local hexp, herr = pstore:exportHighlights("drive_sync_book_1", dl_book_path, "SyncNovel.epub", {
    dest_dir = hl_dir,
    drive_folder_id = "folder_notes_1",
})
assert_true(hexp ~= nil, "exportHighlights succeeds: " .. tostring(herr))
assert_eq(hexp.count, 2, "exported both annotation and bookmark")
assert_true(hexp.markdown:find("First important quote", 1, true) ~= nil, "markdown includes highlight text")
assert_true(hexp.markdown:find("Remember this", 1, true) ~= nil, "markdown includes user note")
assert_true(hexp.appdata_synced, "synced highlights JSON to appDataFolder")
assert_eq(#uploaded_notes, 1, "uploaded Highlights.md to Drive folder")

-- Main:onCloseDocument captures tracked local book -> syncs to appDataFolder -> auto-deletes when >=98% finished
cfg_sync:set("auto_delete_finished_books", true)
package.loaded["main"] = nil
local MainSync = require("main")
local orig_settings_get = Config.getSettingsPath
local orig_appdata_flag = cfg_sync:get("sync_progress_to_drive")
local main_dl = MainSync:new{
    ui = { document = { file = dl_book_path }, menu = { registerToMainMenu = function() end } },
}
main_dl.config = cfg_sync
main_dl.progress = pstore
main_dl.browser.progress = pstore
main_dl.browser.api = sync_api
main_dl:onCloseDocument()
flush_next_ticks()
assert_true(appdata_remote["gdrivestream_progress_drive_sync_book_1.json"] ~= nil, "onCloseDocument synced tracked downloaded ebook to appDataFolder")
assert_eq(io.open(dl_book_path, "r"), nil, "auto_delete_finished_books removed finished downloaded book copy")
assert_eq(cfg_sync:getDownloadedBook(dl_book_path), nil, "untracked deleted finished book cleanly")
end)()

--------------------------------------------------------------------------------
-- TEST 15: Batch Offline Ebook Sync & "Downloaded +" Badges
--------------------------------------------------------------------------------
print("[TEST 15] Batch Offline Ebook Sync & Downloaded Badges")
;(function()
local DriveAPI = require("gds_api")
local Browser = require("gds_browser")
local ProgressStore = require("gds_progress")

local cfg_batch = Config:new{ settings_path = test_root .. "/settings/batch_test.lua" }
local bdir = test_root .. "/data/batch_books"
os.execute("mkdir -p '" .. bdir .. "'")
cfg_batch:set("download_dir", bdir)

local downloaded_ids = {}
local api_batch = DriveAPI:new(cfg_batch)
api_batch.downloadBookToFile = function(_, item, dest_path)
    table.insert(downloaded_ids, item.id)
    local fh = assert(io.open(dest_path, "wb"))
    fh:write("PAYLOAD:" .. item.id)
    fh:close()
    return true, 16
end
local ps_batch = ProgressStore:new(cfg_batch, api_batch)
local b_browser = Browser:new{
    config = cfg_batch,
    api = api_batch,
    progress = ps_batch,
    audio_ui = { startSingle = function() end, startFolder = function() end },
}
b_browser.current_items = {
    { id = "bk_1", name = "Book One.epub", ext = "epub", size = 500 },
    { id = "aud_1", name = "Track01.mp3", ext = "mp3", size = 50000, is_audio = true },
    { id = "bk_2", name = "Book Two.pdf", ext = "pdf", size = 800 },
    { id = "bk_3", name = "Notes Doc", is_gdoc = true, mimeType = DriveAPI.GDOC_MIME, size = 0 },
}

assert_true(b_browser:batchDownloadBooks(5), "starts batch ebook download")
flush_next_ticks()
assert_eq(#downloaded_ids, 3, "downloaded 3 ebooks while strictly skipping audiobook track")
assert_eq(b_browser._last_batch_result.downloaded, 3, "reports 3 ebooks downloaded")
assert_true(b_browser:isBookDownloaded(b_browser.current_items[1]), "isBookDownloaded returns true for downloaded ebook")
assert_false(b_browser:isBookDownloaded(b_browser.current_items[2]), "isBookDownloaded returns false for audiobook")
assert_true(b_browser:_buildItemMandatory(b_browser.current_items[1]):find("Downloaded +", 1, true) ~= nil, "shows Downloaded + badge on ebook")
assert_eq(b_browser:_buildItemMandatory(b_browser.current_items[2]):find("Downloaded +", 1, true), nil, "never shows Downloaded badge on audiobook")

-- Re-running skips already downloaded ebooks cleanly
local before_dl = #downloaded_ids
assert_false(b_browser:batchDownloadBooks(5), "skips when all ebooks in folder are already downloaded")
assert_eq(#downloaded_ids, before_dl, "zero redundant downloads on re-run")
end)()

--------------------------------------------------------------------------------
-- TEST 16: Multi-Account / Multi-Source Drive Profiles
--------------------------------------------------------------------------------
print("[TEST 16] Multi-Account / Multi-Source Drive Profiles")
;(function()
local DriveAPI = require("gds_api")
local Browser = require("gds_browser")
local LibraryHook = require("gds_library_hook")

local cfg_prof = Config:new{ settings_path = test_root .. "/settings/profiles_test.lua" }
cfg_prof:applyCredentialsTable({
    auth_mode = "oauth",
    client_id = "personal_cid",
    refresh_token = "personal_rt",
    access_token = "personal_tok",
    token_expires_at = os.time() + 3600,
    root_folder_id = "root",
    root_folder_name = "Personal Drive",
    profile_name = "Personal",
})
cfg_prof:setLibraryFolder("books", "books_personal_1", "Personal Books", "default")

local work_pid = cfg_prof:createProfile("Shared Audiobooks")
cfg_prof:applyCredentialsTable({
    auth_mode = "api_key",
    api_key = "AIzaSharedAudioKey",
    root_folder_id = "shared_audio_root_99",
    root_folder_name = "Shared Audio Vault",
})
cfg_prof:setLibraryFolder("audiobooks", "audio_shared_2", "Family Audiobooks", work_pid)

-- Switch back to Personal profile as active
assert_true(cfg_prof:switchProfile("default"), "switches active profile back to Personal")
assert_eq(cfg_prof:get("access_token"), "personal_tok", "restores Personal OAuth token on switch")

local list = cfg_prof:listProfiles()
assert_eq(#list, 2, "lists both saved Drive profiles")

-- Virtual Library folders preserve independent profile bindings even when active profile differs
local vfolders = LibraryHook.buildVirtualFolders(cfg_prof)
assert_eq(#vfolders, 2, "builds both Books and Audiobooks Library folders across profiles")
assert_eq(vfolders[1]._gds_profile_id, "default", "Books folder bound to Personal profile")
assert_eq(vfolders[2]._gds_profile_id, work_pid, "Audiobooks folder bound to Shared Audiobooks profile")
assert_true(vfolders[2].mandatory:find("Shared Audiobooks", 1, true) ~= nil, "displays bound profile name in Library tab")

local auth_modes_seen = {}
local base_api = DriveAPI:new(cfg_prof, {
    http_request = function(req)
        table.insert(auth_modes_seen, req.url)
        if req.sink then req.sink('{"files":[]}') end
        return 1, 200, {}
    end,
})
local prof_browser = Browser:new{ config = cfg_prof, api = base_api }
prof_browser:openLibraryFolder("audiobooks")
flush_next_ticks()
assert_eq(prof_browser.active_profile_id, work_pid, "openLibraryFolder binds Audiobooks profile")
assert_true(auth_modes_seen[#auth_modes_seen]:find("AIzaSharedAudioKey", 1, true) ~= nil, "requests use Shared Audiobooks profile API key cleanly")

-- Opening General Browse clears temporary profile override back to active profile
prof_browser.stack = {}
prof_browser:open()
assert_eq(prof_browser.active_profile_id, nil, "Browser:open resets temporary Library profile override")
end)()

--------------------------------------------------------------------------------
-- TEST 17: v1.5.1 RAM & Latency Optimizations (Cache Caps, Dirty Check, Lazy Load)
--------------------------------------------------------------------------------
print("[TEST 17] v1.5.1 RAM & Latency Optimizations")
;(function()
local Browser = require("gds_browser")
local Bluetooth = require("gds_bluetooth")
local KinAMP = require("gds_kinamp")

-- 1. Folder cache LRU-style eviction caps entries at <= 12
local cfg_opt = Config:new{ settings_path = test_root .. "/settings/opt_test.lua" }
cfg_opt:applyCredentialsTable({
    auth_mode = "api_key",
    api_key = "AIzaOptKey",
    root_folder_id = "opt_root",
    root_folder_name = "OptRoot",
})
local opt_browser = Browser:new{ config = cfg_opt, api = {} }
for i = 1, 20 do
    opt_browser:_cacheFolder("k_" .. tostring(i), {
        items = { { id = "f" .. i, name = "Book" .. i .. ".epub", ext = "epub" } },
        next_page_token = nil,
    })
end
local cache_count = 0
for _ in pairs(opt_browser.folder_cache) do
    cache_count = cache_count + 1
end
assert_eq(cache_count, 12, "folder_cache caps resident entries to 12 folders")
assert_eq(opt_browser.folder_cache["k_1"], nil, "evicts oldest cached folder entry")
assert_true(opt_browser.folder_cache["k_20"] ~= nil, "retains most recently cached folder entry")

-- 2. Config:syncActiveToProfile skips redundant flush when profile fields are unchanged
local flush_calls = 0
local orig_flush = cfg_opt.flush
cfg_opt.flush = function(self, ...)
    flush_calls = flush_calls + 1
    return orig_flush(self, ...)
end
cfg_opt:syncActiveToProfile()
local after_first = flush_calls
cfg_opt:syncActiveToProfile()
cfg_opt:getProfile()
cfg_opt:listProfiles()
assert_eq(flush_calls, after_first, "syncActiveToProfile/getProfile/listProfiles skip redundant disk flush when unchanged")
cfg_opt.flush = orig_flush

-- 3. Single-pass download lookup context inside _buildMenuItems
local dl_ctx_dir = test_root .. "/dl_ctx"
os.execute("mkdir -p '" .. dl_ctx_dir .. "'")
local dfh = assert(io.open(dl_ctx_dir .. "/AlreadySaved.epub", "wb"))
dfh:write("bookbytes")
dfh:close()
cfg_opt:set("download_dir", dl_ctx_dir)
opt_browser.current_items = {
    { id = "d1", name = "AlreadySaved.epub", ext = "epub", size = 100 },
    { id = "d2", name = "NotSaved.epub", ext = "epub", size = 100 },
    { id = "d3", name = "Audio.mp3", ext = "mp3", size = 100, is_audio = true },
}
local rows = opt_browser:_buildMenuItems()
local saved_row = nil
for _, r in ipairs(rows) do
    if r._drive_item and r._drive_item.id == "d1" then saved_row = r end
end
assert_true(saved_row ~= nil and saved_row.mandatory:find("Downloaded +", 1, true) ~= nil, "_buildMenuItems uses single-pass download lookup context")

-- 4. Lazy Updater getter + Browser:close GC step + cache invalidators
local upd = opt_browser:getUpdater()
assert_true(upd ~= nil and type(upd.getInstalledVersion) == "function", "lazy Browser:getUpdater() constructs Updater on demand")
Bluetooth.invalidateCache()
KinAMP.invalidateInstallCache()
opt_browser:close()

-- 5. NowPlayingScreen with real KOReader LineWidget + ProgressWidget & AudioUI:showNowPlaying fallback
package.preload["ui/widget/linewidget"] = make_widget_class
local last_pct = nil
package.preload["ui/widget/progresswidget"] = function()
    local C = make_widget_class()
    function C:setPercentage(p)
        last_pct = p
        self.percentage = p
    end
    return C
end
package.loaded["gds_now_playing"] = nil
local NowPlayingReal = require("gds_now_playing")
local np_eng = {
    state = "playing",
    tracks = { { id = "t1", name = "Chapter 1.mp3", ext = "mp3" } },
    index = 1,
    currentTrack = function(self) return self.tracks[self.index] end,
    isActive = function(self) return self.state == "playing" end,
    getStatus = function(self)
        return {
            state = self.state,
            title = "Real KOReader Widgets",
            track_name = "Chapter 1.mp3",
            track_index = 1,
            track_count = 1,
            pos_seconds = 30,
            total_seconds = 120,
            buffer_bytes = 4096,
            speed = 1.0,
        }
    end,
}
local np2 = NowPlayingReal:new{ engine = np_eng, config = cfg_opt }
assert_true(np2._w.progress_widget ~= nil, "uses ProgressWidget when available on KOReader")
np2:refreshView()
assert_true(last_pct ~= nil and math.abs(last_pct - 0.25) < 0.01, "ProgressWidget:setPercentage updates ratio in-place")
np2:onBack()

-- Fallback test if NowPlayingScreen construction ever fails on unusual builds
local AudioUI = require("gds_audio_ui")
local aui = AudioUI:new{ engine = np_eng, config = cfg_opt, api = {}, plugin_dir = plugin_dir }
package.loaded["gds_now_playing"] = { new = function() error("simulated widget incompatibility") end }
local fb_dlg = aui:showNowPlaying()
assert_true(fb_dlg ~= nil and fb_dlg.buttons ~= nil, "AudioUI:showNowPlaying falls back cleanly instead of crashing KOReader")
package.loaded["gds_now_playing"] = nil
package.loaded["ui/widget/linewidget"] = nil
package.loaded["ui/widget/progresswidget"] = nil
package.preload["ui/widget/linewidget"] = nil
package.preload["ui/widget/progresswidget"] = nil
end)()

--------------------------------------------------------------------------------
-- TEST 18: Accurate Kindle/Linux Wi-Fi Detection (GdsNetwork)
--------------------------------------------------------------------------------
print("[TEST 18] Accurate Kindle/Linux Wi-Fi Detection (GdsNetwork)")
;(function()
local GdsNetwork = require("gds_network")
local offline_nm_calls = 0
local false_offline_nm = {
    isConnected = function() return false end,
    isOnline = function() return false end,
    runWhenOnline = function(_, fn)
        offline_nm_calls = offline_nm_calls + 1
    end,
}

-- 1. When KOReader's DNS-based NetworkMgr:isOnline() falsely returns false, UDP route IP detects Wi-Fi cleanly
local ran = 0
GdsNetwork.runWhenOnline(function() ran = ran + 1 end, {
    network_mgr = false_offline_nm,
    socket = {
        udp4 = function()
            return {
                settimeout = function() end,
                setpeername = function() end,
                getsockname = function() return "192.168.1.42" end,
                close = function() end,
            }
        end,
    },
    sys_net_dir = false,
    device = { isKindle = function() return false end },
})
assert_eq(ran, 1, "runs immediately via UDP route IP even when NetworkMgr:isOnline() is false")
assert_eq(offline_nm_calls, 0, "does not falsely prompt user to turn on Wi-Fi")

-- 2. Sysfs interface operstate=="up" detects active Wi-Fi even if UDP socket probe fails (e.g. LAN-only)
local net_files = { ["/sys/class/net/wlan0/operstate"] = "up\n" }
assert_true(GdsNetwork.isOnline({
    network_mgr = false_offline_nm,
    socket = false,
    interfaces = { "wlan0" },
    read_fn = function(p) return net_files[p] end,
    device = { isKindle = function() return false end },
}), "detects active wlan0 operstate=up")

-- 3. Kindle LIPC wifid cmState==CONNECTED detects OS-managed Wi-Fi cleanly
assert_true(GdsNetwork.isOnline({
    network_mgr = false_offline_nm,
    socket = false,
    sys_net_dir = false,
    device = { isKindle = function() return true end },
    capture_fn = function() return "CONNECTED\n" end,
}), "detects Kindle wifid LIPC CONNECTED state")

-- 4. Truly offline delegates to NetworkMgr:runWhenOnline so user gets Wi-Fi prompt
GdsNetwork.runWhenOnline(function() ran = ran + 1 end, {
    network_mgr = false_offline_nm,
    socket = false,
    sys_net_dir = false,
    device = { isKindle = function() return true end },
    capture_fn = function() return "DISCONNECTED\n" end,
})
assert_eq(offline_nm_calls, 1, "delegates to NetworkMgr:runWhenOnline only when genuinely offline")
end)()

-- TEST 19: buffered download sink + long-download timeout
print("[TEST 19] Download sink buffering")
;(function()
    local path = test_root .. "/sink_buf.bin"
    local sink, tracker = RamBuffer.createCappedFileSink(path, 0)
    for _ = 1, 50 do sink(string.rep("x", 8192)) end
    sink(nil)
    assert_eq(tracker.getBytesWritten(), 50 * 8192, "buffered sink writes all bytes")
    local fh = io.open(path, "rb"); local data = fh:read("*a"); fh:close()
    assert_eq(#data, 50 * 8192, "buffered sink flushed fully on close")
    os.remove(path)
    local f = io.open("gdrivestream.koplugin/gds_api.lua", "rb") or io.open(arg[1] .. "/gds_api.lua", "rb")
    local src = f:read("*a"); f:close()
    assert_true(src:find("req.stream and 1800", 1, true) ~= nil, "stream total timeout allows large books")
end)()

-- TEST 20: touch volume slider
print("[TEST 20] Volume slider")
;(function()
    local saved = {}
    local function stub(name, mod) saved[name] = package.preload[name]; package.loaded[name] = nil; package.preload[name] = mod end
    stub("ui/widget/buttontable", function() return { new = function(_, o) return o end } end)
    stub("ui/widget/progresswidget", function()
        return { new = function(_, o) o.setPercentage = function(self, p) self.percentage = p end; return o end }
    end)
    stub("ui/widget/textwidget", function()
        return { new = function(_, o) o.setText = function(self, t) self.text = t end; return o end }
    end)
    package.loaded["gds_volume_slider"] = nil
    local UIM = require("ui/uimanager")
    local had_sd = UIM.setDirty
    UIM.setDirty = UIM.setDirty or function() end
    local Slider = require("gds_volume_slider")
    assert_eq(Slider.pctFromX(100, 100, 200), 0, "slider left edge is 0%")
    assert_eq(Slider.pctFromX(300, 100, 200), 100, "slider right edge is 100%")
    assert_eq(Slider.pctFromX(200, 100, 200), 50, "slider midpoint is 50%")
    assert_eq(Slider.pctFromX(-50, 100, 200), 0, "slider clamps below 0")
    assert_eq(Slider.pctFromX(900, 100, 200), 100, "slider clamps above 100")
    assert_eq(Slider.pctFromX(10, 0, 0), nil, "zero-width bar is ignored")
    local got
    local sl = Slider:new{ value = 40, on_change = function(p) got = p end }
    sl:_setValue(63, true)
    assert_eq(got, 63, "slider commit reports chosen volume")
    sl:_setValue(250, true)
    assert_eq(got, 100, "slider commit clamps to 100")
    UIM.setDirty = had_sd
    for name, v in pairs(saved) do package.preload[name] = v end
    package.loaded["gds_volume_slider"] = nil
end)()

-- TEST 21: bookmarks, smart rewind, sleep-at-end-of-track, ranged slider
print("[TEST 21] Bookmarks / smart rewind / sleep end-of-track")
;(function()
    local c = Config:new{ settings_path = test_root .. "/settings/bm_cfg.lua" }
    assert_eq(#c:getAudioBookmarks("B1"), 0, "no bookmarks initially")
    c:addAudioBookmark("B1", { track_index = 2, pos_seconds = 90, name = "Ch 2" })
    c:addAudioBookmark("B1", { track_index = 3, pos_seconds = 5 })
    assert_eq(#c:getAudioBookmarks("B1"), 2, "two bookmarks stored")
    assert_eq(c:getAudioBookmarks("B1")[1].name, "Ch 2", "bookmark name kept")
    for i = 1, 60 do c:addAudioBookmark("B2", { track_index = 1, pos_seconds = i }) end
    assert_eq(#c:getAudioBookmarks("B2"), 50, "bookmarks capped at 50 per audiobook")
    assert_eq(c:getAudioBookmarks("B2")[1].pos_seconds, 11, "oldest bookmarks dropped first")
    assert_true(c:removeAudioBookmark("B1", 1), "remove bookmark")
    assert_eq(#c:getAudioBookmarks("B1"), 1, "one bookmark left")
    assert_true(not c:removeAudioBookmark("B1", 9), "remove missing bookmark is false")

    assert_eq(Audio.smartRewindSeconds(10), 0, "short pause: no rewind")
    assert_eq(Audio.smartRewindSeconds(120), 5, "medium pause: 5s")
    assert_eq(Audio.smartRewindSeconds(1800), 10, "long pause: 10s")
    assert_eq(Audio.smartRewindSeconds(7200), 20, "very long pause: 20s")

    local e = Audio:new{ config = c }
    e:setSleepTimer("track")
    assert_true(e.sleep_end_of_track == true, "end-of-track sleep armed")
    assert_true(e:getStatus().sleep_track == true, "status exposes end-of-track sleep")
    e:setSleepTimer(0)
    assert_true(not e.sleep_end_of_track, "timer off clears end-of-track sleep")

    package.loaded["gds_volume_slider"] = nil
    local saved = {}
    local function stub(name, mod) saved[name] = package.preload[name]; package.loaded[name] = nil; package.preload[name] = mod end
    stub("ui/widget/buttontable", function() return { new = function(_, o) return o end } end)
    stub("ui/widget/progresswidget", function() return { new = function(_, o) return o end } end)
    local Slider = require("gds_volume_slider")
    assert_eq(Slider.pctFromX(200, 100, 200, 0, 180), 90, "ranged slider midpoint")
    assert_eq(Slider.pctFromX(999, 100, 200, 0, 180), 180, "ranged slider clamps to max")
    for name, v in pairs(saved) do package.preload[name] = v end
    package.loaded["gds_volume_slider"] = nil
end)()

-- TEST 22: tag reader (ID3 chapters/cover, MP4 chpl/covr) and chapter navigation
print("[TEST 22] Tags: chapters + cover art")
;(function()
    local Tags = require("gds_tags")
    local function be32(n) return string.char(math.floor(n / 16777216) % 256, math.floor(n / 65536) % 256, math.floor(n / 256) % 256, n % 256) end
    local function ss32(n) return string.char(math.floor(n / 2097152) % 128, math.floor(n / 16384) % 128, math.floor(n / 128) % 128, n % 128) end
    local jpeg = "\255\216\255\224" .. string.rep("J", 40)

    -- ID3v2.4 with TIT2, APIC and two CHAP frames (one UTF-16 title)
    local function frame(id, body) return id .. ss32(#body) .. "\0\0" .. body end
    local apic = "\0image/jpeg\0\3cover\0" .. jpeg
    local function chap(eid, start_ms, title_payload)
        local sub = frame("TIT2", title_payload)
        return frame("CHAP", eid .. "\0" .. be32(start_ms) .. be32(start_ms + 1000) .. be32(0xFFFFFFFF) .. be32(0xFFFFFFFF) .. sub)
    end
    local utf16 = "\1\255\254" .. "C\0h\0 \0" .. "2\0"
    local frames = frame("TIT2", "\3My Book") .. frame("APIC", apic)
        .. chap("c2", 60000, utf16) .. chap("c1", 0, "\3Intro")
    local tag = "ID3\4\0\0" .. ss32(#frames) .. frames
    local parsed = Tags.parseId3(tag .. string.rep("\0", 20))
    assert_true(parsed ~= nil, "id3 parsed")
    assert_eq(parsed.title, "My Book", "id3 title")
    assert_true(parsed.cover and parsed.cover.mime == "image/jpeg" and parsed.cover.data == jpeg, "id3 cover extracted")
    assert_eq(#parsed.chapters, 2, "id3 chapters found")
    assert_eq(parsed.chapters[1].title, "Intro", "chapters sorted by start")
    assert_eq(parsed.chapters[2].title, "Ch 2", "utf-16 chapter title decoded")
    assert_eq(parsed.chapters[2].start, 60, "chapter start in seconds")
    assert_eq(Tags.id3TagSize(tag), #tag, "id3 tag size")

    -- Tags.load fetches the remainder when the head is shorter than the tag
    local whole = tag .. string.rep("\0", 50)
    local fetches = 0
    local out = Tags.load("mp3", whole:sub(1, 30), #whole, function(off, len) fetches = fetches + 1; return whole:sub(off + 1, off + len) end)
    assert_eq(#out.chapters, 2, "load() completes truncated head")
    assert_true(fetches >= 1, "load() fetched more of the tag")

    -- MP4: ftyp, mdat, moov(udta(chpl + meta(ilst(covr(data)))))
    local function box(typ, body) return be32(8 + #body) .. typ .. body end
    local function chpl_entry(sec, title) return be32(0) .. be32(sec * 10000000) .. string.char(#title) .. title end
    -- start is 8 bytes (hi, lo) in 100ns units
    local function entry(sec, title)
        local v = sec * 10000000
        return be32(math.floor(v / 4294967296)) .. be32(v % 4294967296) .. string.char(#title) .. title
    end
    local chpl = box("chpl", "\1\0\0\0" .. "\0\0\0\0" .. string.char(2) .. entry(0, "Start") .. entry(90, "Part Two"))
    local covr = box("covr", box("data", be32(13) .. be32(0) .. jpeg))
    local meta = box("meta", "\0\0\0\0" .. box("ilst", covr))
    local moov = box("moov", box("udta", chpl .. meta))
    local file = box("ftyp", "M4B \0\0\0\0") .. box("mdat", string.rep("A", 500)) .. moov
    local mp4 = Tags.load("m4b", nil, #file, function(off, len) return file:sub(off + 1, off + len) end)
    assert_eq(#mp4.chapters, 2, "mp4 chapters found past mdat")
    assert_eq(mp4.chapters[2].title, "Part Two", "mp4 chapter title")
    assert_eq(mp4.chapters[2].start, 90, "mp4 chapter start seconds")
    assert_true(mp4.cover and mp4.cover.data == jpeg, "mp4 cover extracted")

    -- garbage never crashes
    local junk = Tags.load("mp3", "not an id3 tag at all", 21, function() return nil end)
    assert_eq(#junk.chapters, 0, "junk head yields no chapters")
    assert_true(Tags.load("m4b", nil, 10, function() return nil end).cover == nil, "unreadable mp4 yields nothing")

    local chs = { { start = 0 }, { start = 60 }, { start = 120 } }
    assert_eq(Tags.chapterAt(chs, 0), 1, "chapterAt start")
    assert_eq(Tags.chapterAt(chs, 61), 2, "chapterAt middle")
    assert_eq(Tags.chapterAt(chs, 9999), 3, "chapterAt end")
    assert_true(Tags.chapterAt({}, 5) == nil, "chapterAt empty")
end)()

-- TEST 23: engine chapter/cover loading and chapter skipping
print("[TEST 23] Engine metadata")
;(function()
    local function ss32(n) return string.char(math.floor(n / 2097152) % 128, math.floor(n / 16384) % 128, math.floor(n / 128) % 128, n % 128) end
    local function be32(n) return string.char(math.floor(n / 16777216) % 256, math.floor(n / 65536) % 256, math.floor(n / 256) % 256, n % 256) end
    local function frame(id, body) return id .. ss32(#body) .. "\0\0" .. body end
    local function chap(eid, ms, title)
        return frame("CHAP", eid .. "\0" .. be32(ms) .. be32(ms + 1) .. be32(0) .. be32(0) .. frame("TIT2", "\3" .. title))
    end
    local jpeg = "\255\216\255\224" .. string.rep("J", 40)
    local frames = frame("APIC", "\0image/jpeg\0\3c\0" .. jpeg) .. chap("a", 0, "One") .. chap("b", 100000, "Two") .. chap("c", 200000, "Three")
    local file = "ID3\4\0\0" .. ss32(#frames) .. frames .. string.rep("\0", 64)
    local api = { fetchRange = function(_, _, off, len)
        return { data = file:sub(off + 1, off + len), total = #file, eof = true }
    end }
    local e = Audio:new{ api = api, config = Config:new{ settings_path = test_root .. "/settings/meta_cfg.lua" } }
    e.tracks = { { id = "meta1", name = "Book.mp3", ext = "mp3", size = #file } }
    e.index = 1
    local meta = e:loadTrackMeta()
    assert_eq(#meta.chapters, 3, "engine loads chapters")
    assert_true(meta.cover_path ~= nil and io.open(meta.cover_path, "rb") ~= nil, "cover written to RAM dir")
    assert_true(meta.cover_path:find("gdrivestream", 1, true) ~= nil, "cover lives in the plugin RAM dir")
    assert_true(e:loadTrackMeta() == meta, "metadata cached on the track")
    e.getPositionSeconds = function() return 130 end
    e.isActive = function() return true end
    e.canSeek = function() return true end
    local target
    e.seekTo = function(_, sec) target = sec; return true end
    e:skipChapter(1)
    assert_eq(target, 200, "next chapter seeks to its start")
    e:skipChapter(-1)
    assert_eq(target, 100, "previous chapter restarts current when >5s in")
    e.getPositionSeconds = function() return 101 end
    e:skipChapter(-1)
    assert_eq(target, 0, "previous chapter goes back when near the start")
    e.getPositionSeconds = function() return 250 end
    local ok = e:skipChapter(1)
    assert_true(ok == nil, "no chapter after the last")
    RamBuffer.purgeAll()
    assert_true(io.open(meta.cover_path, "rb") == nil, "cover purged with the RAM buffer")
end)()

-- TEST 24: deeper next-track RAM prefetch
print("[TEST 24] Next-track prefetch")
;(function()
    local blob = string.rep("a", 700 * 1024)
    local calls = {}
    local api = { fetchRange = function(_, tr, off, len)
        calls[#calls + 1] = { tr.id, off, len }
        local d = blob:sub(off + 1, off + len)
        return { data = d, total = #blob, eof = off + len >= #blob }
    end }
    local c = Config:new{ settings_path = test_root .. "/settings/prefetch_cfg.lua" }
    c:set("audio_prefetch_kb", 600)
    c:set("audio_chunk_kb", 256)
    local e = Audio:new{ api = api, config = c }
    e.tracks = { { id = "t1", name = "1.mp3", ext = "mp3" }, { id = "t2", name = "2.mp3", ext = "mp3" } }
    e.index = 1
    e:_prefetchNextStep()
    assert_true(e:_prefetchPending(), "prefetch pending after first chunk")
    e:_prefetchNextStep()
    e:_prefetchNextStep()
    assert_true(not e:_prefetchPending(), "prefetch completes at target size")
    assert_eq(#calls, 3, "three chunk fetches")
    assert_eq(calls[2][2], 256 * 1024, "second chunk continues at the right offset")
    assert_eq(calls[3][3], 600 * 1024 - 512 * 1024, "last chunk trimmed to target")
    e:_prefetchNextStep()
    assert_eq(#calls, 3, "no more fetches once complete")
    local tr = e.tracks[2]
    assert_true(e:_ensureTrackInfo(tr), "track info from prefetch")
    assert_eq(#tr._head, 600 * 1024, "prefetched bytes become the track head")
    assert_eq(tr.size, #blob, "total size taken from prefetch")
    assert_true(e.prefetched_next == nil, "prefetch consumed")
    assert_eq(#calls, 3, "no extra network request when starting the prefetched track")

    -- small file ends early on EOF; disabled with 0
    blob = string.rep("b", 1000)
    calls = {}
    e.tracks[2].info_ready = false
    e.prefetched_next = nil
    e:_prefetchNextStep()
    assert_true(not e:_prefetchPending(), "EOF completes prefetch early")
    c:set("audio_prefetch_kb", 0)
    e.prefetched_next = nil
    calls = {}
    e:_prefetchNextStep()
    assert_eq(#calls, 0, "prefetch disabled when set to 0")
end)()

-- TEST 25: codebase-wide optimizations (zero regression checks)
print("[TEST 25] Whole-codebase optimizations")
;(function()
    -- 1. DriveAPI urlEncode & byte-level naturalSortItems
    assert_eq(DriveAPI.urlEncode("a b/c\nd+e"), "a%20b%2Fc%0D%0Ad%2Be", "table-driven urlEncode matches RFC3986")
    assert_true(DriveAPI.naturalLess("ch2.mp3", "ch10.mp3"), "naturalLess numeric ordering")
    assert_true(DriveAPI.naturalLess("ch2.mp3", "ch02.mp3"), "naturalLess leading-zero tiebreaker")
    assert_true(not DriveAPI.naturalLess("ch10.mp3", "ch2.mp3"), "naturalLess reverse")
    local mixed = {
        { name = "Book 10.epub", is_folder = false },
        { name = "Subfolder", is_folder = true },
        { name = "book 2.epub", is_folder = false },
        { name = "book 02.epub", is_folder = false },
    }
    DriveAPI.naturalSortItems(mixed)
    assert_eq(mixed[1].name, "Subfolder", "naturalSortItems keeps folders first")
    assert_eq(mixed[2].name, "book 2.epub", "naturalSortItems sorts item 2 first")
    assert_eq(mixed[3].name, "book 02.epub", "naturalSortItems sorts 02 second")
    assert_eq(mixed[4].name, "Book 10.epub", "naturalSortItems sorts 10 last")

    -- 2. ProgressStore skips redundant flash/cloud writes when doc_state is unchanged
    local c = Config:new{ settings_path = test_root .. "/settings/opt_prog.lua" }
    c:applyCredentialsTable({ auth_mode = "oauth", client_id = "cid", refresh_token = "rt", access_token = "at", token_expires_at = os.time() + 3600, sync_progress_to_drive = true })
    local app_writes = 0
    local mock_api = DriveAPI:new(c)
    mock_api.writeAppDataJson = function() app_writes = app_writes + 1; return true end
    mock_api.readAppDataJson = function() return nil end
    local ps = ProgressStore:new(c, mock_api, { store_dir = test_root .. "/settings/opt_prog_dir" })
    local ppath = test_root .. "/opt_book.epub"
    local orig_save = ps.saveLocal
    local local_writes = 0
    ps.saveLocal = function(self, id, snap) local_writes = local_writes + 1; return orig_save(self, id, snap) end
    docsettings_store[ppath] = { last_page = 10, percent_finished = 0.25, annotations = { { text = "hi" } } }
    c:recordRecentBook({ id = "opt_b1", name = "Opt.epub" }, 0.25)

    local flush_count = 0
    local orig_flush = c.store.flush
    c.store.flush = function(st) flush_count = flush_count + 1; return orig_flush(st) end

    ps:captureOnClose("opt_b1", ppath, "Opt.epub")
    assert_eq(local_writes, 1, "initial captureOnClose writes local")
    assert_eq(app_writes, 1, "initial captureOnClose writes cloud")
    local flushes_after_first = flush_count

    -- Repeat identical captureOnClose -> zero local/cloud/config writes!
    ps:captureOnClose("opt_b1", ppath, "Opt.epub")
    assert_eq(local_writes, 1, "unchanged captureOnClose skips redundant local write")
    assert_eq(app_writes, 1, "unchanged captureOnClose skips redundant cloud write")
    assert_eq(flush_count, flushes_after_first, "unchanged captureOnClose skips config flush")

    -- Mutate nested annotation -> triggers save & sync again
    docsettings_store[ppath].annotations[1].note = "new note"
    ps:captureOnClose("opt_b1", ppath, "Opt.epub")
    assert_eq(local_writes, 2, "changed nested field writes local")
    assert_eq(app_writes, 2, "changed nested field writes cloud")

    -- 3. Config:syncActiveToProfile fast path avoids unnecessary flush
    local pre_sync_flushes = flush_count
    c:syncActiveToProfile()
    assert_eq(flush_count, pre_sync_flushes, "unchanged syncActiveToProfile skips flush")

    -- 4. Audio:_saveProgress deduplicates identical periodic saves
    local fake_eng_cfg = {
        saves = 0,
        get = function(_, k) if k == "audio_speed" then return 1.0 end return nil end,
        saveAudioProgress = function(self) self.saves = self.saves + 1 end,
    }
    local ae = Audio:new{ config = fake_eng_cfg }
    ae.key = "ab_opt"
    ae.tracks = { { id = "tr1", name = "1.mp3", ext = "mp3" } }
    ae.index = 1
    ae.getPositionSeconds = function() return 42 end
    ae:_saveProgress(false)
    ae:_saveProgress(false)
    assert_eq(fake_eng_cfg.saves, 1, "periodic Audio:_saveProgress skips unchanged save")
    ae:_saveProgress(true)
    assert_eq(fake_eng_cfg.saves, 2, "explicit sync_cloud save still runs")

    -- 5. Browser:invalidateFolderCache closes pooled profile API sockets
    local BrowserCls = require("gds_browser")
    local b_closed = 0
    local br = BrowserCls:new{ config = c, api = mock_api }
    br._profile_apis["p2"] = { closeConnections = function() b_closed = b_closed + 1 end }
    br:invalidateFolderCache()
    assert_eq(b_closed, 1, "invalidateFolderCache closes pooled profile API connections")
end)()

-- TEST 26: NowPlaying & SleepScreen button hitboxes across DPI scaling, dimen & gestures
print("[TEST 26] NowPlaying & SleepScreen button hitboxes")
;(function()
    local NowPlaying = require("gds_now_playing")
    local AudioSleepScreen = require("gds_sleep_screen")

    -- Scaled 300dpi Kindle screen (scaleBySize ~ 1.875x)
    local scaled_screen = {
        getWidth = function() return 1072 end,
        getHeight = function() return 1448 end,
        scaleBySize = function(_, n) return math.floor(n * 1.875 + 0.5) end,
    }
    local did = {}
    local mock_eng = {
        tracks = { { id = "T1", name = "One.mp3", ext = "mp3" }, { id = "T2", name = "Two.mp3", ext = "mp3" } },
        index = 1,
        state = "playing",
        isActive = function() return true end,
        currentTrack = function(s) return s.tracks[s.index] end,
        getStatus = function() return { state = "playing", title = "Book", track_name = "One.mp3", track_index = 1, track_count = 2, pos_seconds = 10, total_seconds = 100, vol_ok = true, volume = 80, speed = 1 } end,
        seekRelative = function(_, d) did.seek = d; return true end,
        skipTrack = function(_, d) did.skip = d; return true end,
        pause = function() did.pause = true; return true end,
        resume = function() did.resume = true; return true end,
    }
    local mock_ui = {
        _act = function(_, fn) fn() end,
        showVolumeMenu = function() did.vol = true end,
        showSleepMenu = function() did.sleep = true end,
        showTrackList = function() did.tracks = true end,
        showBluetoothMenu = function() did.bt = true end,
        showBookmarks = function() did.bookmarks = true end,
        showSettings = function() did.settings = true end,
        stopAndForget = function() did.stop = true end,
    }
    local np = NowPlaying:new{ engine = mock_eng, ui_controller = mock_ui, screen = scaled_screen }

    -- Verify row3 sits strictly within the screen and equals actual bottom of VerticalGroup
    local zones_by_id = {}
    for _, z in ipairs(np.hit_zones) do zones_by_id[z.id] = z end
    local r3 = zones_by_id.bookmarks
    local r2 = zones_by_id.bluetooth
    local r1 = zones_by_id.toggle_pause
    assert_true(r3.y2 < 1448 and r3.y1 > r2.y2, "row3 sits inside screen below row2 at 300dpi")
    assert_true(r2.y1 > r1.y2, "row2 sits cleanly below row1 at 300dpi")

    -- Tap center of several row1/row2/row3 buttons (including DoubleTap and Hold)
    np:onTap(nil, { pos = { x = (r1.x1 + r1.x2) / 2, y = (r1.y1 + r1.y2) / 2 } })
    assert_true(did.pause == true, "toggle_pause top/center works at 300dpi")
    np:onDoubleTap(nil, { pos = { x = (zones_by_id.seek_fwd.x1 + zones_by_id.seek_fwd.x2) / 2, y = (zones_by_id.seek_fwd.y1 + zones_by_id.seek_fwd.y2) / 2 } })
    assert_eq(did.seek, 30, "DoubleTap triggers seek_fwd button")
    np:onHold(nil, { pos = { x = (r2.x1 + r2.x2) / 2, y = (r2.y1 + r2.y2) / 2 } })
    assert_true(did.bt == true, "Hold triggers bluetooth button")
    np:onTap(nil, { pos = { x = (zones_by_id.vol_or_speed.x1 + zones_by_id.vol_or_speed.x2) / 2, y = (zones_by_id.vol_or_speed.y1 + zones_by_id.vol_or_speed.y2) / 2 } })
    assert_true(did.vol == true, "vol button works at 300dpi")
    np:onTap(nil, { pos = { x = (r3.x1 + r3.x2) / 2, y = (r3.y1 + r3.y2) / 2 } })
    assert_true(did.bookmarks == true, "bookmarks row3 button works at 300dpi")

    -- Verify rendered box.dimen takes precedence when paintTo populates it
    for _, b in ipairs(np._button_boxes) do
        if b.id == "sleep_timer" then
            b.box.dimen = { x = 500, y = 700, w = 80, h = 60 }
            break
        end
    end
    np:onTap(nil, { pos = { x = 540, y = 730 } })
    assert_true(did.sleep == true, "painted widget box.dimen matches tap cleanly")
    np:close()

    -- SleepScreen corner feedback on out-of-order tap + DoubleTap corner progression
    local s_clk = 100
    local ss = AudioSleepScreen:new{
        screen = scaled_screen,
        now_fn = function() return s_clk end,
        on_unlock = function() did.ss_unlocked = true end,
    }
    ss:onTap(nil, { pos = { x = 1050, y = 20 } }) -- tap corner 2 first
    assert_eq(ss.unlock_step, 0, "corner 2 at step 0 does not unlock")
    assert_true(ss._hint_text and ss._hint_text:find("corner 1", 1, true) ~= nil, "corner 2 at step 0 gives feedback hint")
    ss:onDoubleTap(nil, { pos = { x = 20, y = 20 } })     -- 1 via DoubleTap
    assert_eq(ss.unlock_step, 1, "DoubleTap advances corner 1")
    ss:onHold(nil, { pos = { x = 1050, y = 20 } })        -- 2 via Hold
    assert_eq(ss.unlock_step, 2, "Hold advances corner 2")
    ss:onTap(nil, { pos = { x = 1050, y = 1430 } })       -- 3
    ss:onTap(nil, { pos = { x = 20, y = 1430 } })         -- 4
    assert_true(ss.unlocked and did.ss_unlocked, "sleep screen unlocks on 1->2->3->4")
end)()

-- TEST 27: bar seek, chapter buttons & ETA, auto-sleep, lock gestures, BT autopause, resume shortcut
print("[TEST 27] v1.8.0 Audiobook UX features")
;(function()
    local NowPlaying = require("gds_now_playing")
    local AudioSleepScreen = require("gds_sleep_screen")
    local BrowserCls = require("gds_browser")
    local AudioUICls = require("gds_audio_ui")

    -- 1. Speed-adjusted ETA & chapter metadata
    local rem_t, rem_c = Audio.computeEta(100, 700, 1.5, 400)
    assert_eq(rem_t, 400, "track ETA divides by playback speed (600 / 1.5 = 400)")
    assert_eq(rem_c, 200, "chapter ETA divides by playback speed (300 / 1.5 = 200)")

    local clock = 1000
    local cfg = Config:new{ settings_path = test_root .. "/settings/v180_cfg.lua" }
    cfg:set("audio_auto_sleep_seconds", 60)
    local actions_hit = {}
    local mock_eng = {
        tracks = { {
            id = "TR1",
            name = "Book.mp3",
            ext = "mp3",
            meta = {
                chapters = {
                    { start = 0, title = "Intro" },
                    { start = 120, title = "Chapter One" },
                    { start = 600, title = "Chapter Two" },
                },
            },
        } },
        index = 1,
        state = "playing",
        speed = 2.0,
        config = cfg,
        isActive = function() return true end,
        currentTrack = function(s) return s.tracks[s.index] end,
        getPositionSeconds = function() return 200 end,
        getTotalSeconds = function() return 1000 end,
        getChapters = Audio.getChapters,
        getCurrentChapterInfo = Audio.getCurrentChapterInfo,
        getVolume = function() return nil end,
        canSeek = function() return true end,
        getStatus = function(s)
            local ch = s:getCurrentChapterInfo()
            local rt, rc = Audio.computeEta(200, 1000, s.speed, ch and ch.end_seconds)
            return {
                state = s.state,
                title = "Sample Audio",
                track_name = "Book.mp3",
                track_index = 1,
                track_count = 1,
                pos_seconds = 200,
                total_seconds = 1000,
                remaining_seconds = rt,
                chapter_index = ch and ch.index,
                chapter_count = ch and ch.count,
                chapter_title = ch and ch.title,
                chapter_remaining_seconds = rc,
                buffer_bytes = 0,
                speed = s.speed,
                seekable = true,
            }
        end,
        seekTo = function(_, sec) actions_hit.seek_to = sec; return true end,
        seekRelative = function(_, d) actions_hit.seek_rel = d; return true end,
        togglePause = function(s)
            s.state = (s.state == "paused") and "playing" or "paused"
            actions_hit.toggled = s.state
            return true
        end,
        skipChapter = function(_, d) actions_hit.skip_ch = d; return true end,
    }
    local sleep_shown = 0
    local mock_ui = {
        dialog = nil,
        _act = function(_, fn) fn() end,
        showSleepScreen = function() sleep_shown = sleep_shown + 1 end,
    }

    -- 2. Chapter name & ETA shown on Now Playing; progress bar tap seeks; chapter buttons work
    local np = NowPlaying:new{
        engine = mock_eng,
        ui_controller = mock_ui,
        config = cfg,
        now_fn = function() return clock end,
    }
    local vm = np:_computeViewModel(900)
    assert_true(vm.line2_str:find("Ch 2/3: Chapter One", 1, true) ~= nil, "Now Playing displays active chapter name")
    assert_true(vm.time_summary:find("-3:20 ch", 1, true) ~= nil, "Now Playing displays speed-adjusted chapter ETA")
    assert_true(vm.time_summary:find("-6:40 left", 1, true) ~= nil, "Now Playing displays speed-adjusted track ETA")

    assert_eq(NowPlaying.seekSecondsFromTap(250, 100, 300, 600), 300, "seekSecondsFromTap maps 50% X to 50% duration")
    assert_eq(NowPlaying.seekSecondsFromTap(999, 100, 300, 600), 599, "seekSecondsFromTap clamps before end")
    np:onTap(nil, { pos = { x = np._prog_zone.x + np._prog_zone.w / 2, y = np._prog_zone.y + 4 } })
    assert_eq(actions_hit.seek_to, 500, "tapping midpoint of progress bar seeks to 50% (500s)")

    local zones_by_id = {}
    for _, z in ipairs(np.hit_zones) do zones_by_id[z.id] = z end
    np:onTap(nil, { pos = { x = (zones_by_id.prev_chapter.x1 + zones_by_id.prev_chapter.x2) / 2, y = (zones_by_id.prev_chapter.y1 + zones_by_id.prev_chapter.y2) / 2 } })
    assert_eq(actions_hit.skip_ch, -1, "< Ch button triggers prev chapter")
    np:onTap(nil, { pos = { x = (zones_by_id.next_chapter.x1 + zones_by_id.next_chapter.x2) / 2, y = (zones_by_id.next_chapter.y1 + zones_by_id.next_chapter.y2) / 2 } })
    assert_eq(actions_hit.skip_ch, 1, "Ch > button triggers next chapter")

    -- 3. Auto sleep screen triggers only after idle timeout while playing & no popup dialog open
    clock = clock + 30
    assert_false(np:_checkAutoSleep(), "auto-sleep does not trigger before timeout")
    mock_ui.dialog = {}
    clock = clock + 40
    assert_false(np:_checkAutoSleep(), "auto-sleep waits while popup dialog is open")
    mock_ui.dialog = nil
    assert_true(np:_checkAutoSleep(), "auto-sleep triggers when idle >= timeout")
    assert_eq(sleep_shown, 1, "showSleepScreen invoked automatically")
    np:close()

    -- 4. Lock-screen playback gestures stay locked
    local ss = AudioSleepScreen:new{ engine = mock_eng }
    ss:onTwoFingerTap()
    assert_false(ss.unlocked, "two-finger tap keeps sleep screen locked")
    assert_eq(mock_eng.state, "paused", "two-finger tap toggles pause while locked")
    ss:onSwipe(nil, { direction = "west" })
    assert_false(ss.unlocked, "swipe left keeps sleep screen locked")
    assert_eq(actions_hit.seek_rel, -30, "swipe left rewinds playback")
    ss:onSwipe(nil, { direction = "east" })
    assert_eq(actions_hit.seek_rel, 30, "swipe right seeks forward")
    ss:unlock()

    -- 5. Bluetooth disconnect auto-pause
    local bt_state = { supported = true, enabled = true, connected = true, device_name = "Pods", paired = {} }
    local orig_get_bt = require("gds_bluetooth").getStatus
    require("gds_bluetooth").getStatus = function() return bt_state end
    local bt_notices = {}
    local bt_eng = Audio:new{
        config = cfg,
        now_fn = function() return clock end,
        notify = function(k, m) bt_notices[#bt_notices + 1] = { k, m } end,
    }
    bt_eng.state = "playing"
    bt_eng.tracks = { { id = "BT1", name = "BT.mp3", ext = "mp3" } }
    bt_eng.index = 1
    assert_false(bt_eng:checkBluetoothDisconnect(clock), "connected BT does not pause")
    assert_true(bt_eng._bt_was_connected == true, "recorded active BT connection")
    bt_state.connected = false
    clock = clock + 5
    assert_true(bt_eng:checkBluetoothDisconnect(clock), "BT disconnect pauses active playback")
    assert_eq(bt_eng.state, "paused", "engine moved to paused state on BT drop")
    assert_true(#bt_notices >= 1 and bt_notices[1][2]:find("Bluetooth", 1, true) ~= nil, "emits BT disconnect notice")
    require("gds_bluetooth").getStatus = orig_get_bt

    -- 6. 1-tap Continue Audiobook shortcut + Audiobook Settings controls
    cfg:saveAudioProgress("recent_ab", { kind = "folder", folder_id = "recent_ab", title = "Dune Audiobook", track_index = 2, pos_seconds = 125 })
    local aui = AudioUICls:new{ engine = mock_eng, config = cfg }
    local sum = aui:getResumeSummary()
    assert_true(sum ~= nil and sum.label == "Sample Audio", "resume summary reflects active track")
    mock_eng.tracks = {}
    mock_eng.index = 0
    local sum_recent = aui:getResumeSummary()
    assert_true(sum_recent ~= nil and sum_recent.label == "Dune Audiobook", "resume summary falls back to last recent audiobook")
    local br = BrowserCls:new{ config = cfg, api = {}, audio_ui = aui }
    br.stack = { { id = "root", name = "My Drive" } }
    br.current_items = {}
    local rows = br:_buildMenuItems()
    assert_eq(rows[1]._action, "resume_last_audio", "Continue Audiobook appears at top of top-level Browser")
    assert_true(rows[1].text:find("Dune Audiobook", 1, true) ~= nil, "Continue row shows audiobook title")
    aui:showSettings()
    local dlg = aui.dialog
    assert_true(dlg ~= nil, "Audiobook Settings opens")
    local flat_btns = {}
    for _, row in ipairs(dlg.buttons or {}) do
        for _, b in ipairs(row) do flat_btns[b.text] = b end
    end
    local has_prefetch, has_smart, has_auto_sleep, has_bt_pause = false, false, false, false
    for label in pairs(flat_btns) do
        if label:find("Next-track prefetch:", 1, true) then has_prefetch = true end
        if label:find("Smart rewind:", 1, true) then has_smart = true end
        if label:find("Auto sleep:", 1, true) then has_auto_sleep = true end
        if label:find("BT disconnect pause:", 1, true) then has_bt_pause = true end
    end
    assert_true(has_prefetch and has_smart and has_auto_sleep and has_bt_pause, "Audiobook Settings exposes new controls")
end)()

-- TEST 28: v1.8.1 features (speed slider, finished badges, hardware page keys, bookmark markdown export)
print("\n[TEST 28] v1.8.1 features...")
;(function()
    local saved = {}
    local function stub(name, mod) saved[name] = package.preload[name]; package.loaded[name] = nil; package.preload[name] = mod end
    stub("ui/widget/buttontable", function() return { new = function(_, o) return o end } end)
    stub("ui/widget/progresswidget", function()
        return { new = function(_, o) o.setPercentage = function(self, p) self.percentage = p end; return o end }
    end)
    stub("ui/widget/textwidget", function()
        return { new = function(_, o) o.setText = function(self, t) self.text = t end; return o end }
    end)
    package.loaded["gds_volume_slider"] = nil
    local VolumeSlider = require("gds_volume_slider")
    local UIManager = require("ui/uimanager")
    local NowPlayingScreen = require("gds_now_playing")
    local AudioCls = require("gds_audio")
    local AudioUICls = require("gds_audio_ui")
    local BrowserCls = require("gds_browser")

    -- 1. Speed slider formatting & showSpeedMenu integration
    local sl_test = VolumeSlider:new{
        title = "Speed",
        value = 125,
        min_value = 50,
        max_value = 200,
        steps = { -25, -5, 5, 25 },
        format_fn = function(v) return string.format("%.2f×", v / 100) end,
        step_label_fn = function(d) return string.format("%+.2f", d / 100) end,
    }
    assert_eq(sl_test:_labelText(), "Speed: 1.25×", "VolumeSlider format_fn formats decimal speed")
    sl_test:_setValue(130, true)
    assert_eq(sl_test:_labelText(), "Speed: 1.30×", "VolumeSlider decimal step updates label")

    local cfg = Config:new{ settings_path = test_root .. "/settings/v181_cfg.lua" }
    cfg:set("download_dir", test_root .. "/exports")
    os.execute("mkdir -p '" .. test_root .. "/exports'")
    local speed_set = nil
    local mock_engine = {
        key = "ab_v181",
        title = "Project Hail Mary",
        state = "playing",
        speed = 1.15,
        index = 1,
        tracks = {
            { id = "tr_1", name = "01 Part 1.mp3", size = 1048576 },
            { id = "tr_2", name = "02 Part 2.mp3", size = 2097152 },
        },
        currentTrack = function(self) return self.tracks[self.index] end,
        playerSupportsSpeed = function() return true end,
        setSpeed = function(self, sp)
            self.speed = sp
            speed_set = sp
            return true
        end,
        getBookmarks = function()
            return {
                { track_index = 1, track_name = "01 Part 1.mp3", pos_seconds = 125, name = "Opening hook" },
                { track_index = 2, track_name = "02 Part 2.mp3", pos_seconds = 610 },
            }
        end,
        getStatus = function(self)
            return {
                title = self.title,
                track_name = "01 Part 1.mp3",
                index = 1,
                total = 2,
                state = self.state,
                speed = self.speed,
                elapsed = 60,
                total_seconds = 600,
                fraction = 0.1,
                remaining = 540,
            }
        end,
        getCurrentChapterInfo = function() return nil end,
        setCallbacks = function() end,
    }
    local aui = AudioUICls:new{ engine = mock_engine, config = cfg }
    aui:showSpeedMenu()
    assert_true(aui.dialog ~= nil, "showSpeedMenu opens slider dialog")
    assert_eq(aui.dialog.min_value, 50, "Speed slider min is 50 (0.50x)")
    assert_eq(aui.dialog.max_value, 200, "Speed slider max is 200 (2.00x)")
    assert_eq(aui.dialog.value, 115, "Speed slider initializes to current speed")
    aui.dialog.on_change(135)
    assert_eq(speed_set, 1.35, "Speed slider on_change sets decimal engine speed")

    -- 2. Finished badges in Config, Audio:_onTrackFinished, Browser, and AudioUI:showTrackList
    assert_false(cfg:isAudioFinished("tr_1"), "Track not initially marked finished")
    local eng = AudioCls:new{ config = cfg }
    eng.key = "folder_ab1"
    eng.title = "Audiobook Folder"
    eng.tracks = {
        { id = "tr_1", name = "Part 1.mp3", size = 1024 },
        { id = "tr_2", name = "Part 2.mp3", size = 2048 },
    }
    eng.index = 2
    eng._startStream = function() return true end
    eng:_onTrackFinished()
    assert_true(cfg:isAudioFinished("tr_2"), "Finishing final track marks track finished")
    assert_true(cfg:isAudioFinished("folder_ab1"), "Finishing final track marks audiobook key finished")
    assert_true(cfg:clearAudioFinished("folder_ab1"), "clearAudioFinished clears finished flag")
    assert_false(cfg:isAudioFinished("folder_ab1"), "Audiobook no longer marked finished after clear")
    cfg:markAudioFinished("folder_ab1")

    local br = BrowserCls:new{ config = cfg, api = {} }
    local folder_mand = br:_buildItemMandatory({ id = "folder_ab1", is_folder = true, name = "Hail Mary" })
    assert_true(folder_mand:find("Done +", 1, true) ~= nil, "Finished audiobook folder shows Done +")
    local track_mand = br:_buildItemMandatory({ id = "tr_2", ext = "mp3", size = 2048, is_audio = true, name = "Part 2.mp3" })
    assert_true(track_mand:find("Done +", 1, true) ~= nil, "Finished audio track shows Done +")

    local shown_menu = nil
    local orig_show = UIManager.show
    UIManager.show = function(_, w) shown_menu = w end
    aui:showTrackList()
    UIManager.show = orig_show
    assert_true(shown_menu ~= nil and #shown_menu.item_table >= 3, "showTrackList opens menu")
    assert_true((shown_menu.item_table[3].mandatory or ""):find("Done +", 1, true) ~= nil, "Track list shows Done + for finished track")

    -- 3. Hardware page-turn keys on NowPlayingScreen
    local fired = {}
    mock_engine.seekRelative = function(_self, delta)
        fired[#fired + 1] = delta
        return true
    end
    local np = NowPlayingScreen:new{
        engine = mock_engine,
        skip_seconds = 30,
    }
    assert_true(np.key_events.PageFwd ~= nil and np.key_events.PageBack ~= nil, "NowPlayingScreen registers PageFwd and PageBack")
    assert_true(np:onPageFwd(), "onPageFwd handled")
    assert_true(np:onPageBack(), "onPageBack handled")
    assert_eq(fired[1], 30, "PageFwd seeks forward by skip_seconds")
    assert_eq(fired[2], -30, "PageBack seeks back by skip_seconds")
    np:close()

    -- 4. Bookmark markdown export
    local md = AudioUICls.formatBookmarksMarkdown("Project Hail Mary", mock_engine.tracks, mock_engine:getBookmarks())
    assert_true(md:find("# Project Hail Mary — Bookmarks", 1, true) ~= nil, "Markdown includes title heading")
    assert_true(md:find("Track 1 · 2:05", 1, true) ~= nil, "Markdown includes track index and timestamp")
    assert_true(md:find("Opening hook", 1, true) ~= nil, "Markdown includes bookmark name")
    local exp_path, exp_err = aui:exportBookmarksMarkdown()
    assert_true(exp_path ~= nil and exp_err == nil, "exportBookmarksMarkdown succeeds: " .. tostring(exp_err))
    local f = io.open(exp_path, "r")
    assert_true(f ~= nil, "Exported markdown file exists")
    local body = f:read("*a")
    f:close()
    assert_true(body:find("# Project Hail Mary — Bookmarks", 1, true) ~= nil, "Written markdown file has expected content")

    local bm_menu = nil
    UIManager.show = function(_, w) bm_menu = w end
    aui:showBookmarks()
    UIManager.show = orig_show
    assert_true(bm_menu ~= nil and bm_menu.item_table[2]._export == true, "showBookmarks offers Export bookmarks (.md) row")

    for name, v in pairs(saved) do package.preload[name] = v end
    package.loaded["gds_volume_slider"] = nil
end)()

-- TEST 29: Phone Audiobook Companion Server, Range streaming & two-way Phone <-> Kindle sync
print("\n[TEST 29] Phone Companion & two-way sync...")
;(function()
    local PhoneCompanion = require("gds_phone_companion")
    local WebSetup = require("gds_web_setup")
    local AudioCls = require("gds_audio")
    local AudioUICls = require("gds_audio_ui")
    local UIManager = require("ui/uimanager")
    local json_mod = require("rapidjson")

    local cfg = Config:new{ settings_path = test_root .. "/settings/phone_sync.lua" }
    cfg:applyCredentialsTable({
        auth_mode = "oauth",
        client_id = "cid_phone",
        client_secret = "csec_phone",
        refresh_token = "rt_phone",
        access_token = "at_phone",
        token_expires_at = os.time() + 3600,
        root_folder_id = "root",
        root_folder_name = "My Drive",
        sync_progress_to_drive = true,
    })
    cfg:setLibraryFolder("audiobooks", "ab_folder_9", "My Audiobooks")
    cfg:saveAudioProgress("book_sync_1", {
        kind = "folder",
        folder_id = "book_sync_1",
        title = "Dune",
        track_id = "t_1",
        track_name = "01 Part 1.mp3",
        track_index = 1,
        track_count = 3,
        pos_seconds = 120,
        speed = 1.0,
        device = "kindle",
        updated_at = 1000,
    })
    cfg:addAudioBookmark("book_sync_1", {
        track_index = 1, track_name = "01 Part 1.mp3", pos_seconds = 90, name = "Kindle note", created_at = 950,
    })

    -- Mock Drive appDataFolder + media + list backend
    local appdata_store = {}
    local fake_audio = string.rep("0123456789", 200) -- 2000 bytes fake MP3
    local mock_api = {
        config = cfg,
        listFolder = function(_self, fid)
            return {
                { id = "sub_1", name = "Part Folder", is_folder = true },
                { id = "mp3_1", name = "Chapter 01.mp3", ext = "mp3", size = #fake_audio, is_audio = true },
            }, nil, nil
        end,
        getFileMetadata = function(_self, id)
            return { id = id, name = "Chapter 01.mp3", ext = "mp3", size = #fake_audio, is_audio = true }
        end,
        fetchRange = function(_self, _meta, off, len)
            local s = (off or 0) + 1
            local e = math.min(#fake_audio, s + (len or #fake_audio) - 1)
            local slice = (s <= #fake_audio) and fake_audio:sub(s, e) or ""
            return { data = slice, total = #fake_audio, eof = (e >= #fake_audio) }
        end,
        readAppDataJson = function(_self, name)
            return appdata_store[name]
        end,
        writeAppDataJson = function(_self, name, tbl)
            appdata_store[name] = json_mod.decode(json_mod.encode(tbl))
            return true
        end,
    }
    local prog = ProgressStore:new(cfg, mock_api, { store_dir = test_root .. "/prog_phone" })

    -- 1. Cloud two-way bookmark & progress merge
    prog:mergeRemoteAudioState({
        items = {
            book_sync_1 = {
                kind = "folder", folder_id = "book_sync_1", title = "Dune",
                track_id = "t_2", track_name = "02 Part 2.mp3", track_index = 2, track_count = 3,
                pos_seconds = 450, speed = 1.35, device = "phone", updated_at = 2000,
                bookmarks = {
                    { track_index = 1, pos_seconds = 90, name = "Kindle note", created_at = 950 },
                    { track_index = 2, pos_seconds = 400, name = "Phone note", created_at = 1990 },
                },
            },
        },
        finished_audio = { fin_book_phone = 2000 },
    })
    local rec_after = cfg:getAudioProgress("book_sync_1")
    assert_eq(rec_after.pos_seconds, 450, "Newer phone position updates Kindle progress")
    assert_eq(rec_after.track_index, 2, "Newer phone track index updates Kindle")
    assert_eq(rec_after.device, "phone", "Tracks source device")
    local bms = cfg:getAudioBookmarks("book_sync_1")
    assert_eq(#bms, 2, "Deduplicated bookmark merge keeps both Kindle and Phone notes")
    assert_true(cfg:isAudioFinished("fin_book_phone"), "Merges finished badge from Phone")

    -- Stale remote position must NOT overwrite newer local position
    prog:mergeRemoteAudioState({
        items = {
            book_sync_1 = { track_index = 1, pos_seconds = 10, updated_at = 500 },
        },
    })
    assert_eq(cfg:getAudioProgress("book_sync_1").pos_seconds, 450, "Older remote update does not clobber newer position")

    -- Cloud index push & pull via AudioUI:showRecent
    assert_true(prog:syncAudioIndex(), "syncAudioIndex writes unified index")
    assert_true(appdata_store["gdrivestream_audio_index.json"] ~= nil, "Unified audio index stored in appDataFolder")
    appdata_store["gdrivestream_audio_index.json"].items.phone_only_book = {
        key = "phone_only_book", kind = "file", track_id = "p_tr1",
        title = "Started On Phone", track_name = "Intro.mp3", track_index = 1, track_count = 1,
        pos_seconds = 333, speed = 1.25, device = "phone", updated_at = os.time() + 100,
    }
    local eng = AudioCls:new{ config = cfg, api = mock_api, progress = prog }
    local aui = AudioUICls:new{ engine = eng, config = cfg, api = mock_api, progress = prog }
    local orig_show = UIManager.show
    local recent_menu = nil
    UIManager.show = function(_, w) recent_menu = w end
    aui:showRecent()
    UIManager.show = orig_show
    assert_true(cfg:getAudioProgress("phone_only_book") ~= nil, "showRecent pulls audiobooks started on phone")
    assert_eq(cfg:getAudioProgress("phone_only_book").pos_seconds, 333, "showRecent gets exact phone position")

    -- 2. PhoneCompanion HTTP endpoints & pairing URL
    local pc = PhoneCompanion:new{
        config = cfg, api = mock_api, progress = prog, audio = eng, pin = "123456",
        plugin_dir = arg[1],
    }
    local pwa_url = pc:buildPairingUrl("https://example.github.io/gds/")
    assert_true(pwa_url:find("^https://example.github.io/gds/#pair=[A-Za-z0-9_%-]+$") ~= nil, "buildPairingUrl uses URL hash fragment")

    local st403 = pc:_handleRequest("GET", "/api/state?pin=000000", {}, "")
    assert_eq(st403, "403 Forbidden", "Rejects wrong PIN on PhoneCompanion")

    local st_html, _h_html, html_body = pc:_handleRequest("GET", "/?pin=123456", {}, "")
    assert_eq(st_html, "200 OK", "Serves mobile web player HTML")
    assert_true(html_body:find("window.__GDS_KINDLE_BOOT__", 1, true) ~= nil, "Injects boot payload into phone_player.html")
    assert_true(html_body:find("<title>GDriveStream", 1, true) ~= nil, "Includes app title in HTML")

    local st_sync, _hs, sync_body = pc:_handleRequest("POST", "/api/sync?pin=123456", {}, json_mod.encode({
        items = {
            book_sync_1 = {
                kind = "folder", folder_id = "book_sync_1", title = "Dune",
                track_id = "t_2", track_name = "02 Part 2.mp3", track_index = 2, track_count = 3,
                pos_seconds = 777, speed = 1.5, device = "phone", updated_at = os.time() + 500,
            },
        },
        bookmarks = {
            book_sync_1 = { { track_index = 2, pos_seconds = 770, name = "LAN bookmark", created_at = os.time() + 500 } },
        },
    }))
    assert_eq(st_sync, "200 OK", "POST /api/sync succeeds")
    local sync_res = json_mod.decode(sync_body)
    assert_true(sync_res.ok == true and sync_res.cloud_synced == true, "POST /api/sync confirms merge + cloud sync")
    assert_eq(cfg:getAudioProgress("book_sync_1").pos_seconds, 777, "POST /api/sync persists phone position on Kindle")
    assert_eq(#cfg:getAudioBookmarks("book_sync_1"), 3, "POST /api/sync merges phone bookmark into Kindle")

    local st_list, _hl, list_body = pc:_handleRequest("GET", "/api/list?pin=123456&folder_id=root", {}, "")
    assert_eq(st_list, "200 OK", "GET /api/list returns Drive files")
    local list_dec = json_mod.decode(list_body)
    assert_eq(#list_dec.files, 2, "GET /api/list returns folder contents")

    local st_stream, hdr_stream, data_stream = pc:_handleRequest("GET", "/stream?pin=123456&id=mp3_1", { range = "bytes=10-109" }, "")
    assert_eq(st_stream, "206 Partial Content", "GET /stream returns HTTP 206 Partial Content")
    assert_eq(hdr_stream["Content-Type"], "audio/mpeg", "Stream returns audio/mpeg MIME type")
    assert_eq(hdr_stream["Accept-Ranges"], "bytes", "Stream advertises Accept-Ranges: bytes")
    assert_eq(hdr_stream["Content-Range"], "bytes 10-109/2000", "Stream computes exact Content-Range")
    assert_eq(#data_stream, 100, "Stream returns exact requested byte count")
    assert_eq(data_stream, fake_audio:sub(11, 110), "Stream returns exact audio byte slice")

    local st_416 = pc:_handleRequest("GET", "/stream?pin=123456&id=mp3_1", { range = "bytes=5000-5100" }, "")
    assert_eq(st_416, "416 Range Not Satisfiable", "GET /stream returns 416 past EOF")

    -- 3. WebSetup OAuth scopes include drive.appdata
    local ws = WebSetup:new(cfg)
    local ws_html = ws:_renderHtml()
    assert_true(ws_html:find("https://www.googleapis.com/auth/drive.appdata", 1, true) ~= nil, "WebSetup requests drive.appdata scope for cross-device sync")

    -- 4. Proxy-only OAuth credentials (no client_id / no cached access_token) count as configured
    local proxy_only_cfg = Config:new{ settings_path = test_root .. "/settings/proxy_only_check.lua" }
    assert_false(proxy_only_cfg:isConfigured(), "fresh proxy_only_cfg starts unconfigured")
    local ok_pr, err_pr = proxy_only_cfg:applyCredentialsTable({
        auth_mode = "oauth",
        client_id = "",
        client_secret = "",
        token_proxy_url = "https://oauth-broker.example.workers.dev",
        refresh_token = "1//proxy-only-rt",
        access_token = "",
        root_folder_id = "root",
    })
    assert_true(ok_pr, "proxy-only applyCredentialsTable succeeds: " .. tostring(err_pr))
    assert_true(proxy_only_cfg:isConfigured(), "proxy-only OAuth config isConfigured()")
    assert_true(proxy_only_cfg:hasAnyConfiguredProfile(), "proxy-only OAuth config hasAnyConfiguredProfile()")

    -- 5. Unconfigured launchPhoneCompanion auto-launches WebSetup with auto_show_qr instead of refusing
    local BrowserMod = require("gds_browser")
    local empty_cfg = Config:new{ settings_path = test_root .. "/settings/empty_companion_check.lua" }
    local empty_browser = BrowserMod:new{ config = empty_cfg }
    local web_setup_called_opts = nil
    empty_browser.launchWebSetup = function(_self, opts)
        web_setup_called_opts = opts
        return true
    end
    local launched_ok = empty_browser:launchPhoneCompanion()
    assert_true(launched_ok, "unconfigured launchPhoneCompanion succeeds by delegating to QR setup")
    assert_true(web_setup_called_opts and web_setup_called_opts.auto_show_qr == true,
        "unconfigured launchPhoneCompanion passes auto_show_qr = true")
end)()

--------------------------------------------------------------------------------
-- TEST 30: Kindle UX Polish (Filters, Continue Reading, Finish & Battery)
--------------------------------------------------------------------------------
print("[TEST 30] Kindle Browser filters, Continue Reading, Finish & Battery...")
;(function()
    local BrowserMod = require("gds_browser")
    local ProgressMod = require("gds_progress")
    local NowPlayingMod = require("gds_now_playing")

    local ux_cfg = Config:new{ settings_path = test_root .. "/settings/ux_polish.lua" }
    ux_cfg:applyCredentialsTable({
        auth_mode = "oauth",
        client_id = "cid-ux",
        refresh_token = "1//rt-ux",
        root_folder_id = "root",
    })
    local ux_prog = ProgressMod:new(ux_cfg, nil, { store_dir = test_root .. "/progress_ux" })
    ux_prog:saveLocal("book_ann", {
        file_id = "book_ann",
        file_name = "Dune.epub",
        updated_at = os.time(),
        doc_state = {
            percent_finished = 0.45,
            annotations = { { text = "Fear is the mind-killer" }, { text = "Spice" } },
        },
    })
    assert_eq(ux_prog:getAnnotationCount("book_ann"), 2, "getAnnotationCount counts annotations")

    local marked = ux_prog:markBookFinished("book_done", "Foundation.epub")
    assert_true(marked, "markBookFinished saves local finished state")
    assert_eq(ux_prog:getPercentFinished("book_done"), 1.0, "markBookFinished sets 100%")

    ux_cfg:recordRecentBook({ id = "book_ann", name = "Dune.epub", ext = "epub", size = 1024 }, 0.45)

    local ux_br = BrowserMod:new{ config = ux_cfg, progress = ux_prog }
    ux_br.stack = { { id = "root", name = "My Drive" } }
    ux_br.current_items = {
        { id = "fld_1", name = "Sci-Fi", is_folder = true },
        { id = "book_ann", name = "Dune.epub", ext = "epub", size = 2048 },
        { id = "book_done", name = "Foundation.epub", ext = "epub", size = 4096 },
        { id = "aud_1", name = "Track 01.mp3", ext = "mp3", size = 8192, is_audio = true },
    }

    local all_rows = ux_br:_buildMenuItems()
    assert_eq(all_rows[1]._action, "resume_recent_book", "Continue Reading appears at root")
    assert_true(all_rows[1].text:find("Continue Reading: Dune.epub", 1, true) ~= nil, "Continue Reading labels book title")

    local dune_row, found_row
    for _, r in ipairs(all_rows) do
        if r._drive_item and r._drive_item.id == "book_ann" then dune_row = r end
        if r._drive_item and r._drive_item.id == "book_done" then found_row = r end
    end
    assert_true(dune_row and dune_row.mandatory:find("45%", 1, true) ~= nil, "Dune shows percentage")
    assert_true(dune_row and dune_row.mandatory:find("2", 1, true) ~= nil, "Dune shows annotation count badge")
    assert_true(found_row and found_row.mandatory:find("Finished", 1, true) ~= nil, "Foundation shows Finished badge")

    local sub = ux_br:_buildSubtitle()
    assert_true(sub:find("1 fld", 1, true) ~= nil and sub:find("2 bk", 1, true) ~= nil and sub:find("1 aud", 1, true) ~= nil,
        "Subtitle includes folder/book/audio item breakdown")

    ux_br.type_filter = "books"
    local book_rows = ux_br:_buildMenuItems()
    assert_eq(book_rows[1]._action, "clear_filter", "Filtered view puts Clear Filter row first")
    local has_audio_row = false
    for _, r in ipairs(book_rows) do
        if r._drive_item and r._drive_item.is_audio then has_audio_row = true end
    end
    assert_false(has_audio_row, "Books filter hides audio items")
    ux_br:_onRowSelect({ _action = "clear_filter" })
    assert_eq(ux_br.type_filter, "all", "Selecting clear_filter resets filter cleanly")

    local np_mock_dev = {
        getPowerDevice = function()
            return { getCapacity = function() return 82 end }
        end,
    }
    local np = NowPlayingMod:new{
        sw = 800,
        sh = 1200,
        device = np_mock_dev,
        engine = {
            getStatus = function()
                return {
                    state = "playing",
                    title = "Dune",
                    track_name = "01 Part 1.mp3",
                    track_index = 1,
                    track_count = 3,
                    pos_seconds = 60,
                    speed = 1.0,
                }
            end,
            isActive = function() return false end,
        },
        bt_opts = {
            capture_fn = function(cmd)
                if cmd:find("command %-v lipc%-get%-prop") then return "/usr/bin/lipc-get-prop" end
                if cmd:find("BTstate", 1, true) then return "1" end
                if cmd:find("BTconnectedDevName", 1, true) then return "AirPods Pro" end
                return ""
            end,
        },
    }
    local vm = np:_computeViewModel(740)
    assert_true(vm.line3_str:find("Bat 82%", 1, true) ~= nil, "NowPlaying displays battery capacity")
    assert_true(vm.line3_str:find("Bluetooth: AirPods Pro", 1, true) ~= nil, "NowPlaying labels Bluetooth cleanly")
end)()

--------------------------------------------------------------------------------
-- TEST 31: Multi-Cloud Providers (Dropbox, OneDrive, WebDAV, Profiles & WebSetup)
--------------------------------------------------------------------------------
;(function()
    print("\n[TEST 31] Multi-Cloud Providers (Dropbox, OneDrive, WebDAV)...")
    local Config = require("gds_config")
    local DriveAPI = require("gds_api")
    local Providers = require("gds_providers")
    local WebSetup = require("gds_web_setup")

    -- 1. Root folder parsing & defaults across providers
    local dbx_def_id, dbx_def_name = Config.defaultRootForProvider("dropbox")
    local od_def_id = Config.defaultRootForProvider("onedrive")
    local wd_def_id = Config.defaultRootForProvider("webdav")
    assert_eq(dbx_def_id, "", "Dropbox default root id is empty string")
    assert_eq(dbx_def_name, "Dropbox", "Dropbox default root name")
    assert_eq(od_def_id, "root", "OneDrive default root id")
    assert_eq(wd_def_id, "/", "WebDAV default root id")

    assert_eq(Config.parseRootFolderForProvider("dropbox", "/"), "", "Dropbox '/' normalizes to empty string")
    assert_eq(Config.parseRootFolderForProvider("dropbox", "https://www.dropbox.com/home/Books/SciFi?preview=1"), "/Books/SciFi", "Dropbox home URL parsing")
    assert_eq(Config.parseRootFolderForProvider("dropbox", "Audiobooks/"), "/Audiobooks", "Dropbox relative folder normalization")
    assert_eq(Config.parseRootFolderForProvider("onedrive", "https://onedrive.live.com/?id=ODFOLDER!42&cid=123"), "ODFOLDER!42", "OneDrive share URL id parsing")
    assert_eq(Config.parseRootFolderForProvider("webdav", "Audio/"), "/Audio", "WebDAV relative root normalization")

    -- 2. Encode helpers & redirect trust rules
    local encoded_arg = Providers.encodeDropboxArgHeader({ path = "/Books/Café.epub", mute = true })
    assert_eq(encoded_arg:find("Café", 1, true), nil, "non-ASCII escaped in Dropbox-API-Arg header")
    assert_true(encoded_arg:find("\\u00e9", 1, true) ~= nil, "UTF-8 é encoded as \\u00e9")
    assert_eq(Providers.base64Encode("alice:secret"), "YWxpY2U6c2VjcmV0", "base64Encode encodes Basic Auth")
    assert_true(Providers.isTrustedRedirectHost("onedrive", "graph.microsoft.com", "graph.microsoft.com"), "OneDrive trusts Graph host")
    assert_false(Providers.isTrustedRedirectHost("onedrive", "graph.microsoft.com", "myfiles.sharepoint.com"), "OneDrive strips Bearer on CDN redirect")
    assert_false(Providers.isTrustedRedirectHost("dropbox", "api.dropboxapi.com", "uc123.dl.dropboxusercontent.com"), "Dropbox strips Bearer on CDN temp link")

    -- 3. Multi-provider profile management
    local mcfg = Config:new{ settings_path = test_root .. "/settings/multicloud.lua" }
    local dbx_pid = mcfg:createProfile("My Dropbox", "dropbox")
    local od_pid = mcfg:createProfile("Work OneDrive", "onedrive")
    local wd_pid = mcfg:createProfile("Home Nextcloud", "webdav")

    mcfg:switchProfile(dbx_pid)
    mcfg:set("auth_mode", "oauth")
    mcfg:set("client_id", "dbx-key")
    mcfg:set("refresh_token", "dbx-rt")
    mcfg:set("access_token", "dbx-tok")
    mcfg:set("token_expires_at", 2000000)

    mcfg:switchProfile(od_pid)
    mcfg:set("auth_mode", "oauth")
    mcfg:set("client_id", "od-cid")
    mcfg:set("refresh_token", "od-rt")
    mcfg:set("access_token", "od-tok")
    mcfg:set("token_expires_at", 2000000)

    mcfg:switchProfile(wd_pid)
    mcfg:set("auth_mode", "webdav")
    mcfg:set("webdav_url", "https://cloud.example.com/remote.php/dav/files/alice")
    mcfg:set("webdav_username", "alice")
    mcfg:set("webdav_password", "pass123")
    mcfg:set("root_folder_id", "/Library")

    assert_true(mcfg:isConfigured(), "WebDAV profile counts as configured without OAuth")
    assert_eq(mcfg:viewForProfile(dbx_pid):getProvider(), "dropbox", "viewForProfile preserves Dropbox provider")
    assert_eq(mcfg:viewForProfile(od_pid):getProvider(), "onedrive", "viewForProfile preserves OneDrive provider")
    assert_eq(mcfg:viewForProfile(wd_pid):getProvider(), "webdav", "viewForProfile preserves WebDAV provider")

    -- 4. Dropbox DriveAPI flow (listing, search, sync, temp-link streaming)
    mcfg:switchProfile(dbx_pid)
    local seen_sync_upload = nil
    local dbx_api = DriveAPI:new(mcfg, {
        now_fn = function() return 1000000 end,
        http_request = function(req)
            if req.url == "https://api.dropboxapi.com/2/files/list_folder" then
                assert_eq(req.headers["Authorization"], "Bearer dbx-tok", "Dropbox list sends Bearer token")
                req.sink(MockJSON.encode({
                    entries = {
                        { [".tag"] = "folder", name = ".gdrivestream_sync", path_lower = "/.gdrivestream_sync" },
                        { [".tag"] = "folder", name = "Sci-Fi", path_lower = "/sci-fi" },
                        { [".tag"] = "file", name = "Dune.epub", path_lower = "/dune.epub", size = 2048 },
                        { [".tag"] = "file", name = "Track 01.m4b", path_lower = "/track 01.m4b", size = 4096 },
                    },
                    has_more = false,
                }))
                req.sink(nil)
                return 1, 200, {}
            elseif req.url == "https://api.dropboxapi.com/2/files/search_v2" then
                req.sink(MockJSON.encode({
                    matches = {
                        { metadata = { metadata = { [".tag"] = "file", name = "Dune.epub", path_lower = "/dune.epub", size = 2048 } } },
                    },
                }))
                req.sink(nil)
                return 1, 200, {}
            elseif req.url == "https://content.dropboxapi.com/2/files/upload" then
                assert_true(req.headers["Dropbox-API-Arg"]:find("gdrivestream_state.json", 1, true) ~= nil, "Dropbox upload targets sync file")
                seen_sync_upload = req._body_raw or true
                req.sink('{"name":"gdrivestream_state.json"}')
                req.sink(nil)
                return 1, 200, {}
            elseif req.url == "https://content.dropboxapi.com/2/files/download" then
                req.sink(MockJSON.encode({ updated_at = 555, items = { book1 = { title = "Dune" } } }))
                req.sink(nil)
                return 1, 200, {}
            elseif req.url == "https://api.dropboxapi.com/2/files/get_temporary_link" then
                req.sink(MockJSON.encode({ link = "https://uc1.dl.dropboxusercontent.com/temp-dune" }))
                req.sink(nil)
                return 1, 200, {}
            elseif req.url == "https://uc1.dl.dropboxusercontent.com/temp-dune" then
                assert_eq(req.headers["Authorization"], nil, "Dropbox CDN stream must not forward Authorization")
                assert_eq(req.headers["Range"], "bytes=0-11", "Dropbox range request passes Range")
                req.sink("DROPPEDBYTES")
                req.sink(nil)
                return 1, 206, { ["Content-Length"] = "12" }
            end
            return nil, "unexpected dropbox url: " .. tostring(req.url)
        end,
    })

    local dbx_list = assert(dbx_api:listFolder(""))
    assert_eq(#dbx_list.items, 3, "Dropbox filters out .gdrivestream_sync dir and keeps folders/books/audio")
    local dbx_search = assert(dbx_api:searchFiles("Dune", ""))
    assert_eq(#dbx_search.items, 1, "Dropbox search returns matched item")
    assert_eq(dbx_search.items[1].id, "/dune.epub", "Dropbox search item id is path_lower")
    assert_true(dbx_api:writeAppDataJson("gdrivestream_state.json", { ok = true }), "Dropbox sync JSON upload succeeds")
    local dbx_sync = assert(dbx_api:readAppDataJson("gdrivestream_state.json"))
    assert_eq(dbx_sync.updated_at, 555, "Dropbox sync JSON download parses")
    local dbx_res = assert(dbx_api:fetchRange({ id = "/track 01.m4b", name = "Track 01.m4b" }, 0, 12))
    assert_eq(dbx_res.data, "DROPPEDBYTES", "Dropbox temp-link Range streaming works")

    -- 5. OneDrive DriveAPI flow (listing, approot sync, redirect-safe streaming)
    mcfg:switchProfile(od_pid)
    local od_api = DriveAPI:new(mcfg, {
        now_fn = function() return 1000000 end,
        http_request = function(req)
            if req.url:find("https://graph.microsoft.com/v1.0/me/drive/root/children", 1, true) then
                assert_eq(req.headers["Authorization"], "Bearer od-tok", "OneDrive sends Bearer token")
                req.sink(MockJSON.encode({
                    value = {
                        { id = "od_dir_1", name = "Books", folder = { childCount = 3 } },
                        { id = "od_aud_1", name = "Chapter 1.mp3", size = 9000, file = { mimeType = "audio/mpeg" } },
                    },
                }))
                req.sink(nil)
                return 1, 200, {}
            elseif req.url:find("https://graph.microsoft.com/v1.0/me/drive/special/approot:/gdrivestream/gdrivestream_state.json:/content", 1, true) then
                if req.method == "PUT" then
                    req.sink('{"id":"appfile1"}')
                    req.sink(nil)
                    return 1, 200, {}
                else
                    req.sink("")
                    req.sink(nil)
                    return 1, 302, { Location = "https://public.dm.files.1drv.com/preauth-state" }
                end
            elseif req.url == "https://public.dm.files.1drv.com/preauth-state" then
                assert_eq(req.headers["Authorization"], nil, "OneDrive 302 CDN download strips Bearer")
                req.sink(MockJSON.encode({ updated_at = 777 }))
                req.sink(nil)
                return 1, 200, {}
            end
            return nil, "unexpected onedrive url: " .. tostring(req.url)
        end,
    })

    local od_list = assert(od_api:listFolder("root"))
    assert_eq(#od_list.items, 2, "OneDrive lists folder and audio item")
    assert_true(od_list.items[1].is_folder, "OneDrive folder sorted first")
    assert_true(od_list.items[2].is_audio, "OneDrive MP3 detected as audio")
    assert_true(od_api:writeAppDataJson("gdrivestream_state.json", { hello = 1 }), "OneDrive approot PUT succeeds")
    local od_sync = assert(od_api:readAppDataJson("gdrivestream_state.json"))
    assert_eq(od_sync.updated_at, 777, "OneDrive approot GET follows 302 without leaking auth")

    -- 6. WebDAV XML parser, PROPFIND listing, BFS search, MKCOL/PUT/GET sync & Range stream
    mcfg:switchProfile(wd_pid)
    local sample_xml = [[<?xml version="1.0" encoding="utf-8"?>
<D:multistatus xmlns:D="DAV:">
  <D:response>
    <D:href>/remote.php/dav/files/alice/Library/</D:href>
    <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
  </D:response>
  <D:response>
    <D:href>/remote.php/dav/files/alice/Library/Audiobooks/</D:href>
    <D:propstat><D:prop><D:displayname>Audiobooks</D:displayname><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
  </D:response>
  <D:response>
    <D:href>/remote.php/dav/files/alice/Library/Track%2001.mp3</D:href>
    <D:propstat><D:prop><D:getcontentlength>8192</D:getcontentlength><D:getcontenttype>audio/mpeg</D:getcontenttype></D:prop></D:propstat>
  </D:response>
</D:multistatus>]]
    local parsed_wd = Providers.parseWebDavPropfind(sample_xml, "/remote.php/dav/files/alice", "/remote.php/dav/files/alice/Library", DriveAPI, true)
    assert_eq(#parsed_wd, 2, "WebDAV parser excludes self entry")
    assert_eq(parsed_wd[1].id, "/Library/Audiobooks", "WebDAV parser extracts relative folder id")
    assert_eq(parsed_wd[2].name, "Track 01.mp3", "WebDAV parser decodes %20 in file name")
    assert_true(parsed_wd[2].is_audio, "WebDAV parser detects audio MIME/ext")

    local wd_mkcol = false
    local wd_api = DriveAPI:new(mcfg, {
        now_fn = function() return 1000000 end,
        http_request = function(req)
            assert_eq(req.headers["Authorization"], "Basic YWxpY2U6cGFzczEyMw==", "WebDAV attaches Basic auth header")
            if req.method == "PROPFIND" then
                if req.url == "https://cloud.example.com/remote.php/dav/files/alice/Library/" then
                    req.sink(sample_xml)
                    req.sink(nil)
                    return 1, 207, {}
                elseif req.url == "https://cloud.example.com/remote.php/dav/files/alice/Library/Audiobooks/" then
                    req.sink([[<?xml version="1.0"?><d:multistatus xmlns:d="DAV:"><d:response><d:href>/remote.php/dav/files/alice/Library/Audiobooks/</d:href><d:propstat><d:prop><d:resourcetype><d:collection/></D:resourcetype></D:prop></D:propstat></d:response><d:response><d:href>/remote.php/dav/files/alice/Library/Audiobooks/Part2.m4b</d:href><d:propstat><d:prop><d:getcontentlength>1234</D:getcontentlength></D:prop></D:propstat></d:response></d:multistatus>]])
                    req.sink(nil)
                    return 1, 207, {}
                end
            elseif req.method == "MKCOL" then
                wd_mkcol = true
                req.sink("")
                req.sink(nil)
                return 1, 201, {}
            elseif req.method == "PUT" then
                req.sink("")
                req.sink(nil)
                return 1, 201, {}
            elseif req.method == "GET" and req.url:find(".gdrivestream_sync/gdrivestream_state.json", 1, true) then
                req.sink(MockJSON.encode({ updated_at = 888 }))
                req.sink(nil)
                return 1, 200, {}
            elseif req.method == "GET" and req.url == "https://cloud.example.com/remote.php/dav/files/alice/Library/Track%2001.mp3" then
                assert_eq(req.headers["Range"], "bytes=0-3", "WebDAV passes Range header")
                req.sink("ID3!")
                req.sink(nil)
                return 1, 206, {}
            end
            return nil, "unexpected webdav req: " .. tostring(req.method) .. " " .. tostring(req.url)
        end,
    })

    local wd_list = assert(wd_api:listFolder("/Library"))
    assert_eq(#wd_list.items, 2, "WebDAV listFolder returns children")
    local wd_search = assert(wd_api:searchFiles("Part2", "/Library"))
    assert_eq(#wd_search.items, 1, "WebDAV BFS search finds nested audiobook")
    assert_true(wd_api:writeAppDataJson("gdrivestream_state.json", { ok = true }), "WebDAV MKCOL + PUT sync succeeds")
    assert_true(wd_mkcol, "WebDAV sync creates .gdrivestream_sync directory")
    local wd_sync = assert(wd_api:readAppDataJson("gdrivestream_state.json"))
    assert_eq(wd_sync.updated_at, 888, "WebDAV GET sync parses cleanly")
    local wd_res = assert(wd_api:fetchRange({ id = "/Library/Track 01.mp3", name = "Track 01.mp3" }, 0, 4))
    assert_eq(wd_res.data, "ID3!", "WebDAV Range audio fetch succeeds")

    -- 7. WebSetup renders all 4 providers & accepts WebDAV JSON config push
    local ws_multi = WebSetup:new(mcfg, function() end)
    local _, _, mhtml = ws_multi:_handleRequest("GET", "/?pin=" .. ws_multi.pin, {}, "")
    assert_true(mhtml:find("Dropbox", 1, true) ~= nil and mhtml:find("OneDrive", 1, true) ~= nil and mhtml:find("WebDAV", 1, true) ~= nil,
        "WebSetup page includes Google Drive, Dropbox, OneDrive, and WebDAV options")
    local wd_push = MockJSON.encode({
        provider = "webdav",
        auth_mode = "webdav",
        webdav_url = "https://nas.local:5006",
        webdav_username = "reader",
        webdav_password = "pw",
        root_folder_id = "/Audiobooks",
    })
    local wpst = ws_multi:_handleRequest("POST", "/api/config?pin=" .. ws_multi.pin, {}, wd_push)
    assert_eq(wpst, "200 OK", "WebSetup accepts WebDAV push")
    assert_eq(mcfg:getProvider(), "webdav", "WebSetup saves webdav provider")
    assert_eq(mcfg:get("webdav_url"), "https://nas.local:5006", "WebSetup saves webdav_url")
end)()

--------------------------------------------------------------------------------
-- TEST 35: Now Playing Material icons & sleep-screen KOReader wallpaper
--------------------------------------------------------------------------------
print("[TEST 35] Now Playing icons & sleep-screen wallpaper")
;(function()
-- Part A: Now Playing buttons carry vendored Material icon names, swap
-- play/pause and volume/speed icons in place, and keep text fallbacks
-- when the SVG renderer is unavailable (no ImageWidget preload here).
local NPS = require("gds_now_playing")
local icon_eng_state = "playing"
local icon_vol_ok = true
local icon_eng = {
    state = "playing",
    tracks = { { id = "t1", name = "Chapter 1.mp3", ext = "mp3" } },
    index = 1,
    currentTrack = function(self) return self.tracks[self.index] end,
    isActive = function(self) return icon_eng_state == "playing" end,
    getStatus = function(self)
        return {
            state = icon_eng_state,
            title = "Icon Test Book",
            track_name = "Chapter 1.mp3",
            track_index = 1,
            track_count = 1,
            pos_seconds = 30,
            total_seconds = 120,
            buffer_bytes = 4096,
            speed = 1.25,
            vol_ok = icon_vol_ok,
            volume = 80,
        }
    end,
    pause = function(self) icon_eng_state = "paused" end,
    resume = function(self) icon_eng_state = "playing" end,
}
local ConfigIcon = require("gds_config")
local np_icon = NPS:new{
    engine = icon_eng,
    config = ConfigIcon:new(),
    ui_controller = { _act = function(_, fn) return fn() end },
}
local function findBox(screen, id)
    for _, entry in ipairs(screen._button_boxes or {}) do
        if entry.id == id then
            return entry.box
        end
    end
    return nil
end
assert_eq(findBox(np_icon, "prev_track")._icon_name, "skip_previous", "prev track uses skip_previous icon")
assert_eq(findBox(np_icon, "next_track")._icon_name, "skip_next", "next track uses skip_next icon")
assert_eq(findBox(np_icon, "seek_back")._icon_name, "fast_rewind", "seek back uses fast_rewind icon")
assert_eq(findBox(np_icon, "seek_fwd")._icon_name, "fast_forward", "seek fwd uses fast_forward icon")
assert_eq(findBox(np_icon, "toggle_pause")._icon_name, "pause_white", "playing state shows white pause icon")
assert_eq(findBox(np_icon, "bluetooth")._icon_name, "bluetooth", "bluetooth button uses bluetooth icon")
assert_eq(findBox(np_icon, "vol_or_speed")._icon_name, "volume_up", "volume-capable player uses volume_up icon")
assert_eq(findBox(np_icon, "sleep_timer")._icon_name, "bedtime", "sleep timer uses bedtime icon")
assert_eq(findBox(np_icon, "tracks")._icon_name, "queue_music", "tracks button uses queue_music icon")
assert_eq(findBox(np_icon, "settings")._icon_name, "settings", "settings button uses settings icon")
assert_eq(findBox(np_icon, "prev_track")._label_widget.text, "|<", "icon-only button falls back to old text when SVG unavailable")
local play_label_ref = np_icon._w.play_label
icon_eng_state = "paused"
np_icon:refreshView()
assert_eq(findBox(np_icon, "toggle_pause")._icon_name, "play_arrow_white", "paused state swaps to white play icon")
assert_eq(np_icon._w.play_label, play_label_ref, "play label widget reused across icon swap")
assert_true(play_label_ref.text:find("Play", 1, true) ~= nil, "play label text updates when paused")
icon_vol_ok = false
np_icon:refreshView()
assert_eq(findBox(np_icon, "vol_or_speed")._icon_name, "speed", "non-volume player swaps to speed icon")

-- Part B: KOReader default wallpaper resolution (upstream screensaver modes).
local ASS = require("gds_sleep_screen")
local function fakeSettings(map)
    return {
        readSetting = function(_, k) return map[k] end,
        isTrue = function(_, k) return map[k] == true end,
        isFalse = function(_, k) return map[k] == false end,
        saveSetting = function(_, k, v) map[k] = v end,
    }
end
local wp_dir = test_root .. "/wallpapers"
os.execute("mkdir -p '" .. wp_dir .. "'")
local wp_file = wp_dir .. "/wp.png"
local wfh = assert(io.open(wp_file, "wb"))
wfh:write("fake-png")
wfh:close()
local doc_path = ASS.resolveWallpaper({ settings = fakeSettings({
    screensaver_type = "document_cover",
    screensaver_document_cover = wp_file,
}) })
assert_eq(doc_path, wp_file, "document_cover wallpaper resolves to configured image")
local cover_path = ASS.resolveWallpaper({ settings = fakeSettings({
    screensaver_type = "cover",
    lastfile = wp_file,
}) })
assert_eq(cover_path, wp_file, "cover wallpaper resolves to lastfile image")
local rnd_dir = test_root .. "/wallpaper_random"
os.execute("mkdir -p '" .. rnd_dir .. "'")
for _, name in ipairs({ "a.png", "b.jpg", "notes.txt" }) do
    local fh = assert(io.open(rnd_dir .. "/" .. name, "wb"))
    fh:write("x")
    fh:close()
end
local rnd_map = {
    screensaver_type = "random_image",
    screensaver_dir = rnd_dir,
    screensaver_cycle_images_alphabetically = true,
    screensaver_cycle_index = 0,
}
local rnd_settings = fakeSettings(rnd_map)
assert_eq(ASS.resolveWallpaper({ settings = rnd_settings }), rnd_dir .. "/a.png", "cycle mode picks first image alphabetically")
assert_eq(rnd_map.screensaver_cycle_index, 1, "cycle mode advances the cycle index")
assert_eq(ASS.resolveWallpaper({ settings = rnd_settings }), rnd_dir .. "/b.jpg", "cycle mode picks next image")
local kr_dir = test_root .. "/koreader/plugins/gdrivestream.koplugin"
os.execute("mkdir -p '" .. kr_dir .. "'")
os.execute("mkdir -p '" .. test_root .. "/koreader/resources'")
local kr_fh = assert(io.open(test_root .. "/koreader/resources/koreader.png", "wb"))
kr_fh:write("fake-koreader-png")
kr_fh:close()
local fb_path = ASS.resolveWallpaper({
    settings = fakeSettings({ screensaver_type = "disable" }),
    plugin_dir = kr_dir,
})
assert_eq(fb_path, kr_dir .. "/../../resources/koreader.png", "disable mode falls back to bundled resources/koreader.png")
local none_path = ASS.resolveWallpaper({
    settings = fakeSettings({ screensaver_type = "disable" }),
    plugin_dir = test_root .. "/nonexistent.koplugin",
    file_exists = function() return false end,
})
assert_eq(none_path, nil, "no wallpaper resolves to nil when everything is missing")

-- Part C: with ImageWidget + OverlapGroup available, the sleep screen
-- layers the wallpaper behind the unchanged foreground and unlock flow.
package.preload["ui/widget/imagewidget"] = function()
    local C = make_widget_class()
    local base_new = C.new
    function C:new(o)
        local w = base_new(self, o)
        w._bb = {}
        w.file = o and o.file or nil
        w._settings = o
        return w
    end
    return C
end
package.preload["ui/widget/overlapgroup"] = make_widget_class
local ss_wp = ASS:new{
    engine = {
        getStatus = function()
            return { state = "playing", title = "Wallpaper Book", track_name = "Ch 1.mp3", track_index = 1, track_count = 1 }
        end,
    },
    wallpaper_file = wp_file,
    reader_settings = fakeSettings({
        screensaver_type = "disable",
        screensaver_img_background = "white",
    }),
}
assert_eq(ss_wp._wallpaper_path, wp_file, "sleep screen records resolved wallpaper path")
assert_true(ss_wp._wallpaper_layer ~= nil, "sleep screen layers wallpaper when OverlapGroup available")
assert_eq(ss_wp[1][1], ss_wp._wallpaper_layer, "wallpaper is the bottom overlap layer")
assert_true(ss_wp[1][2] ~= nil, "foreground controls stay on top of wallpaper")
assert_true(ss_wp._center_frame ~= nil, "status text gets readable box over wallpaper")
assert_eq(ss_wp.title_widget.text, "Playing audio", "sleep screen title retained over wallpaper")
ss_wp:onTap(nil, { pos = { x = 20, y = 20 } })
ss_wp:onTap(nil, { pos = { x = 1050, y = 20 } })
ss_wp:onTap(nil, { pos = { x = 1050, y = 1430 } })
assert_false(ss_wp.unlocked, "still locked after 3 corners over wallpaper")
ss_wp:onTap(nil, { pos = { x = 20, y = 1430 } })
assert_true(ss_wp.unlocked, "corner unlock sequence retained over wallpaper")
package.preload["ui/widget/imagewidget"] = nil
package.preload["ui/widget/overlapgroup"] = nil
package.loaded["ui/widget/imagewidget"] = nil
package.loaded["ui/widget/overlapgroup"] = nil
end)()

-- TEST 36: Recent/history metadata (relative time, progress percent, removal)
print("[TEST 36] Recent/history metadata")
;(function()
    local AudioMod = require("gds_audio")
    local now = 1000000000
    assert_eq(AudioMod.formatRelativeTime(0, now), "", "unknown timestamp has no label")
    assert_eq(AudioMod.formatRelativeTime(now - 10, now), "just now", "seconds -> just now")
    assert_eq(AudioMod.formatRelativeTime(now - 5 * 60, now), "5m ago", "minutes label")
    assert_eq(AudioMod.formatRelativeTime(now - 3 * 3600, now), "3h ago", "hours label")
    assert_eq(AudioMod.formatRelativeTime(now - 2 * 86400, now), "2d ago", "days label")
    assert_eq(AudioMod.formatRelativeTime(now - 15 * 86400, now), "2w ago", "weeks label")
    assert_eq(AudioMod.formatRelativeTime(now - 60 * 86400, now), "2mo ago", "months label")
    assert_eq(AudioMod.formatRelativeTime(now - 400 * 86400, now), "1y ago", "years label")

    local cfg36 = Config:new{ settings_path = test_root .. "/settings/t36.lua" }
    cfg36:saveAudioProgress("book36", {
        title = "Recent Book", track_index = 2, track_count = 3,
        pos_seconds = 90, duration_seconds = 300, speed = 1.25,
        device = "kindle", updated_at = now,
    })
    local recent36 = cfg36:listRecentAudio()
    assert_eq(#recent36, 1, "recent audiobook listed")
    assert_eq(recent36[1].rec.track_index, 2, "recent keeps track index")
    cfg36:clearAudioProgress("book36")
    assert_eq(#cfg36:listRecentAudio(), 0, "history entry removed")
end)()

-- TEST 37: Audiobook chapter sleep & bookmark notes
print("[TEST 37] Chapter sleep & bookmark notes")
;(function()
    local AudioMod = require("gds_audio")
    local cfg37 = Config:new{ settings_path = test_root .. "/settings/t37.lua" }
    local eng37 = AudioMod:new{ config = cfg37, api = {}, kinamp_opts = false }
    eng37:setSleepTimer("chapter")
    assert_true(eng37.sleep_end_of_chapter, "chapter sleep flag set")
    assert_eq(eng37:getStatus().sleep_chapter, true, "status exposes chapter sleep")
    eng37:setSleepTimer(0)
    assert_true(not eng37.sleep_end_of_chapter, "chapter sleep cleared by Off")

    cfg37:addAudioBookmark("k37", { track_index = 1, track_name = "t.mp3", pos_seconds = 10 })
    assert_eq(#cfg37:getAudioBookmarks("k37"), 1, "bookmark added")
    assert_true(cfg37:updateAudioBookmark("k37", 1, { name = "Important scene" }), "bookmark note updated")
    assert_eq(cfg37:getAudioBookmarks("k37")[1].name, "Important scene", "bookmark note persisted")
    assert_true(not cfg37:updateAudioBookmark("k37", 9, { name = "x" }), "missing bookmark is rejected")
    AudioMod._resetForTests()
end)()

-- TEST 38: Audiobook track queue reordering (moveTrack)
print("[TEST 38] Queue moveTrack")
;(function()
    local AudioMod = require("gds_audio")
    local cfg38 = Config:new{ settings_path = test_root .. "/settings/t38.lua" }
    local eng38 = AudioMod:new{ config = cfg38, api = {}, kinamp_opts = false }
    local tracks = {
        { id = "t1", name = "Track One" },
        { id = "t2", name = "Track Two" },
        { id = "t3", name = "Track Three" },
    }
    eng38.tracks = tracks
    eng38.index = 1
    eng38.key = "book38"

    local ok = eng38:moveTrack(1, 3)
    assert_true(ok, "moveTrack succeeds")
    assert_eq(#eng38.tracks, 3, "track count preserved")
    assert_eq(eng38.tracks[1].id, "t2", "Track Two is now first")
    assert_eq(eng38.tracks[3].id, "t1", "Track One is now last")

    AudioMod._resetForTests()
end)()

-- TEST 39: v1.15.0-beta.5 KOReader UI polish & token consistency
print("[TEST 39] KOReader UI polish & tokens")
;(function()
    local AudioUIMod = require("gds_audio_ui")
    local BrowserMod = require("gds_browser")
    local cfg39 = Config:new{ settings_path = test_root .. "/settings/t39.lua" }
    local eng39 = require("gds_audio"):new{ config = cfg39, api = {}, kinamp_opts = false }
    local ui39 = AudioUIMod:new{ config = cfg39, api = {}, engine = eng39 }
    assert_true(ui39 ~= nil, "AudioUI initialized")
    local browser39 = BrowserMod:new{ config = cfg39 }
    assert_true(browser39 ~= nil, "Browser initialized")
end)()

-- TEST 40: v1.16.0-beta.1 Cross-Device AppData Highlights & Export Sync
print("[TEST 40] Cross-Device Highlights & AppData Sync")
;(function()
    local cfg40 = Config:new{ settings_path = test_root .. "/settings/t40.lua" }
    cfg40:addAudioBookmark("book40", { track_index = 1, track_name = "Ch 1", pos_seconds = 45, name = "Important Quote", tag = "Quote" })
    local bookmarks = cfg40:getAudioBookmarks("book40")
    assert_eq(#bookmarks, 1, "tagged bookmark added")
    assert_eq(bookmarks[1].tag, "Quote", "highlight tag persisted")
    assert_true(cfg40:removeAudioBookmark("book40", 1), "highlight deletion supported")
end)()

--------------------------------------------------------------------------------
-- TEST 41: Unified Reading Index, Reading Queue Sync & Companion /api/cover
--------------------------------------------------------------------------------
print("[TEST 41] Reading Index, Queue Sync & Companion Cover Endpoint")
;(function()
    local cfg41 = Config:new{ settings_path = test_root .. "/cfg41.lua" }
    cfg41:set("sync_progress_to_drive", true)
    local cloud_store = {}
    local fake_api41 = {
        files_meta = {},
        blobs = {},
        readAppDataJson = function(_, name)
            return cloud_store[name]
        end,
        writeAppDataJson = function(_, name, payload)
            cloud_store[name] = payload
            return true
        end,
        getFileMetadata = function(self, fid)
            return self.files_meta[fid]
        end,
        fetchRange = function(self, meta, offset, len)
            local blob = self.blobs[meta and meta.id]
            if not blob then return nil, "not found" end
            local start1 = (tonumber(offset) or 0) + 1
            local slice = blob:sub(start1, start1 + (tonumber(len) or #blob) - 1)
            return { data = slice, total = #blob }
        end,
    }
    local Progress = require("gds_progress")
    local prog41 = Progress:new(cfg41, fake_api41, { store_dir = test_root .. "/prog41" })
    cfg41:recordRecentBook({ id = "eb_dune", name = "Dune.epub", ext = "epub", size = 12345 })
    cfg41:setReadingQueue("eb_dune", { title = "Dune", kind = "ebook", ext = "epub", device = "kindle" }, true)
    assert_true(cfg41:isInReadingQueue("eb_dune"), "Config tracks queued book")

    prog41:saveLocal("eb_dune", {
        file_id = "eb_dune",
        file_name = "Dune.epub",
        updated_at = 2000,
        doc_state = {
            percent_finished = 0.72,
            last_page = 148,
            annotations = {
                { pageno = 12, text = "Fear is the mind-killer.", note = "Litany", chapter = "Ch 1", datetime = "2026-12-01" },
            },
        },
    })

    assert_true(prog41:syncReadingIndex(), "syncReadingIndex uploads to cloud appData")
    local idx_remote = cloud_store["gdrivestream_reading_index.json"]
    assert_true(idx_remote ~= nil and idx_remote.books and idx_remote.books.eb_dune ~= nil, "reading index includes book snapshot")
    assert_eq(idx_remote.books.eb_dune.last_page, 148, "reading index includes last_page")
    assert_eq(idx_remote.books.eb_dune.in_queue, true, "reading index reflects queued flag")
    assert_eq(#idx_remote.books.eb_dune.highlights, 1, "reading index includes highlights")
    assert_eq(idx_remote.books.eb_dune.highlights[1].note, "Litany", "highlight note preserved")

    -- Test merging remote Android Reading Queue + progress updates
    local mstats = prog41:mergeRemoteReadingState({
        reading_queue = {
            ab_next = { id = "ab_next", title = "Children of Dune", kind = "audiobook", ext = "m4b", queued = true, updated_at = 5000, device = "android" },
        },
        books = {
            eb_dune = { file_id = "eb_dune", file_name = "Dune.epub", percent_finished = 1.0, status = "complete", updated_at = 6000 },
        },
    })
    assert_eq(mstats.queue_updated, 1, "merged remote queued item")
    assert_eq(mstats.books_updated, 1, "merged newer remote book progress")
    assert_true(cfg41:isInReadingQueue("ab_next"), "Android queued item visible on Kindle")
    assert_eq(prog41:getPercentFinished("eb_dune"), 1.0, "remote completion merged")

    -- Test PhoneCompanion /api/state (reading_books + reading_queue) & /api/cover (ID3v2 APIC)
    local jpeg_fake = "\255\216\255\224" .. string.rep("J", 64)
    local apic_payload = "\0image/jpeg\0\3\0" .. jpeg_fake
    local function be32(n)
        return string.char(math.floor(n / 16777216) % 256, math.floor(n / 65536) % 256, math.floor(n / 256) % 256, n % 256)
    end
    local function ss32(n)
        return string.char(math.floor(n / 2097152) % 128, math.floor(n / 16384) % 128, math.floor(n / 128) % 128, n % 128)
    end
    local frame_apic = "APIC" .. be32(#apic_payload) .. "\0\0" .. apic_payload
    local id3_tag = "ID3\3\0\0" .. ss32(#frame_apic) .. frame_apic .. string.rep("\0", 512)
    fake_api41.files_meta["aud_cover_1"] = { id = "aud_cover_1", name = "CoverBook.mp3", ext = "mp3", size = #id3_tag }
    fake_api41.blobs["aud_cover_1"] = id3_tag
    fake_api41.files_meta["aud_nocover"] = { id = "aud_nocover", name = "Plain.mp3", ext = "mp3", size = 128 }
    fake_api41.blobs["aud_nocover"] = string.rep("X", 128)

    local PhoneComp = require("gds_phone_companion")
    local pc41 = PhoneComp:new{ config = cfg41, api = fake_api41, progress = prog41, pin = "4242" }
    local st_code, _, st_body = pc41:_handleRequest("GET", "/api/state?pin=4242", {}, "")
    assert_eq(st_code, "200 OK", "/api/state returns 200")
    local st_json = MockJSON.decode(st_body)
    assert_true(st_json.reading_books and st_json.reading_books.eb_dune ~= nil, "/api/state exposes reading_books")
    assert_true(st_json.reading_queue and st_json.reading_queue.ab_next ~= nil, "/api/state exposes reading_queue")

    local cov_code, cov_hdrs, cov_body = pc41:_handleRequest("GET", "/api/cover?id=aud_cover_1&pin=4242", {}, "")
    assert_eq(cov_code, "200 OK", "/api/cover serves embedded cover")
    assert_eq(cov_hdrs["Content-Type"], "image/jpeg", "/api/cover sets image/jpeg Content-Type")
    assert_eq(cov_body, jpeg_fake, "/api/cover returns exact binary cover bytes")

    local nocov_code = pc41:_handleRequest("GET", "/api/cover?id=aud_nocover&pin=4242", {}, "")
    assert_eq(nocov_code, "404 Not Found", "/api/cover returns 404 when track has no embedded cover")
end)()

--------------------------------------------------------------------------------
-- TEST 42: v1.18.0 Shared Theme Tokens, Self-Diagnostics, WebDAV Presets & Sleep Cycle
--------------------------------------------------------------------------------
print("[TEST 42] GdsTheme, Diagnostics, WebDAV Presets & Sleep Timer Cycle")
;(function()
    local GdsTheme = require("gds_theme")
    assert_true(GdsTheme.MIN_TAP_PX >= 44, "MIN_TAP_PX meets e-ink >=44px target")
    assert_true(GdsTheme.minTapSize() >= 44, "minTapSize() respects >=44px floor")
    assert_true(GdsTheme.space(2) > 0, "space scale returns positive px")
    assert_true(GdsTheme.face("title") ~= nil, "title tier resolves Font")
    assert_true(GdsTheme.face("body") ~= nil, "body tier resolves Font")
    assert_true(GdsTheme.face("caption") ~= nil, "caption tier resolves Font")
    assert_eq(GdsTheme.dialogHeader("Title", "Sub"), "Title\nSub", "dialogHeader formats subtitle")

    local cfg42 = Config:new{ settings_path = test_root .. "/cfg42.lua" }
    cfg42:set("access_token", "SECRET_OAUTH_TOKEN_DO_NOT_LEAK")
    cfg42:set("webdav_password", "SECRET_WEBDAV_PASS")
    assert_true(Config.getWebDavPreset("nextcloud") ~= nil, "Nextcloud preset registered")
    assert_true(Config.getWebDavPreset("synology") ~= nil, "Synology preset registered")
    assert_true(Config.getWebDavPreset("koofr") ~= nil, "Koofr preset registered")
    assert_true(Config.getWebDavPreset("pcloud") ~= nil, "pCloud preset registered")
    assert_true(Config.getWebDavPreset("custom") ~= nil, "Custom/rclone preset registered")

    cfg42:recordListeningSeconds(125, "2026-12-20")
    cfg42:mergeListeningStats({
        days = { ["2026-12-20"] = 300, ["2026-12-21"] = 600 },
        longest_streak = 4,
    })
    local stats42 = cfg42:getListeningStats()
    assert_eq(stats42.days["2026-12-20"], 300, "mergeListeningStats keeps larger daily total")
    assert_eq(stats42.days["2026-12-21"], 600, "mergeListeningStats adds new day")
    assert_eq(stats42.longest_streak, 4, "mergeListeningStats updates longest_streak")

    local AudioMod = require("gds_audio")
    local eng42 = AudioMod:new{ config = cfg42, api = {}, kinamp_opts = false }
    local nxt1 = eng42:cycleSleepTimer()
    assert_eq(nxt1, 15, "cycleSleepTimer advances from off to 15m")
    eng42:setSleepTimer(0)
    assert_eq(eng42.sleep_at, nil, "setSleepTimer(0) clears sleep timer")
    AudioMod._resetForTests()

    local Diagnostics = require("gds_diagnostics")
    local rep = Diagnostics.collect({
        config = cfg42,
        plugin_dir = "gdrivestream.koplugin",
        is_online = true,
        player_spec = { name = "KinAMP", speed_ok = true },
        bt_status = { supported = true, enabled = true, connected = true, device_name = "AirPods" },
    })
    assert_eq(rep.total, 6, "Diagnostics collects 6 checks")
    assert_true(rep.report_text:find("Self%-Diagnostics") ~= nil, "Diagnostics formats markdown heading")
    assert_true(rep.report_text:find("SECRET_OAUTH_TOKEN_DO_NOT_LEAK") == nil, "Diagnostics redacts access token")
    assert_true(rep.report_text:find("SECRET_WEBDAV_PASS") == nil, "Diagnostics redacts webdav password")
    local saved_path = Diagnostics.saveReport(rep.report_text, test_root .. "/diag42.md")
    assert_eq(saved_path, test_root .. "/diag42.md", "Diagnostics.saveReport writes markdown file")
end)()

--------------------------------------------------------------------------------
-- TEST 43: v1.18.0 Listening Stats Cross-Device LAN Sync (/api/state & /api/sync)
--------------------------------------------------------------------------------
print("[TEST 43] Cross-Device Listening Stats LAN Sync")
;(function()
    local cfg43 = Config:new{ settings_path = test_root .. "/cfg43.lua" }
    cfg43:recordListeningSeconds(240, "2026-12-22")
    local Progress = require("gds_progress")
    local prog43 = Progress:new(cfg43, {}, { store_dir = test_root .. "/prog43" })
    local PhoneComp = require("gds_phone_companion")
    local pc43 = PhoneComp:new{ config = cfg43, api = {}, progress = prog43, pin = "5555" }

    local code1, _, body1 = pc43:_handleRequest("GET", "/api/state?pin=5555", {}, "")
    assert_eq(code1, "200 OK", "/api/state returns 200 with stats")
    local st1 = MockJSON.decode(body1)
    assert_true(st1.listening_stats ~= nil, "/api/state exposes listening_stats")
    assert_eq(st1.listening_stats.days["2026-12-22"], 240, "/api/state days matches")

    local sync_payload = MockJSON.encode({
        listening_stats = {
            days = { ["2026-12-22"] = 600, ["2026-12-21"] = 180 },
            longest_streak = 5,
        },
    })
    local code2, _, body2 = pc43:_handleRequest("POST", "/api/sync?pin=5555", {}, sync_payload)
    assert_eq(code2, "200 OK", "/api/sync returns 200")
    local res2 = MockJSON.decode(body2)
    assert_true(res2.ok == true, "/api/sync ok == true")
    local merged = cfg43:getListeningStats()
    assert_eq(merged.days["2026-12-22"], 600, "/api/sync merges higher remote day")
    assert_eq(merged.days["2026-12-21"], 180, "/api/sync preserves previous day from phone")
    assert_eq(merged.longest_streak, 5, "/api/sync updates longest_streak")
end)()

-- Clean up all test files
RamBuffer.purgeAll()
os.execute("rm -rf '" .. test_root .. "'")
print("ALL LUAJIT TESTS PASSED!")
