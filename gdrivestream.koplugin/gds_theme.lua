-- Shared e-ink grayscale design tokens and typography ramp for KOReader UI.
-- Single source of truth mirroring DESIGN.md section 2 & 3.3.

local Blitbuffer = require("ffi/blitbuffer")
local Device = require("device")
local Font = require("ui/font")
local Screen = Device.screen

local GdsTheme = {}

-- 4 dp baseline spacing grid (DESIGN.md 2.1)
GdsTheme.SPACE = {
    [1] = 4,
    [2] = 8,
    [3] = 12,
    [4] = 16,
    [5] = 24,
    [6] = 32,
    [7] = 48,
}

-- Touch target floor (DESIGN.md 3.3)
GdsTheme.MIN_TAP_PX = 44

-- Grayscale e-ink color roles (never rely on color-coded cues on e-ink)
GdsTheme.COLOR = {
    BLACK = Blitbuffer.COLOR_BLACK,
    WHITE = Blitbuffer.COLOR_WHITE,
    DARK_GRAY = Blitbuffer.COLOR_DARK_GRAY or Blitbuffer.COLOR_BLACK,
    GRAY = Blitbuffer.COLOR_GRAY or Blitbuffer.COLOR_BLACK,
    LIGHT_GRAY = Blitbuffer.COLOR_LIGHT_GRAY or Blitbuffer.COLOR_WHITE,
}

-- Three-tier grayscale type ramp (DESIGN.md 3.3: max 3 type sizes per dialog,
-- never smaller than smallinfofont).
GdsTheme.TYPE_TIERS = {
    title = { face = "tfont", size = 22 },
    display = { face = "tfont", size = 30 },
    corner = { face = "cfont", size = 22 },
    body = { face = "smallinfofont", size = 18 },
    caption = { face = "smallinfofont", size = 15 },
}

function GdsTheme.scale(px, screen_override)
    local scr = screen_override or Screen
    if scr and scr.scaleBySize then
        local ok, val = pcall(function() return scr:scaleBySize(px) end)
        if ok and type(val) == "number" and val > 0 then
            return val
        end
    end
    return px
end

function GdsTheme.space(level, screen_override)
    local base = GdsTheme.SPACE[level] or tonumber(level) or 8
    return math.max(2, math.floor(GdsTheme.scale(base, screen_override)))
end

function GdsTheme.minTapSize(screen_override)
    return math.max(44, math.floor(GdsTheme.scale(GdsTheme.MIN_TAP_PX, screen_override)))
end

function GdsTheme.face(tier_or_name, size_override)
    local spec = GdsTheme.TYPE_TIERS[tier_or_name]
    local fname = spec and spec.face or tostring(tier_or_name or "smallinfofont")
    local fsize = tonumber(size_override) or (spec and spec.size) or 18
    return Font:getFace(fname, fsize)
end

function GdsTheme.dialogHeader(title, subtitle)
    local t = tostring(title or "")
    local sub = tostring(subtitle or "")
    if sub == "" then
        return t
    end
    return t .. "\n" .. sub
end

return GdsTheme
