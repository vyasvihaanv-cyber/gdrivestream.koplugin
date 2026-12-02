-- Self-updater for Google Drive Stream (gdrivestream.koplugin).
-- Checks GitHub Releases (with raw _meta.lua fallback on main), downloads the
-- release ZIP using IPv4-safe HTTPS via DriveAPI:_performHttp, validates package
-- integrity, preserves any auth JSON inside the plugin folder, and performs an
-- atomic staging-and-swap update with rollback.

local lfs = require("libs/libkoreader-lfs")
local logger = require("logger")

local ok_json, json = pcall(require, "rapidjson")
if not ok_json then
    ok_json, json = pcall(require, "json")
end

local Config = require("gds_config")
local DriveAPI = require("gds_api")

local Updater = {}

Updater.REPO_OWNER = "vyasvihaanv-cyber"
Updater.REPO_NAME = "gdrivestream.koplugin"
Updater.LATEST_RELEASE_API = "https://api.github.com/repos/vyasvihaanv-cyber/gdrivestream.koplugin/releases/latest"
Updater.RAW_META_URL = "https://raw.githubusercontent.com/vyasvihaanv-cyber/gdrivestream.koplugin/main/gdrivestream.koplugin/_meta.lua"
Updater.RAW_ZIP_TEMPLATE = "https://raw.githubusercontent.com/vyasvihaanv-cyber/gdrivestream.koplugin/%s/dist/gdrivestream.koplugin.zip"
Updater.GITHUB_ZIP_TEMPLATE = "https://github.com/vyasvihaanv-cyber/gdrivestream.koplugin/raw/%s/dist/gdrivestream.koplugin.zip"
Updater.MAX_ZIP_BYTES = 16 * 1024 * 1024

local PRESERVED_FILES = {
    "gdrivestream_auth.json",
    "gdrive_auth.json",
    "credentials.json",
}

local function shellQuote(s)
    return "'" .. tostring(s):gsub("'", "'\\''") .. "'"
end

local function dirExists(path)
    if not path or path == "" then
        return false
    end
    local attr = lfs.attributes(path)
    return attr ~= nil and attr.mode == "directory"
end

local function fileExists(path)
    if not path or path == "" then
        return false
    end
    local attr = lfs.attributes(path)
    return attr ~= nil and attr.mode == "file"
end

local function ensureDir(path)
    if dirExists(path) then
        return true
    end
    local built = path:sub(1, 1) == "/" and "/" or ""
    for part in path:gmatch("[^/]+") do
        built = (built == "/" or built == "") and (built .. part) or (built .. "/" .. part)
        if not dirExists(built) then
            local ok, err = lfs.mkdir(built)
            if not ok and not dirExists(built) then
                return false, err
            end
        end
    end
    return dirExists(path)
end

local function removeTree(path)
    if not path or path == "" or path == "/" then
        return false
    end
    local attr = lfs.attributes(path)
    if not attr then
        return true
    end
    if attr.mode ~= "directory" then
        return os.remove(path)
    end
    local ok_iter, iter, dir_obj = pcall(lfs.dir, path)
    if ok_iter and iter then
        for entry in iter, dir_obj do
            if entry ~= "." and entry ~= ".." then
                removeTree(path .. "/" .. entry)
            end
        end
    end
    return lfs.rmdir(path)
end

local function copyFile(src_path, dst_path)
    local in_fh, err_in = io.open(src_path, "rb")
    if not in_fh then
        return false, err_in or ("Cannot open source file: " .. tostring(src_path))
    end
    local out_fh, err_out = io.open(dst_path, "wb")
    if not out_fh then
        in_fh:close()
        return false, err_out or ("Cannot write destination file: " .. tostring(dst_path))
    end
    while true do
        local chunk = in_fh:read(32768)
        if not chunk or #chunk == 0 then
            break
        end
        local ok_w, werr = out_fh:write(chunk)
        if not ok_w then
            in_fh:close()
            out_fh:close()
            return false, werr or "Write error"
        end
    end
    in_fh:close()
    out_fh:close()
    return true
end

local function copyTree(src_dir, dst_dir)
    local ok_dir, derr = ensureDir(dst_dir)
    if not ok_dir then
        return false, derr or ("Cannot create dir: " .. tostring(dst_dir))
    end
    local count = 0
    for entry in lfs.dir(src_dir) do
        if entry ~= "." and entry ~= ".." then
            local src_item = src_dir .. "/" .. entry
            local dst_item = dst_dir .. "/" .. entry
            local mode = lfs.attributes(src_item, "mode")
            if mode == "directory" then
                local sub_ok, sub_err = copyTree(src_item, dst_item)
                if not sub_ok then
                    return false, sub_err
                end
                count = count + (tonumber(sub_err) or 0)
            elseif mode == "file" then
                local fok, ferr = copyFile(src_item, dst_item)
                if not fok then
                    return false, ferr
                end
                count = count + 1
            end
        end
    end
    return true, count
end

local function extractHost(url)
    return (tostring(url or ""):match("^https?://([^/:]+)") or ""):lower()
end

local function getHeaderCaseInsensitive(headers, name)
    if type(headers) ~= "table" then
        return nil
    end
    local target = tostring(name):lower()
    for k, v in pairs(headers) do
        if tostring(k):lower() == target then
            return v
        end
    end
    return nil
end

local function resolveRedirectUrl(base_url, location)
    local loc = Config.trim(location or "")
    if loc == "" then
        return nil
    end
    if loc:match("^https?://") then
        return loc
    end
    local scheme_host = base_url:match("^(https?://[^/]+)")
    if not scheme_host then
        return nil
    end
    if loc:sub(1, 1) == "/" then
        return scheme_host .. loc
    end
    local base_dir = base_url:match("^(https?://.*/)")
    return (base_dir or (scheme_host .. "/")) .. loc
end

function Updater.isTrustedHost(host)
    local h = tostring(host or ""):lower()
    if h == "" then
        return false
    end
    return h == "api.github.com"
        or h == "github.com"
        or h == "raw.githubusercontent.com"
        or h == "objects.githubusercontent.com"
        or h == "release-assets.githubusercontent.com"
        or h == "codeload.github.com"
        or h == "127.0.0.1"
        or h == "localhost"
end

function Updater.normalizeVersion(ver)
    local s = Config.trim(ver or "")
    s = s:gsub("^[vV]", "")
    return s
end

function Updater.parseVersion(ver)
    local norm = Updater.normalizeVersion(ver)
    local core = norm:match("^([0-9%.]+)") or norm
    local parts = {}
    for seg in core:gmatch("(%d+)") do
        table.insert(parts, tonumber(seg) or 0)
    end
    return parts
end

function Updater.compareVersions(a, b)
    local pa = Updater.parseVersion(a)
    local pb = Updater.parseVersion(b)
    local n = math.max(#pa, #pb)
    for i = 1, n do
        local va = pa[i] or 0
        local vb = pb[i] or 0
        if va < vb then
            return -1
        elseif va > vb then
            return 1
        end
    end
    return 0
end

function Updater.parseVersionFromMetaText(text)
    if type(text) ~= "string" or text == "" then
        return nil
    end
    local ver = text:match("version%s*=%s*[\"']([^\"']+)[\"']")
    local name = text:match("name%s*=%s*[\"']([^\"']+)[\"']")
    if not ver or Config.trim(ver) == "" then
        return nil, name
    end
    return Updater.normalizeVersion(ver), name
end

function Updater.truncateReleaseNotes(body, max_chars, max_lines)
    local text = Config.trim(body or ""):gsub("\r\n", "\n")
    if text == "" then
        return ""
    end
    local limit_c = max_chars or 360
    local limit_l = max_lines or 7
    local lines = {}
    for line in (text .. "\n"):gmatch("([^\n]*)\n") do
        if #lines >= limit_l then
            table.insert(lines, "…")
            break
        end
        table.insert(lines, line)
    end
    local joined = Config.trim(table.concat(lines, "\n"))
    if #joined > limit_c then
        joined = joined:sub(1, limit_c) .. "…"
    end
    return joined
end

function Updater:new(opts)
    opts = opts or {}
    local o = {
        config = opts.config,
        api = opts.api,
        http_request = opts.http_request,
        plugin_dir = (opts.plugin_dir or ""):gsub("/+$", ""),
        release_api_url = opts.release_api_url or Updater.LATEST_RELEASE_API,
        raw_meta_url = opts.raw_meta_url or Updater.RAW_META_URL,
        raw_zip_template = opts.raw_zip_template or Updater.RAW_ZIP_TEMPLATE,
        github_zip_template = opts.github_zip_template or Updater.GITHUB_ZIP_TEMPLATE,
        extract_fn = opts.extract_fn,
        temp_dir = opts.temp_dir,
    }
    if not o.api then
        o.api = DriveAPI:new(o.config, { http_request = o.http_request })
    elseif o.http_request and not o.api.http_request then
        o.api.http_request = o.http_request
    end
    setmetatable(o, self)
    self.__index = self
    return o
end

function Updater:getInstalledVersion()
    if self.plugin_dir ~= "" then
        local meta_path = self.plugin_dir .. "/_meta.lua"
        local fh = io.open(meta_path, "r")
        if fh then
            local raw = fh:read("*a")
            fh:close()
            local parsed = Updater.parseVersionFromMetaText(raw)
            if parsed and parsed ~= "" then
                return parsed
            end
        end
    end
    local ok_meta, meta = pcall(require, "_meta")
    if ok_meta and type(meta) == "table" and type(meta.version) == "string" then
        return Updater.normalizeVersion(meta.version)
    end
    return "0.0.0"
end

function Updater:_httpGetText(url, extra_headers)
    local cur = url
    for _hop = 1, 6 do
        local host = extractHost(cur)
        if not Updater.isTrustedHost(host) then
            return nil, "Blocked untrusted update host: " .. tostring(host)
        end
        local chunks = {}
        local headers = {
            ["User-Agent"] = "gdrivestream.koplugin/" .. self:getInstalledVersion(),
        }
        if type(extra_headers) == "table" then
            for k, v in pairs(extra_headers) do
                headers[k] = v
            end
        end
        local res, code, resp_headers = self.api:_performHttp({
            url = cur,
            method = "GET",
            headers = headers,
            keep_alive = false,
            sink = function(chunk)
                if chunk then
                    table.insert(chunks, chunk)
                end
                return 1
            end,
        })
        if not res then
            return nil, tostring(code or "Network error")
        end
        local num_code = tonumber(code) or 0
        if num_code == 301 or num_code == 302 or num_code == 303 or num_code == 307 or num_code == 308 then
            local loc = getHeaderCaseInsensitive(resp_headers, "location")
            local next_url = resolveRedirectUrl(cur, loc)
            if not next_url then
                return nil, "HTTP redirect missing Location header"
            end
            cur = next_url
        elseif num_code >= 200 and num_code < 300 then
            return table.concat(chunks), num_code, resp_headers
        else
            return nil, string.format("HTTP %d", num_code), num_code
        end
    end
    return nil, "Too many HTTP redirects"
end

function Updater:_downloadToFile(url, dest_path)
    local cur = url
    for _hop = 1, 6 do
        local host = extractHost(cur)
        if not Updater.isTrustedHost(host) then
            return false, "Blocked untrusted download host: " .. tostring(host)
        end
        local fh, ferr = io.open(dest_path, "wb")
        if not fh then
            return false, ferr or ("Cannot create file: " .. tostring(dest_path))
        end
        pcall(fh.setvbuf, fh, "full", 262144)
        local written = 0
        local overflow = false
        local write_err = nil
        local headers = {
            ["User-Agent"] = "gdrivestream.koplugin/" .. self:getInstalledVersion(),
        }
        local res, code, resp_headers = self.api:_performHttp({
            url = cur,
            method = "GET",
            headers = headers,
            stream = true,
            keep_alive = false,
            sink = function(chunk)
                if chunk and #chunk > 0 then
                    if written + #chunk > Updater.MAX_ZIP_BYTES then
                        overflow = true
                        return nil, "Update archive exceeds max allowed size"
                    end
                    local ok_w, werr = fh:write(chunk)
                    if not ok_w then
                        write_err = werr or "Disk write failed"
                        return nil, write_err
                    end
                    written = written + #chunk
                end
                return 1
            end,
        })
        fh:close()

        if overflow then
            os.remove(dest_path)
            return false, "Update archive exceeds size limit"
        end
        if write_err then
            os.remove(dest_path)
            return false, write_err
        end
        if not res then
            os.remove(dest_path)
            return false, tostring(code or "Download failed")
        end

        local num_code = tonumber(code) or 0
        if num_code == 301 or num_code == 302 or num_code == 303 or num_code == 307 or num_code == 308 then
            local loc = getHeaderCaseInsensitive(resp_headers, "location")
            local next_url = resolveRedirectUrl(cur, loc)
            if not next_url then
                os.remove(dest_path)
                return false, "Download redirect missing Location header"
            end
            cur = next_url
        elseif num_code == 200 or num_code == 206 then
            if written < 22 then
                os.remove(dest_path)
                return false, "Downloaded archive is empty or truncated"
            end
            local check_fh = io.open(dest_path, "rb")
            local magic = check_fh and check_fh:read(4) or ""
            if check_fh then
                check_fh:close()
            end
            if magic:sub(1, 2) ~= "PK" then
                os.remove(dest_path)
                return false, "Downloaded file is not a valid ZIP archive"
            end
            return true, written
        else
            os.remove(dest_path)
            return false, string.format("HTTP %d downloading update", num_code)
        end
    end
    os.remove(dest_path)
    return false, "Too many redirects while downloading update"
end

function Updater:_buildZipCandidates(ref, asset_url)
    local out = {}
    local seen = {}
    local function add(u)
        if type(u) == "string" and u ~= "" and not seen[u] then
            seen[u] = true
            table.insert(out, u)
        end
    end
    add(string.format(self.raw_zip_template, ref))
    add(string.format(self.github_zip_template, ref))
    add(asset_url)
    return out
end

--- Check GitHub Releases (with raw main/_meta.lua fallback) for a newer plugin version.
function Updater:checkForUpdate()
    local current_ver = self:getInstalledVersion()

    -- 1. Primary: GitHub Releases latest API
    local body, api_err = self:_httpGetText(self.release_api_url, {
        ["Accept"] = "application/vnd.github+json",
    })
    if body and json and json.decode then
        local ok_dec, data = pcall(json.decode, body)
        if ok_dec and type(data) == "table" and type(data.tag_name) == "string" and data.tag_name ~= "" then
            local tag = Config.trim(data.tag_name)
            local latest_ver = Updater.normalizeVersion(tag)
            local asset_url = nil
            if type(data.assets) == "table" then
                for _, asset in ipairs(data.assets) do
                    if type(asset) == "table" and type(asset.browser_download_url) == "string" then
                        if asset.name == "gdrivestream.koplugin.zip" or asset.name:match("%.zip$") then
                            asset_url = asset.browser_download_url
                            if asset.name == "gdrivestream.koplugin.zip" then
                                break
                            end
                        end
                    end
                end
            end
            local candidates = self:_buildZipCandidates(tag, asset_url)
            return {
                current_version = current_ver,
                latest_version = latest_ver,
                tag = tag,
                has_update = Updater.compareVersions(latest_ver, current_ver) > 0,
                download_url = candidates[1],
                fallback_urls = candidates,
                release_name = Config.trim(data.name or tag),
                release_notes = Updater.truncateReleaseNotes(data.body),
                source = "github_release",
            }
        end
    end

    -- 2. Fallback: raw _meta.lua on main (avoids GitHub API rate limits)
    local meta_body, meta_err = self:_httpGetText(self.raw_meta_url)
    if meta_body then
        local latest_ver = Updater.parseVersionFromMetaText(meta_body)
        if latest_ver and latest_ver ~= "" then
            local candidates = self:_buildZipCandidates("main")
            return {
                current_version = current_ver,
                latest_version = latest_ver,
                tag = "main",
                has_update = Updater.compareVersions(latest_ver, current_ver) > 0,
                download_url = candidates[1],
                fallback_urls = candidates,
                release_name = "v" .. latest_ver,
                release_notes = "",
                source = "main_meta",
            }
        end
    end

    return nil, api_err or meta_err or "Failed to check GitHub for updates"
end

function Updater:_extractWithUnzip(zip_path, stage_dir)
    local ok_dir, derr = ensureDir(stage_dir)
    if not ok_dir then
        return false, derr or "Cannot create staging directory"
    end
    local cmd = string.format("unzip -o -q %s -d %s 2>/dev/null", shellQuote(zip_path), shellQuote(stage_dir))
    local res = os.execute(cmd)
    if res == 0 or res == true then
        return true
    end
    return false, "unzip command failed"
end

function Updater:_extractWithArchiver(zip_path, stage_dir)
    local ok_arch, Archiver = pcall(require, "ffi/archiver")
    if not ok_arch or type(Archiver) ~= "table" or not Archiver.Reader then
        return false, "ffi/archiver unavailable"
    end
    local reader = Archiver.Reader:new()
    if not reader:open(zip_path) then
        return false, "Cannot open archive via Archiver"
    end
    local extracted = 0
    local ok_run, err_run = pcall(function()
        for entry in reader:iterate() do
            local rel = tostring(entry.path or ""):gsub("\\", "/"):gsub("^/+", "")
            if rel ~= "" and not rel:find("..", 1, true) then
                local dst = stage_dir .. "/" .. rel
                if entry.mode == "directory" then
                    ensureDir(dst)
                elseif entry.mode == "file" then
                    local parent = dst:match("^(.+)/[^/]+$")
                    if parent then
                        ensureDir(parent)
                    end
                    if reader.extractToFile then
                        reader:extractToFile(dst)
                    elseif reader.extract then
                        local content = reader:extract()
                        if content then
                            local fh = assert(io.open(dst, "wb"))
                            fh:write(content)
                            fh:close()
                        end
                    end
                    extracted = extracted + 1
                end
            end
        end
    end)
    pcall(function() reader:close() end)
    if not ok_run then
        return false, tostring(err_run)
    end
    if extracted == 0 then
        return false, "Archive contained no extractable files"
    end
    return true
end

function Updater:_extractZip(zip_path, stage_dir)
    if self.extract_fn then
        return self.extract_fn(zip_path, stage_dir)
    end
    local ok_u, err_u = self:_extractWithUnzip(zip_path, stage_dir)
    if ok_u then
        return true
    end
    local ok_a, err_a = self:_extractWithArchiver(zip_path, stage_dir)
    if ok_a then
        return true
    end
    return false, (err_u or "") .. "; " .. (err_a or "")
end

function Updater:_isValidPluginDir(dir)
    return dirExists(dir) and fileExists(dir .. "/_meta.lua") and fileExists(dir .. "/main.lua")
end

function Updater:_findExtractedPluginRoot(stage_dir)
    local candidates = {
        stage_dir .. "/gdrivestream.koplugin",
        stage_dir,
    }
    if dirExists(stage_dir) then
        for entry in lfs.dir(stage_dir) do
            if entry ~= "." and entry ~= ".." then
                local sub = stage_dir .. "/" .. entry
                if dirExists(sub) then
                    table.insert(candidates, sub .. "/gdrivestream.koplugin")
                    table.insert(candidates, sub)
                end
            end
        end
    end

    for _, dir in ipairs(candidates) do
        if self:_isValidPluginDir(dir) then
            local fh = io.open(dir .. "/_meta.lua", "r")
            local raw = fh and fh:read("*a") or ""
            if fh then
                fh:close()
            end
            local parsed_ver, parsed_name = Updater.parseVersionFromMetaText(raw)
            if parsed_name and parsed_name ~= "" and parsed_name ~= "gdrivestream" then
                return nil, "Unexpected plugin metadata name: " .. tostring(parsed_name)
            end
            return dir, parsed_ver
        end
    end
    return nil, "Extracted archive does not contain a valid gdrivestream.koplugin directory"
end

function Updater:_pickTempRoot()
    if self.temp_dir and self.temp_dir ~= "" then
        return self.temp_dir:gsub("/+$", "")
    end
    if dirExists("/tmp") then
        local probe = "/tmp/.gds_upd_probe_" .. tostring(os.time())
        local fh = io.open(probe, "wb")
        if fh then
            fh:close()
            os.remove(probe)
            return "/tmp"
        end
    end
    local parent = self.plugin_dir:match("^(.+)/[^/]+$")
    return parent or "/tmp"
end

--- Download, verify, and install an update atomically while preserving user auth files.
function Updater:installUpdate(update_info)
    if type(update_info) ~= "table" then
        return nil, "Missing update info"
    end
    if self.plugin_dir == "" or self.plugin_dir == "/" or not dirExists(self.plugin_dir) then
        return nil, "Invalid plugin install directory: " .. tostring(self.plugin_dir)
    end
    local parent_dir, dir_name = self.plugin_dir:match("^(.+)/([^/]+)$")
    if not parent_dir or not dir_name or dir_name == "" then
        return nil, "Cannot resolve plugin parent directory: " .. tostring(self.plugin_dir)
    end

    local urls = {}
    if type(update_info.fallback_urls) == "table" and #update_info.fallback_urls > 0 then
        for _, u in ipairs(update_info.fallback_urls) do
            table.insert(urls, u)
        end
    elseif type(update_info.download_url) == "string" and update_info.download_url ~= "" then
        table.insert(urls, update_info.download_url)
    end
    if #urls == 0 then
        return nil, "No download URL available for update"
    end

    local tmp_root = self:_pickTempRoot()
    local stamp = tostring(os.time()) .. "_" .. tostring(math.random(1000, 9999))
    local zip_path = tmp_root .. "/gdrivestream_update_" .. stamp .. ".zip"
    local stage_dir = tmp_root .. "/gdrivestream_stage_" .. stamp
    local new_dir = parent_dir .. "/." .. dir_name .. ".new"
    local bak_dir = parent_dir .. "/." .. dir_name .. ".bak"

    local function cleanup()
        os.remove(zip_path)
        removeTree(stage_dir)
        removeTree(new_dir)
    end

    local dl_ok, dl_err = false, "Download failed"
    for _, url in ipairs(urls) do
        dl_ok, dl_err = self:_downloadToFile(url, zip_path)
        if dl_ok then
            break
        end
    end
    if not dl_ok then
        cleanup()
        return nil, tostring(dl_err)
    end

    removeTree(stage_dir)
    local ext_ok, ext_err = self:_extractZip(zip_path, stage_dir)
    if not ext_ok then
        cleanup()
        return nil, "Failed to extract update ZIP: " .. tostring(ext_err)
    end

    local src_plugin_dir, extracted_ver = self:_findExtractedPluginRoot(stage_dir)
    if not src_plugin_dir then
        cleanup()
        return nil, tostring(extracted_ver)
    end

    -- Preserve any user credential JSON or installed built-in audio engine (bin/) inside plugin_dir
    for _, fname in ipairs(PRESERVED_FILES) do
        local cur_file = self.plugin_dir .. "/" .. fname
        local dst_file = src_plugin_dir .. "/" .. fname
        if fileExists(cur_file) and not fileExists(dst_file) then
            copyFile(cur_file, dst_file)
        end
    end
    local cur_bin = self.plugin_dir .. "/bin"
    local dst_bin = src_plugin_dir .. "/bin"
    if dirExists(cur_bin) and not dirExists(dst_bin) then
        copyTree(cur_bin, dst_bin)
    end

    -- Stage on same filesystem as plugin_dir for atomic swap
    removeTree(new_dir)
    local cp_ok, cp_count_or_err = copyTree(src_plugin_dir, new_dir)
    if not cp_ok then
        cleanup()
        return nil, "Failed staging update files: " .. tostring(cp_count_or_err)
    end

    removeTree(bak_dir)
    local swapped = false
    local renamed_old = os.rename(self.plugin_dir, bak_dir)
    if renamed_old then
        local renamed_new = os.rename(new_dir, self.plugin_dir)
        if renamed_new then
            swapped = true
        else
            -- Roll back immediately if swap fails
            os.rename(bak_dir, self.plugin_dir)
            cleanup()
            return nil, "Failed to move updated plugin directory into place (rolled back)"
        end
    else
        -- Fallback in-place overwrite if directory rename is blocked by an active handle
        local ow_ok, ow_err = copyTree(new_dir, self.plugin_dir)
        if not ow_ok then
            cleanup()
            return nil, "Failed writing update files: " .. tostring(ow_err)
        end
        swapped = true
    end

    if swapped then
        removeTree(bak_dir)
    end
    cleanup()

    local installed_ver = extracted_ver or self:getInstalledVersion()
    logger.info("GDriveStream: Self-updated plugin to version", installed_ver)
    return {
        ok = true,
        version = installed_ver,
        files_copied = tonumber(cp_count_or_err) or 0,
    }
end

return Updater
