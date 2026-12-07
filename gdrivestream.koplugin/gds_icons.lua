-- Material Design icon helpers for the KOReader plugin.
--
-- Icons are vendored from https://github.com/google/material-design-icons
-- (Apache License 2.0) under `icons/material/*.svg`. KOReader's ImageWidget
-- renders SVG through NanoSVG/MuPDF on-device, so the same asset works on
-- Kindle, Kobo and desktop. Always provide a text fallback: if an icon file is
-- missing or SVG rendering is unavailable, the caller still shows something.

local Blitbuffer = require("ffi/blitbuffer")
local Font = require("ui/font")
local logger = require("logger")

local Icons = {}

Icons.ICON_SUBDIR = "icons/material"
Icons.DEFAULT_SIZE = 28

local _plugin_dir = nil
local _exists_cache = {}

local function dirname(path)
    return (path or ""):match("^(.*)[/\\][^/\\]+$")
end

local function currentDir()
    if _plugin_dir and _plugin_dir ~= "" then
        return _plugin_dir
    end
    local src = (debug.getinfo(1, "S").source or ""):gsub("^@", ""):gsub("\\", "/")
    _plugin_dir = dirname(src) or ""
    return _plugin_dir
end

--- Override the plugin directory (useful when the plugin is loaded from a zip).
function Icons.setPluginDir(dir)
    if type(dir) == "string" and dir ~= "" then
        _plugin_dir = dir:gsub("\\", "/"):gsub("/+$", "")
        _exists_cache = {}
    end
end

function Icons.getDir()
    return currentDir()
end

function Icons.getPath(name)
    if type(name) ~= "string" or name == "" then
        return nil
    end
    -- Guard against path traversal from dynamic names.
    if name:find("[/\\]") or name:find("%.%.") then
        return nil
    end
    return currentDir() .. "/" .. Icons.ICON_SUBDIR .. "/" .. name .. ".svg"
end

function Icons.exists(name)
    if _exists_cache[name] ~= nil then
        return _exists_cache[name]
    end
    local path = Icons.getPath(name)
    local ok = false
    if path then
        local fh = io.open(path, "rb")
        if fh then
            ok = true
            fh:close()
        end
    end
    _exists_cache[name] = ok
    return ok
end

local function makeImageWidget(path, size, opts)
    local ok_img, ImageWidget = pcall(require, "ui/widget/imagewidget")
    if not ok_img or not ImageWidget then
        return nil
    end
    local ok, widget = pcall(function()
        return ImageWidget:new{
            file = path,
            width = size,
            height = size,
            scale_factor = 0,
            alpha = opts.alpha ~= false,
            file_do_cache = true,
        }
    end)
    if ok and widget then
        -- ImageWidget logs (rather than throws) when an SVG fails to render; in
        -- that case its backing bitmap is nil and we should use the text fallback.
        if widget._bb == nil and widget.bb == nil and widget.image == nil then
            return nil
        end
        return widget
    end
    return nil
end

local function makeTextFallback(text, size, opts)
    if text == nil or text == "" then
        return nil
    end
    local ok_tw, TextWidget = pcall(require, "ui/widget/textwidget")
    if not ok_tw or not TextWidget then
        return nil
    end
    local face_name = opts.fallback_face or "smallinfofont"
    local face_size = opts.fallback_size or math.max(14, math.floor(size * 0.7))
    local ok, widget = pcall(function()
        return TextWidget:new{
            text = tostring(text),
            face = Font:getFace(face_name, face_size),
            fgcolor = opts.fgcolor or Blitbuffer.COLOR_BLACK,
        }
    end)
    if ok then
        return widget
    end
    return nil
end

--- Build an icon widget.
-- @param name string  icon basename, e.g. "headphones"
-- @param size number  square size in screen pixels
-- @param opts table   { fallback = "text", fgcolor = ..., alpha = bool }
-- @return widget or nil
function Icons.make(name, size, opts)
    opts = opts or {}
    size = math.max(8, math.floor(tonumber(size) or Icons.DEFAULT_SIZE))
    if Icons.exists(name) then
        local widget = makeImageWidget(Icons.getPath(name), size, opts)
        if widget then
            return widget
        end
        logger.dbg("GDriveStream: falling back to text for icon", name)
    end
    return makeTextFallback(opts.fallback, size, opts)
end

--- Build an icon wrapped in a fixed-size CenteredContainer so layout is stable
--- whether the icon or its fallback is shown.
function Icons.makeBoxed(name, size, opts)
    local widget = Icons.make(name, size, opts)
    if not widget then
        return nil
    end
    local ok_geom, Geom = pcall(require, "ui/geometry")
    local ok_cc, CenterContainer = pcall(require, "ui/widget/container/centercontainer")
    if not (ok_geom and ok_cc) then
        return widget
    end
    local ok, box = pcall(function()
        return CenterContainer:new{
            dimen = Geom:new{ w = size, h = size },
            [1] = widget,
        }
    end)
    return ok and box or widget
end

return Icons
