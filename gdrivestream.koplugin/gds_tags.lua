-- Audio metadata reader: embedded cover art and chapter lists.
--   * MP3: ID3v2.3 / v2.4 (APIC cover, CHAP chapters)
--   * M4B/M4A/MP4: moov/udta/chpl chapters (Nero) and moov/meta/ilst/covr cover
-- Pure Lua, memory only. Callers pass a `fetch(offset, length)` closure that
-- returns a string (or nil), so this module has no network or disk dependency.

local Tags = {}

local MAX_TAG_BYTES = 4 * 1024 * 1024   -- never pull more than 4 MB of tags
local MAX_COVER_BYTES = 3 * 1024 * 1024
local MAX_CHAPTERS = 500

local function u32(s, i)
    local a, b, c, d = s:byte(i, i + 3)
    if not d then return nil end
    return ((a * 256 + b) * 256 + c) * 256 + d
end

local function u64(s, i)
    local hi, lo = u32(s, i), u32(s, i + 4)
    if not lo then return nil end
    return hi * 4294967296 + lo
end

local function syncsafe(s, i)
    local a, b, c, d = s:byte(i, i + 3)
    if not d then return nil end
    return a * 2097152 + b * 16384 + c * 128 + d
end

local function utf8char(cp)
    if cp < 0x80 then
        return string.char(cp)
    elseif cp < 0x800 then
        return string.char(0xC0 + math.floor(cp / 64), 0x80 + cp % 64)
    elseif cp < 0x10000 then
        return string.char(0xE0 + math.floor(cp / 4096), 0x80 + math.floor(cp / 64) % 64, 0x80 + cp % 64)
    end
    return string.char(0xF0 + math.floor(cp / 262144), 0x80 + math.floor(cp / 4096) % 64,
        0x80 + math.floor(cp / 64) % 64, 0x80 + cp % 64)
end

local function utf16ToUtf8(s, big_endian)
    local out, i, n = {}, 1, #s
    while i + 1 <= n do
        local a, b = s:byte(i, i + 1)
        local cp = big_endian and (a * 256 + b) or (b * 256 + a)
        i = i + 2
        if cp >= 0xD800 and cp < 0xDC00 and i + 1 <= n then
            local c, d = s:byte(i, i + 1)
            local lo = big_endian and (c * 256 + d) or (d * 256 + c)
            if lo >= 0xDC00 and lo < 0xE000 then
                cp = 0x10000 + (cp - 0xD800) * 1024 + (lo - 0xDC00)
                i = i + 2
            end
        end
        if cp == 0 then break end
        out[#out + 1] = utf8char(cp)
    end
    return table.concat(out)
end

local function latin1ToUtf8(s)
    return (s:gsub("[\128-\255]", function(c) return utf8char(c:byte()) end))
end

--- Decode an ID3 text payload (first byte is the encoding) to UTF-8.
function Tags.decodeId3Text(payload)
    if not payload or #payload < 1 then return "" end
    local enc = payload:byte(1)
    local body = payload:sub(2)
    local text
    if enc == 0 then
        text = latin1ToUtf8(body:match("^[^%z]*"))
    elseif enc == 1 then
        local bom = body:sub(1, 2)
        if bom == "\255\254" then
            text = utf16ToUtf8(body:sub(3), false)
        elseif bom == "\254\255" then
            text = utf16ToUtf8(body:sub(3), true)
        else
            text = utf16ToUtf8(body, false)
        end
    elseif enc == 2 then
        text = utf16ToUtf8(body, true)
    else
        text = body:match("^[^%z]*")
    end
    return (text:gsub("^%s+", ""):gsub("%s+$", ""))
end

--- Size in bytes of the whole ID3v2 tag including the 10-byte header, or nil.
function Tags.id3TagSize(data)
    if type(data) ~= "string" or #data < 10 or data:sub(1, 3) ~= "ID3" then
        return nil
    end
    local size = syncsafe(data, 7)
    if not size then return nil end
    local footer = (data:byte(6) % 32 >= 16) and 10 or 0
    return 10 + size + footer
end

local function parseApic(payload)
    -- enc, mime\0, picture type, description\0 (width depends on enc), data
    local enc = payload:byte(1) or 0
    local mime_end = payload:find("\0", 2, true)
    if not mime_end then return nil end
    local mime = payload:sub(2, mime_end - 1)
    local pos = mime_end + 2 -- skip picture-type byte
    if enc == 1 or enc == 2 then
        -- UTF-16 description ends with a double NUL aligned to 2 bytes
        local i = pos
        while i + 1 <= #payload do
            if payload:byte(i) == 0 and payload:byte(i + 1) == 0 then
                pos = i + 2
                break
            end
            i = i + 2
        end
    else
        local d_end = payload:find("\0", pos, true)
        if not d_end then return nil end
        pos = d_end + 1
    end
    local img = payload:sub(pos)
    if #img < 16 then return nil end
    if mime == "image/jpg" then mime = "image/jpeg" end
    if mime ~= "image/jpeg" and mime ~= "image/png" then
        if img:sub(1, 3) == "\255\216\255" then
            mime = "image/jpeg"
        elseif img:sub(1, 4) == "\137PNG" then
            mime = "image/png"
        else
            return nil
        end
    end
    return { mime = mime, data = img }
end

--- Parse an ID3v2 tag held in `data` (must contain the full tag for best results).
-- Returns { title, cover = {mime,data}|nil, chapters = {{start=sec,title=}} , tag_size, complete }
function Tags.parseId3(data)
    local tag_size = Tags.id3TagSize(data)
    if not tag_size then return nil end
    local res = { chapters = {}, tag_size = tag_size, complete = #data >= tag_size }
    local version = data:byte(4)
    local flags = data:byte(6)
    local pos = 11
    local limit = math.min(#data, tag_size)
    if flags % 128 >= 64 then
        -- extended header: skip it
        local ext = (version == 4) and syncsafe(data, pos) or u32(data, pos)
        pos = pos + (ext or 0) + ((version == 4) and 0 or 4)
    end
    local function frames(from, to, cb)
        local p = from
        while p + 10 <= to do
            local id = data:sub(p, p + 3)
            if not id:match("^[%u%d][%u%d][%u%d][%u%d]$") then break end
            local size = (version == 4) and syncsafe(data, p + 4) or u32(data, p + 4)
            if not size or size < 0 then break end
            local body_from = p + 10
            local body_to = body_from + size - 1
            if body_to > to then
                res.complete = false
                if id == "APIC" or id == "CHAP" then
                    -- truncated binary frame: cannot use it
                    break
                end
                body_to = to
            end
            cb(id, data:sub(body_from, body_to))
            p = body_from + size
        end
    end
    frames(pos, limit, function(id, body)
        if id == "TIT2" and not res.title then
            res.title = Tags.decodeId3Text(body)
        elseif id == "APIC" and not res.cover and #body <= MAX_COVER_BYTES then
            res.cover = parseApic(body)
        elseif id == "CHAP" and #res.chapters < MAX_CHAPTERS then
            local id_end = body:find("\0", 1, true)
            if id_end and #body >= id_end + 16 then
                local start_ms = u32(body, id_end + 1)
                local ch = { start = (start_ms or 0) / 1000, title = "" }
                local sub_from = id_end + 17
                local p = sub_from
                while p + 10 <= #body do
                    local sid = body:sub(p, p + 3)
                    local ssize = (version == 4) and syncsafe(body, p + 4) or u32(body, p + 4)
                    if not ssize or not sid:match("^[%u%d]+$") then break end
                    if sid == "TIT2" then
                        ch.title = Tags.decodeId3Text(body:sub(p + 10, p + 9 + ssize))
                        break
                    end
                    p = p + 10 + ssize
                end
                res.chapters[#res.chapters + 1] = ch
            end
        end
    end)
    table.sort(res.chapters, function(a, b) return a.start < b.start end)
    return res
end

---------------------------------------------------------------------------
-- MP4 / M4B
---------------------------------------------------------------------------

--- Read a box header at `pos` (1-based) in `data`: returns type, header_len, total_size.
local function boxHeader(data, pos)
    local size = u32(data, pos)
    local typ = data:sub(pos + 4, pos + 7)
    if not size or #typ < 4 then return nil end
    local hdr = 8
    if size == 1 then
        size = u64(data, pos + 8)
        hdr = 16
    elseif size == 0 then
        size = nil -- extends to end of file
    end
    return typ, hdr, size
end

local function findBox(data, from, to, wanted)
    local p = from
    while p + 8 <= to do
        local typ, hdr, size = boxHeader(data, p)
        if not typ then return nil end
        size = size or (to - p + 1)
        if size < hdr then return nil end
        if typ == wanted then
            return p + hdr, p + size - 1
        end
        p = p + size
    end
    return nil
end

--- Parse a complete `moov` box payload: returns { chapters, cover }.
function Tags.parseMoov(moov)
    local res = { chapters = {} }
    local ustart, uend = findBox(moov, 1, #moov, "udta")
    if ustart then
        local cs, ce = findBox(moov, ustart, uend, "chpl")
        if cs then
            local version = moov:byte(cs) or 0
            local p = cs + 4
            if version == 1 then p = p + 4 end
            local count = moov:byte(p) or 0
            p = p + 1
            for _ = 1, math.min(count, MAX_CHAPTERS) do
                local start = u64(moov, p)
                local len = moov:byte(p + 8)
                if not start or not len then break end
                local title = moov:sub(p + 9, p + 8 + len)
                res.chapters[#res.chapters + 1] = { start = start / 10000000, title = title }
                p = p + 9 + len
            end
        end
        local ms, me = findBox(moov, ustart, uend, "meta")
        if ms then
            -- `meta` is a full box: 4 bytes version/flags before children
            local is, ie = findBox(moov, ms + 4, me, "ilst")
            if is then
                local cvs, cve = findBox(moov, is, ie, "covr")
                if cvs then
                    local ds, de = findBox(moov, cvs, cve, "data")
                    if ds then
                        local img = moov:sub(ds + 8, de)
                        if #img >= 16 and #img <= MAX_COVER_BYTES then
                            if img:sub(1, 3) == "\255\216\255" then
                                res.cover = { mime = "image/jpeg", data = img }
                            elseif img:sub(1, 4) == "\137PNG" then
                                res.cover = { mime = "image/png", data = img }
                            end
                        end
                    end
                end
            end
        end
    end
    -- Some files keep `meta` directly under moov (not udta)
    if not res.cover then
        local ms, me = findBox(moov, 1, #moov, "meta")
        if ms then
            local is, ie = findBox(moov, ms + 4, me, "ilst")
            if is then
                local cvs, cve = findBox(moov, is, ie, "covr")
                local ds, de = nil, nil
                if cvs then ds, de = findBox(moov, cvs, cve, "data") end
                if ds then
                    local img = moov:sub(ds + 8, de)
                    if #img >= 16 and #img <= MAX_COVER_BYTES then
                        if img:sub(1, 3) == "\255\216\255" then
                            res.cover = { mime = "image/jpeg", data = img }
                        elseif img:sub(1, 4) == "\137PNG" then
                            res.cover = { mime = "image/png", data = img }
                        end
                    end
                end
            end
        end
    end
    table.sort(res.chapters, function(a, b) return a.start < b.start end)
    return res
end

--- Locate and parse the `moov` box by hopping over top-level boxes.
-- `fetch(offset0, length)` -> string|nil. `total` = file size (may be nil).
function Tags.loadMp4(fetch, total)
    local offset = 0
    for _ = 1, 8 do
        local head = fetch(offset, 16)
        if not head or #head < 8 then return nil end
        local typ, hdr, size = boxHeader(head, 1)
        if not typ then return nil end
        if typ == "moov" then
            local payload_len = (size or ((total or 0) - offset)) - hdr
            if payload_len <= 0 or payload_len > MAX_TAG_BYTES then return nil end
            local body = fetch(offset + hdr, payload_len)
            if not body or #body < payload_len then return nil end
            return Tags.parseMoov(body)
        end
        if not size or size < hdr then return nil end
        offset = offset + size
        if total and offset >= total then return nil end
    end
    return nil
end

--- Load tags for a track. `head` is the first bytes already fetched (may be nil).
-- Returns { chapters = {...}, cover = {mime,data}|nil } (never nil on success).
function Tags.load(ext, head, total, fetch)
    ext = tostring(ext or ""):lower()
    local out = { chapters = {} }
    if ext == "mp3" then
        head = head or fetch(0, 262144)
        local size = head and Tags.id3TagSize(head)
        if not size then return out end
        if size > #head and size <= MAX_TAG_BYTES then
            head = fetch(0, size) or head
        end
        local parsed = Tags.parseId3(head)
        if parsed then
            out.chapters, out.cover, out.title = parsed.chapters, parsed.cover, parsed.title
        end
    elseif ext == "m4b" or ext == "m4a" or ext == "mp4" or ext == "aac" then
        local parsed = Tags.loadMp4(fetch, total)
        if parsed then
            out.chapters, out.cover = parsed.chapters, parsed.cover
        end
    end
    return out
end

--- Index of the chapter containing `seconds` (1-based) or nil.
function Tags.chapterAt(chapters, seconds)
    if type(chapters) ~= "table" or #chapters == 0 then return nil end
    local idx = 1
    for i, ch in ipairs(chapters) do
        if ch.start <= seconds + 0.5 then idx = i else break end
    end
    return idx
end

Tags.CHAPTER_EXTS = { mp3 = true, m4b = true, m4a = true, mp4 = true }

return Tags
