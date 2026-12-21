package com.gdrivestream.audio.data

import com.gdrivestream.audio.model.ChapterInfo
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.Charset
import kotlin.math.min

data class ParsedAudioTags(
    val chapters: List<ChapterInfo> = emptyList(),
    val coverBytes: ByteArray? = null,
    val coverMime: String? = null,
    val title: String? = null,
    val artist: String? = null,
)

interface ByteRangeFetcher {
    fun fetch(offset: Long, length: Int): ByteArray?
    fun fileSize(): Long?
}

class FileRangeFetcher(private val file: File) : ByteRangeFetcher {
    private val cachedSize: Long? = if (file.exists() && file.isFile) file.length() else null

    override fun fileSize(): Long? = cachedSize

    override fun fetch(offset: Long, length: Int): ByteArray? {
        if (!file.exists() || offset < 0L || length <= 0) return null
        val total = file.length()
        if (offset >= total) return null
        val toRead = min(length.toLong(), total - offset).toInt()
        if (toRead <= 0) return null
        return runCatching {
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(offset)
                val buf = ByteArray(toRead)
                var read = 0
                while (read < toRead) {
                    val r = raf.read(buf, read, toRead - read)
                    if (r <= 0) break
                    read += r
                }
                if (read == toRead) buf else buf.copyOf(read)
            }
        }.getOrNull()
    }
}

class HttpRangeFetcher(
    private val http: OkHttpClient,
    private val url: String,
    knownSize: Long? = null,
) : ByteRangeFetcher {
    @Volatile
    private var totalSize: Long? = knownSize?.takeIf { it > 0L }

    override fun fileSize(): Long? = totalSize

    override fun fetch(offset: Long, length: Int): ByteArray? {
        if (offset < 0L || length <= 0) return null
        val end = offset + length.toLong() - 1L
        val req = Request.Builder()
            .url(url)
            .header("Range", "bytes=$offset-$end")
            .get()
            .build()
        return runCatching {
            http.newCall(req).execute().use { resp ->
                if (resp.code == 416) return@use null
                if (!resp.isSuccessful && resp.code != 206) return@use null
                val contentRange = resp.header("Content-Range")
                if (!contentRange.isNullOrBlank()) {
                    val slashTotal = contentRange.substringAfter('/', "").trim().toLongOrNull()
                    if (slashTotal != null && slashTotal > 0L) totalSize = slashTotal
                }
                if (resp.code == 200) {
                    val clen = resp.header("Content-Length")?.toLongOrNull()
                    if (clen != null && clen > 0L) totalSize = clen
                    val stream = resp.body?.byteStream() ?: return@use null
                    val skipTarget = offset
                    var skipped = 0L
                    while (skipped < skipTarget) {
                        val s = stream.skip(skipTarget - skipped)
                        if (s <= 0L) {
                            if (stream.read() < 0) return@use null
                            skipped++
                        } else {
                            skipped += s
                        }
                    }
                    val buf = ByteArray(length)
                    var read = 0
                    while (read < length) {
                        val r = stream.read(buf, read, length - read)
                        if (r <= 0) break
                        read += r
                    }
                    return@use if (read == length) buf else buf.copyOf(read)
                }
                resp.body?.bytes()
            }
        }.getOrNull()
    }
}

object AudioTagReader {
    private const val MAX_TAG_BYTES = 8 * 1024 * 1024
    private const val MAX_COVER_BYTES = 3 * 1024 * 1024
    private const val MAX_CHAPTERS = 500
    private val LATIN1: Charset = Charsets.ISO_8859_1

    fun readTags(ext: String, fetcher: ByteRangeFetcher, headHint: ByteArray? = null): ParsedAudioTags {
        val cleanExt = ext.lowercase().trim().trimStart('.')
        return when (cleanExt) {
            "mp3" -> readMp3Tags(fetcher, headHint)
            "m4b", "m4a", "mp4", "aac" -> readMp4Tags(fetcher)
            else -> ParsedAudioTags()
        }
    }

    private fun readMp3Tags(fetcher: ByteRangeFetcher, headHint: ByteArray?): ParsedAudioTags {
        val initial = headHint ?: fetcher.fetch(0L, 256 * 1024) ?: return ParsedAudioTags()
        val tagSize = id3TagSize(initial) ?: return ParsedAudioTags()
        val full = if (tagSize > initial.size && tagSize <= MAX_TAG_BYTES) {
            fetcher.fetch(0L, tagSize) ?: initial
        } else {
            initial
        }
        return parseId3Tag(full)
    }

    private fun readMp4Tags(fetcher: ByteRangeFetcher): ParsedAudioTags {
        var offset = 0L
        val total = fetcher.fileSize()
        for (attempt in 0 until 16) {
            val head = fetcher.fetch(offset, 16) ?: return ParsedAudioTags()
            if (head.size < 8) return ParsedAudioTags()
            val hdr = parseBoxHeader(head, 0) ?: return ParsedAudioTags()
            if (hdr.type == "moov") {
                val rawLen = (hdr.size ?: ((total ?: 0L) - offset)) - hdr.headerLen
                if (rawLen <= 0L || rawLen > MAX_TAG_BYTES) return ParsedAudioTags()
                val body = fetcher.fetch(offset + hdr.headerLen, rawLen.toInt()) ?: return ParsedAudioTags()
                return parseMoovBox(body)
            }
            val size = hdr.size ?: return ParsedAudioTags()
            if (size < hdr.headerLen) return ParsedAudioTags()
            offset += size
            if (total != null && offset >= total) return ParsedAudioTags()
        }
        return ParsedAudioTags()
    }

    fun id3TagSize(bytes: ByteArray): Int? {
        if (bytes.size < 10) return null
        if (bytes[0] != 'I'.code.toByte() || bytes[1] != 'D'.code.toByte() || bytes[2] != '3'.code.toByte()) {
            return null
        }
        val size = readSyncsafe(bytes, 6) ?: return null
        val flags = bytes[5].toInt() and 0xFF
        val footer = if ((flags and 0x10) != 0) 10 else 0
        return 10 + size + footer
    }

    fun parseId3Tag(bytes: ByteArray): ParsedAudioTags {
        val totalTag = id3TagSize(bytes) ?: return ParsedAudioTags()
        val version = bytes[3].toInt() and 0xFF
        if (version < 3 || version > 4) return ParsedAudioTags()
        val flags = bytes[5].toInt() and 0xFF
        var pos = 10
        val limit = min(bytes.size, totalTag)

        // Extended header
        if ((flags and 0x40) != 0 && pos + 4 <= limit) {
            val extLen = if (version == 4) (readSyncsafe(bytes, pos) ?: 4) else ((readU32(bytes, pos) ?: 0L).toInt() + 4)
            pos += maxOf(4, extLen)
        }

        val chapters = mutableListOf<ChapterInfo>()
        var coverBytes: ByteArray? = null
        var coverMime: String? = null
        var title: String? = null
        var artist: String? = null

        while (pos + 10 <= limit && chapters.size < MAX_CHAPTERS) {
            if (bytes[pos] == 0.toByte()) break
            val frameId = String(bytes, pos, 4, LATIN1)
            val validId = frameId.all { it in 'A'..'Z' || it in '0'..'9' }
            if (!validId) break
            val fSize = if (version == 4) {
                readSyncsafe(bytes, pos + 4) ?: break
            } else {
                (readU32(bytes, pos + 4) ?: break).toInt()
            }
            if (fSize <= 0 || pos + 10 + fSize > limit) break
            val payloadStart = pos + 10
            val payloadEnd = payloadStart + fSize

            when (frameId) {
                "TIT2" -> {
                    val decoded = decodeId3Text(bytes, payloadStart, payloadEnd)
                    if (decoded.isNotBlank() && title == null) title = decoded
                }
                "TPE1" -> {
                    val decoded = decodeId3Text(bytes, payloadStart, payloadEnd)
                    if (decoded.isNotBlank() && artist == null) artist = decoded
                }
                "CHAP" -> {
                    var p = payloadStart
                    while (p < payloadEnd && bytes[p] != 0.toByte()) p++
                    val elementId = if (p > payloadStart) String(bytes, payloadStart, p - payloadStart, LATIN1) else ""
                    p++ // null terminator
                    if (p + 16 <= payloadEnd) {
                        val startMs = readU32(bytes, p) ?: 0L
                        var chTitle = ""
                        var sub = p + 16
                        while (sub + 10 <= payloadEnd) {
                            if (bytes[sub] == 0.toByte()) break
                            val sfId = String(bytes, sub, 4, LATIN1)
                            val sfSize = if (version == 4) {
                                (readSyncsafe(bytes, sub + 4) ?: break)
                            } else {
                                (readU32(bytes, sub + 4) ?: break).toInt()
                            }
                            if (sfSize <= 0 || sub + 10 + sfSize > payloadEnd) break
                            if (sfId == "TIT2") {
                                chTitle = decodeId3Text(bytes, sub + 10, sub + 10 + sfSize)
                                break
                            }
                            sub += 10 + sfSize
                        }
                        if (chTitle.isBlank()) {
                            chTitle = elementId.ifBlank { "Chapter ${chapters.size + 1}" }
                        }
                        chapters.add(ChapterInfo(title = chTitle, startSeconds = startMs / 1000.0))
                    }
                }
                "APIC" -> {
                    if (coverBytes == null && payloadEnd - payloadStart >= 8) {
                        val enc = bytes[payloadStart].toInt() and 0xFF
                        var p = payloadStart + 1
                        val mimeStart = p
                        while (p < payloadEnd && bytes[p] != 0.toByte()) p++
                        val rawMime = String(bytes, mimeStart, p - mimeStart, LATIN1).trim().lowercase()
                        p++ // null after mime
                        if (p < payloadEnd) {
                            p++ // picture type byte
                            if (enc == 1 || enc == 2) {
                                while (p + 1 < payloadEnd) {
                                    if (bytes[p] == 0.toByte() && bytes[p + 1] == 0.toByte()) {
                                        p += 2
                                        break
                                    }
                                    p += 2
                                }
                            } else {
                                while (p < payloadEnd && bytes[p] != 0.toByte()) p++
                                p++
                            }
                            if (p < payloadEnd) {
                                val imgLen = payloadEnd - p
                                if (imgLen in 32..MAX_COVER_BYTES) {
                                    val candidate = bytes.copyOfRange(p, payloadEnd)
                                    val detected = detectImageMime(candidate)
                                    if (detected != null || rawMime.startsWith("image/")) {
                                        coverBytes = candidate
                                        coverMime = detected ?: if (rawMime == "image/jpg") "image/jpeg" else rawMime
                                    }
                                }
                            }
                        }
                    }
                }
            }
            pos = payloadEnd
        }

        return ParsedAudioTags(
            chapters = chapters.sortedBy { it.startSeconds },
            coverBytes = coverBytes,
            coverMime = coverMime,
            title = title,
            artist = artist,
        )
    }

    fun parseMoovBox(moov: ByteArray): ParsedAudioTags {
        val chapters = mutableListOf<ChapterInfo>()
        var coverBytes: ByteArray? = null
        var coverMime: String? = null
        var title: String? = null
        var artist: String? = null

        fun extractIlstMeta(metaStart: Int, metaEnd: Int) {
            if (metaStart + 4 >= metaEnd) return
            // `meta` is a FullBox with 4 bytes version+flags before children
            val ilst = findChildBox(moov, metaStart + 4, metaEnd, "ilst") ?: return
            findChildBox(moov, ilst.contentStart, ilst.end, "covr")?.let { covr ->
                if (coverBytes == null) {
                    val dataBox = findChildBox(moov, covr.contentStart, covr.end, "data")
                    if (dataBox != null && dataBox.contentStart + 8 < dataBox.end) {
                        val imgLen = dataBox.end - (dataBox.contentStart + 8)
                        if (imgLen in 32..MAX_COVER_BYTES) {
                            val img = moov.copyOfRange(dataBox.contentStart + 8, dataBox.end)
                            val mime = detectImageMime(img)
                            if (mime != null) {
                                coverBytes = img
                                coverMime = mime
                            }
                        }
                    }
                }
            }
            val namTag = byteArrayOf(0xA9.toByte(), 'n'.code.toByte(), 'a'.code.toByte(), 'm'.code.toByte())
            findChildBoxBytes(moov, ilst.contentStart, ilst.end, namTag)?.let { nam ->
                if (title == null) {
                    val dataBox = findChildBox(moov, nam.contentStart, nam.end, "data")
                    if (dataBox != null && dataBox.contentStart + 8 < dataBox.end) {
                        title = String(moov, dataBox.contentStart + 8, dataBox.end - (dataBox.contentStart + 8), Charsets.UTF_8)
                            .trim().ifBlank { null }
                    }
                }
            }
            val artTag = byteArrayOf(0xA9.toByte(), 'A'.code.toByte(), 'R'.code.toByte(), 'T'.code.toByte())
            findChildBoxBytes(moov, ilst.contentStart, ilst.end, artTag)?.let { art ->
                if (artist == null) {
                    val dataBox = findChildBox(moov, art.contentStart, art.end, "data")
                    if (dataBox != null && dataBox.contentStart + 8 < dataBox.end) {
                        artist = String(moov, dataBox.contentStart + 8, dataBox.end - (dataBox.contentStart + 8), Charsets.UTF_8)
                            .trim().ifBlank { null }
                    }
                }
            }
        }

        findChildBox(moov, 0, moov.size, "udta")?.let { udta ->
            // Nero chapter list `chpl`
            findChildBox(moov, udta.contentStart, udta.end, "chpl")?.let { chpl ->
                val cs = chpl.contentStart
                val ce = chpl.end
                if (cs + 5 <= ce) {
                    val version = moov[cs].toInt() and 0xFF
                    var count = 0
                    var p = cs + 4
                    if (version >= 1 && p + 4 < ce) {
                        count = moov[p + 4].toInt() and 0xFF
                        p += 5
                    } else if (p < ce) {
                        count = moov[p].toInt() and 0xFF
                        p += 1
                    }
                    count = min(count, MAX_CHAPTERS)
                    for (idx in 0 until count) {
                        if (p + 9 > ce) break
                        val ts100ns = readU64(moov, p) ?: break
                        val tLen = moov[p + 8].toInt() and 0xFF
                        p += 9
                        if (p + tLen > ce) break
                        val chTitle = String(moov, p, tLen, Charsets.UTF_8)
                            .trim()
                            .ifBlank { "Chapter ${idx + 1}" }
                        p += tLen
                        chapters.add(ChapterInfo(title = chTitle, startSeconds = ts100ns / 10_000_000.0))
                    }
                }
            }
            findChildBox(moov, udta.contentStart, udta.end, "meta")?.let { meta ->
                extractIlstMeta(meta.contentStart, meta.end)
            }
        }

        if (coverBytes == null || title == null) {
            findChildBox(moov, 0, moov.size, "meta")?.let { meta ->
                extractIlstMeta(meta.contentStart, meta.end)
            }
        }

        return ParsedAudioTags(
            chapters = chapters.sortedBy { it.startSeconds },
            coverBytes = coverBytes,
            coverMime = coverMime,
            title = title,
            artist = artist,
        )
    }

    private data class BoxSpan(
        val type: String,
        val contentStart: Int,
        val end: Int,
    )

    private data class TopBoxHeader(
        val type: String,
        val headerLen: Int,
        val size: Long?,
    )

    private fun parseBoxHeader(bytes: ByteArray, offset: Int): TopBoxHeader? {
        if (offset + 8 > bytes.size) return null
        val size32 = readU32(bytes, offset) ?: return null
        val type = String(bytes, offset + 4, 4, LATIN1)
        return when (size32) {
            1L -> {
                if (offset + 16 > bytes.size) return null
                TopBoxHeader(type, 16, readU64(bytes, offset + 8))
            }
            0L -> TopBoxHeader(type, 8, null)
            else -> TopBoxHeader(type, 8, size32)
        }
    }

    private fun findChildBox(bytes: ByteArray, start: Int, end: Int, target: String): BoxSpan? =
        findChildBoxBytes(bytes, start, end, target.toByteArray(LATIN1))

    private fun findChildBoxBytes(bytes: ByteArray, start: Int, end: Int, target: ByteArray): BoxSpan? {
        var pos = start
        val bound = min(end, bytes.size)
        while (pos + 8 <= bound) {
            val size32 = readU32(bytes, pos) ?: break
            var hdr = 8
            val boxSize: Long = when (size32) {
                1L -> {
                    if (pos + 16 > bound) return null
                    hdr = 16
                    readU64(bytes, pos + 8) ?: return null
                }
                0L -> (bound - pos).toLong()
                else -> size32
            }
            if (boxSize < hdr || pos + boxSize > bound) break
            val bEnd = (pos + boxSize).toInt()
            if (target.size == 4 &&
                bytes[pos + 4] == target[0] &&
                bytes[pos + 5] == target[1] &&
                bytes[pos + 6] == target[2] &&
                bytes[pos + 7] == target[3]
            ) {
                return BoxSpan(String(target, LATIN1), pos + hdr, bEnd)
            }
            pos = bEnd
        }
        return null
    }

    fun decodeId3Text(bytes: ByteArray, start: Int, end: Int): String {
        if (start >= end) return ""
        val enc = bytes[start].toInt() and 0xFF
        val bodyStart = start + 1
        if (bodyStart >= end) return ""
        val raw = when (enc) {
            0 -> {
                var z = bodyStart
                while (z < end && bytes[z] != 0.toByte()) z++
                String(bytes, bodyStart, z - bodyStart, LATIN1)
            }
            1 -> {
                if (bodyStart + 1 < end && bytes[bodyStart] == 0xFF.toByte() && bytes[bodyStart + 1] == 0xFE.toByte()) {
                    decodeUtf16UntilNull(bytes, bodyStart + 2, end, Charsets.UTF_16LE)
                } else if (bodyStart + 1 < end && bytes[bodyStart] == 0xFE.toByte() && bytes[bodyStart + 1] == 0xFF.toByte()) {
                    decodeUtf16UntilNull(bytes, bodyStart + 2, end, Charsets.UTF_16BE)
                } else {
                    decodeUtf16UntilNull(bytes, bodyStart, end, Charsets.UTF_16LE)
                }
            }
            2 -> decodeUtf16UntilNull(bytes, bodyStart, end, Charsets.UTF_16BE)
            else -> {
                var z = bodyStart
                while (z < end && bytes[z] != 0.toByte()) z++
                String(bytes, bodyStart, z - bodyStart, Charsets.UTF_8)
            }
        }
        return raw.trim()
    }

    private fun decodeUtf16UntilNull(bytes: ByteArray, start: Int, end: Int, charset: Charset): String {
        var z = start
        while (z + 1 < end) {
            if (bytes[z] == 0.toByte() && bytes[z + 1] == 0.toByte()) break
            z += 2
        }
        return if (z <= start) "" else String(bytes, start, z - start, charset)
    }

    private fun detectImageMime(bytes: ByteArray): String? {
        if (bytes.size < 12) return null
        if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()) {
            return "image/jpeg"
        }
        if (bytes[0] == 0x89.toByte() && bytes[1] == 'P'.code.toByte() &&
            bytes[2] == 'N'.code.toByte() && bytes[3] == 'G'.code.toByte()
        ) {
            return "image/png"
        }
        if (bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() && bytes[9] == 'E'.code.toByte() &&
            bytes[10] == 'B'.code.toByte() && bytes[11] == 'P'.code.toByte()
        ) {
            return "image/webp"
        }
        return null
    }

    private fun readU32(bytes: ByteArray, offset: Int): Long? {
        if (offset + 4 > bytes.size) return null
        return ((bytes[offset].toLong() and 0xFF) shl 24) or
            ((bytes[offset + 1].toLong() and 0xFF) shl 16) or
            ((bytes[offset + 2].toLong() and 0xFF) shl 8) or
            (bytes[offset + 3].toLong() and 0xFF)
    }

    private fun readU64(bytes: ByteArray, offset: Int): Long? {
        val hi = readU32(bytes, offset) ?: return null
        val lo = readU32(bytes, offset + 4) ?: return null
        return (hi shl 32) or lo
    }

    private fun readSyncsafe(bytes: ByteArray, offset: Int): Int? {
        if (offset + 4 > bytes.size) return null
        return ((bytes[offset].toInt() and 0x7F) shl 21) or
            ((bytes[offset + 1].toInt() and 0x7F) shl 14) or
            ((bytes[offset + 2].toInt() and 0x7F) shl 7) or
            (bytes[offset + 3].toInt() and 0x7F)
    }
}
