-- Touch volume slider: tap or drag along the bar, fine-tune with -5/+5.
-- The volume is applied on tap / drag release (not on every pan event) so the
-- player backend is not hammered while the finger moves.

local Blitbuffer = require("ffi/blitbuffer")
local ButtonTable = require("ui/widget/buttontable")
local CenterContainer = require("ui/widget/container/centercontainer")
local Device = require("device")
local FrameContainer = require("ui/widget/container/framecontainer")
local Font = require("ui/font")
local Geom = require("ui/geometry")
local GestureRange = require("ui/gesturerange")
local InputContainer = require("ui/widget/container/inputcontainer")
local ProgressWidget = require("ui/widget/progresswidget")
local TextWidget = require("ui/widget/textwidget")
local UIManager = require("ui/uimanager")
local VerticalGroup = require("ui/widget/verticalgroup")
local VerticalSpan = require("ui/widget/verticalspan")
local _ = require("gettext")

local Screen = Device.screen

local function scale(n)
    if Screen and Screen.scaleBySize then
        local ok, v = pcall(function() return Screen:scaleBySize(n) end)
        if ok and type(v) == "number" then
            return v
        end
    end
    return n
end

local VolumeSlider = InputContainer:extend{
    name = "gdrivestream_volume_slider",
    title = "Volume",
    value = 100,       -- 0..100
    on_change = nil,   -- function(pct) applied on commit
}

local function clampPct(v)
    v = tonumber(v) or 0
    if v < 0 then return 0 end
    if v > 100 then return 100 end
    return math.floor(v + 0.5)
end

function VolumeSlider.pctFromX(x, bar_x, bar_w)
    if not bar_w or bar_w <= 0 then
        return nil
    end
    return clampPct(((x - bar_x) / bar_w) * 100)
end

function VolumeSlider:init()
    self.value = clampPct(self.value)
    local sw, sh = Screen:getWidth(), Screen:getHeight()
    local pad = scale(16)
    local inner_w = math.floor(sw * 0.8) - 2 * pad

    self.label = TextWidget:new{
        text = string.format("%s: %d%%", self.title, self.value),
        face = Font:getFace("tfont", 22),
    }
    self.bar = ProgressWidget:new{
        width = inner_w,
        height = scale(40),
        percentage = self.value / 100,
        margin_h = 0,
        margin_v = 0,
        radius = 0,
        bordersize = scale(2),
        bordercolor = Blitbuffer.COLOR_BLACK,
        bgcolor = Blitbuffer.COLOR_WHITE,
        fillcolor = Blitbuffer.COLOR_BLACK,
    }
    local function step(delta)
        return function()
            self:_setValue(self.value + delta, true)
        end
    end
    self.buttons = ButtonTable:new{
        width = inner_w,
        show_parent = self,
        buttons = {
            {
                { text = "-10", callback = step(-10) },
                { text = "-5", callback = step(-5) },
                { text = "+5", callback = step(5) },
                { text = "+10", callback = step(10) },
            },
            {
                { text = _("Mute"), callback = function() self:_setValue(0, true) end },
                { text = _("50%"), callback = function() self:_setValue(50, true) end },
                { text = _("Max"), callback = function() self:_setValue(100, true) end },
                { text = _("Close"), callback = function() self:onClose() end },
            },
        },
    }

    self.frame = FrameContainer:new{
        background = Blitbuffer.COLOR_WHITE,
        bordersize = scale(2),
        padding = pad,
        VerticalGroup:new{
            align = "center",
            self.label,
            VerticalSpan:new{ width = scale(14) },
            self.bar,
            VerticalSpan:new{ width = scale(14) },
            self.buttons,
        },
    }
    self[1] = CenterContainer:new{
        dimen = Geom:new{ w = sw, h = sh },
        self.frame,
    }
    self.dimen = Geom:new{ x = 0, y = 0, w = sw, h = sh }

    local full = Geom:new{ x = 0, y = 0, w = sw, h = sh }
    self.ges_events = {
        TapSlider = { GestureRange:new{ ges = "tap", range = full } },
        PanSlider = { GestureRange:new{ ges = "pan", range = full } },
        PanReleaseSlider = { GestureRange:new{ ges = "pan_release", range = full } },
    }
end

function VolumeSlider:_refresh()
    self.label:setText(string.format("%s: %d%%", self.title, self.value))
    self.bar:setPercentage(self.value / 100)
    UIManager:setDirty(self, function()
        return "ui", self.frame.dimen
    end)
end

function VolumeSlider:_commit()
    if self.on_change then
        pcall(self.on_change, self.value)
    end
end

function VolumeSlider:_setValue(pct, commit)
    self.value = clampPct(pct)
    self:_refresh()
    if commit then
        self:_commit()
    end
end

function VolumeSlider:_onBar(ges)
    local d = self.bar and self.bar.dimen
    if not d or not ges or not ges.pos then
        return false
    end
    -- Generous vertical slop so a thumb near the bar still counts.
    local slop = scale(24)
    if ges.pos.y < d.y - slop or ges.pos.y > d.y + d.h + slop then
        return false
    end
    local pct = VolumeSlider.pctFromX(ges.pos.x, d.x, d.w)
    if pct == nil then
        return false
    end
    self:_setValue(pct, false)
    return true
end

function VolumeSlider:onTapSlider(_arg, ges)
    if self:_onBar(ges) then
        self:_commit()
        return true
    end
    local fd = self.frame and self.frame.dimen
    if fd and ges and ges.pos and not ges.pos:intersectWith(fd) then
        return self:onClose()
    end
    return false
end

function VolumeSlider:onPanSlider(_arg, ges)
    self._panning = self:_onBar(ges) or self._panning
    return true
end

function VolumeSlider:onPanReleaseSlider(_arg, _ges)
    if self._panning then
        self._panning = false
        self:_commit()
    end
    return true
end

function VolumeSlider:onClose()
    UIManager:close(self)
    UIManager:setDirty("all", "ui")
    return true
end

return VolumeSlider
