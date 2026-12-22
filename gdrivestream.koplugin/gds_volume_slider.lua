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

local ok_theme, GdsTheme = pcall(require, "gds_theme")
if not ok_theme then GdsTheme = nil end

local Screen = Device.screen

local function scale(n)
    if GdsTheme and GdsTheme.scale then
        return GdsTheme.scale(n, Screen)
    end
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
    value = 100,       -- 0..max
    max_value = 100,
    min_value = 0,
    unit = "%",
    steps = { -10, -5, 5, 10 },
    extra_buttons = nil, -- optional second-row buttons; each callback(slider)
    format_fn = nil,     -- optional function(value) returning display string
    step_label_fn = nil, -- optional function(delta) returning button label
    on_change = nil,   -- function(pct) applied on commit
}

local function clampTo(v, lo, hi)
    v = tonumber(v) or lo
    if v < lo then return lo end
    if v > hi then return hi end
    return math.floor(v + 0.5)
end

--- Map an x coordinate on the bar to a value in [min_value, max_value].
function VolumeSlider.pctFromX(x, bar_x, bar_w, min_value, max_value)
    if not bar_w or bar_w <= 0 then
        return nil
    end
    min_value = min_value or 0
    max_value = max_value or 100
    local frac = (x - bar_x) / bar_w
    if frac < 0 then frac = 0 elseif frac > 1 then frac = 1 end
    return clampTo(min_value + frac * (max_value - min_value), min_value, max_value)
end

function VolumeSlider:_frac()
    local span = self.max_value - self.min_value
    if span <= 0 then return 0 end
    return (self.value - self.min_value) / span
end

function VolumeSlider:_labelText()
    if type(self.format_fn) == "function" then
        return string.format("%s: %s", self.title, tostring(self.format_fn(self.value)))
    end
    return string.format("%s: %d%s", self.title, self.value, self.unit or "")
end

function VolumeSlider:init()
    self.value = clampTo(self.value, self.min_value, self.max_value)
    local sw, sh = Screen:getWidth(), Screen:getHeight()
    local pad = GdsTheme and GdsTheme.space(4, Screen) or scale(16)
    local inner_w = math.floor(sw * 0.8) - 2 * pad

    self.label = TextWidget:new{
        text = self:_labelText(),
        face = GdsTheme and GdsTheme.face("title", 22) or Font:getFace("tfont", 22),
    }
    self.bar = ProgressWidget:new{
        width = inner_w,
        height = math.max(GdsTheme and GdsTheme.minTapSize(Screen) or 44, scale(40)),
        percentage = self:_frac(),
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
    local step_row = {}
    for _i, d in ipairs(self.steps) do
        local label
        if type(self.step_label_fn) == "function" then
            label = tostring(self.step_label_fn(d))
        else
            label = (d > 0 and "+" or "") .. tostring(d)
        end
        step_row[#step_row + 1] = {
            text = label,
            callback = step(d),
        }
    end
    local rows = { step_row }
    local row2 = {}
    if self.extra_buttons then
        for _i, b in ipairs(self.extra_buttons) do
            row2[#row2 + 1] = {
                text = b.text,
                callback = function() b.callback(self) end,
            }
        end
    else
        row2 = {
            { text = _("Mute"), callback = function() self:_setValue(self.min_value, true) end },
            { text = _("50%"), callback = function() self:_setValue(math.floor((self.min_value + self.max_value) / 2), true) end },
            { text = _("Max"), callback = function() self:_setValue(self.max_value, true) end },
        }
    end
    row2[#row2 + 1] = { text = _("Close"), callback = function() self:onClose() end }
    rows[#rows + 1] = row2
    self.buttons = ButtonTable:new{
        width = inner_w,
        show_parent = self,
        buttons = rows,
    }

    local sp = GdsTheme and GdsTheme.space(3, Screen) or scale(12)
    self.frame = FrameContainer:new{
        background = Blitbuffer.COLOR_WHITE,
        bordersize = scale(2),
        padding = pad,
        VerticalGroup:new{
            align = "center",
            self.label,
            VerticalSpan:new{ width = sp },
            self.bar,
            VerticalSpan:new{ width = sp },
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
    if self.label and self.label.setText then
        self.label:setText(self:_labelText())
    end
    if self.bar and self.bar.setPercentage then
        self.bar:setPercentage(self:_frac())
    end
    if UIManager.setDirty then
        UIManager:setDirty(self, function()
            return "ui", self.frame and self.frame.dimen
        end)
    end
end

function VolumeSlider:_commit()
    if self.on_change then
        pcall(self.on_change, self.value)
    end
end

function VolumeSlider:_setValue(pct, commit)
    self.value = clampTo(pct, self.min_value, self.max_value)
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
    local pct = VolumeSlider.pctFromX(ges.pos.x, d.x, d.w, self.min_value, self.max_value)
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
