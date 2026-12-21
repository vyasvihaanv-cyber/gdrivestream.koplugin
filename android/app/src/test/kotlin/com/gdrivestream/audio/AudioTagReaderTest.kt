package com.gdrivestream.audio.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class AudioTagReaderTest {

    @Test
    fun parsesId3v23ChaptersTitleAndEmbeddedJpegCover() {
        val sampleJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()) + ByteArray(48) { 0x11 }

        val tit2Payload = byteArrayOf(0x03) + "Foundation".toByteArray(Charsets.UTF_8)
        val apicPayload = ByteArrayOutputStream().apply {
            write(0x00) // Latin-1
            write("image/jpeg".toByteArray(Charsets.ISO_8859_1))
            write(0x00)
            write(0x03) // Front cover
            write(0x00) // Empty description
            write(sampleJpeg)
        }.toByteArray()

        val chapSubTit2 = buildId3v23Frame("TIT2", byteArrayOf(0x03) + "The Psychohistorians".toByteArray(Charsets.UTF_8))
        val chapPayload = ByteArrayOutputStream().apply {
            write("chp1".toByteArray(Charsets.ISO_8859_1))
            write(0x00)
            write(beU32(15_000)) // start 15s
            write(beU32(95_000)) // end 95s
            write(beU32(0))
            write(beU32(0))
            write(chapSubTit2)
        }.toByteArray()

        val body = ByteArrayOutputStream().apply {
            write(buildId3v23Frame("TIT2", tit2Payload))
            write(buildId3v23Frame("APIC", apicPayload))
            write(buildId3v23Frame("CHAP", chapPayload))
        }.toByteArray()

        val tag = ByteArrayOutputStream().apply {
            write("ID3".toByteArray(Charsets.ISO_8859_1))
            write(3) // ID3v2.3
            write(0)
            write(0)
            write(syncsafe(body.size))
            write(body)
        }.toByteArray()

        val parsed = AudioTagReader.parseId3Tag(tag)
        assertEquals("Foundation", parsed.title)
        assertNotNull(parsed.coverBytes)
        assertEquals("image/jpeg", parsed.coverMime)
        assertEquals(sampleJpeg.size, parsed.coverBytes!!.size)
        assertEquals(1, parsed.chapters.size)
        assertEquals("The Psychohistorians", parsed.chapters[0].title)
        assertEquals(15.0, parsed.chapters[0].startSeconds, 0.01)
    }

    @Test
    fun parsesMp4MoovNeroChaptersAndPngCover() {
        val samplePng = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0D, 0x0A, 0x1A, 0x0A) + ByteArray(48) { 0x22 }

        // Nero chpl v0: 4 zero bytes + 1 byte count(2) + 2 entries
        val chplPayload = ByteArrayOutputStream().apply {
            write(byteArrayOf(0, 0, 0, 0))
            write(2) // 2 chapters
            write(beU64(0L))
            write(7)
            write("Opening".toByteArray(Charsets.UTF_8))
            write(beU64(125_000_0000L)) // 125 seconds in 100ns units
            write(11)
            write("Chapter Two".toByteArray(Charsets.UTF_8))
        }.toByteArray()

        val dataBox = buildBox("data", ByteArray(8) + samplePng)
        val covrBox = buildBox("covr", dataBox)
        val ilstBox = buildBox("ilst", covrBox)
        val metaBox = buildBox("meta", ByteArray(4) + ilstBox)
        val chplBox = buildBox("chpl", chplPayload)
        val udtaBox = buildBox("udta", chplBox + metaBox)

        val parsed = AudioTagReader.parseMoovBox(udtaBox)
        assertEquals(2, parsed.chapters.size)
        assertEquals("Opening", parsed.chapters[0].title)
        assertEquals(0.0, parsed.chapters[0].startSeconds, 0.01)
        assertEquals("Chapter Two", parsed.chapters[1].title)
        assertEquals(125.0, parsed.chapters[1].startSeconds, 0.01)
        assertNotNull(parsed.coverBytes)
        assertEquals("image/png", parsed.coverMime)
        assertTrue(parsed.coverBytes!!.contentEquals(samplePng))
    }

    private fun buildId3v23Frame(id: String, payload: ByteArray): ByteArray = ByteArrayOutputStream().apply {
        write(id.toByteArray(Charsets.ISO_8859_1))
        write(beU32(payload.size))
        write(byteArrayOf(0, 0))
        write(payload)
    }.toByteArray()

    private fun buildBox(type: String, payload: ByteArray): ByteArray = ByteArrayOutputStream().apply {
        write(beU32(8 + payload.size))
        write(type.toByteArray(Charsets.ISO_8859_1))
        write(payload)
    }.toByteArray()

    private fun beU32(v: Int): ByteArray = byteArrayOf(
        ((v ushr 24) and 0xFF).toByte(),
        ((v ushr 16) and 0xFF).toByte(),
        ((v ushr 8) and 0xFF).toByte(),
        (v and 0xFF).toByte(),
    )

    private fun beU64(v: Long): ByteArray = byteArrayOf(
        ((v ushr 56) and 0xFF).toByte(),
        ((v ushr 48) and 0xFF).toByte(),
        ((v ushr 40) and 0xFF).toByte(),
        ((v ushr 32) and 0xFF).toByte(),
        ((v ushr 24) and 0xFF).toByte(),
        ((v ushr 16) and 0xFF).toByte(),
        ((v ushr 8) and 0xFF).toByte(),
        (v and 0xFF).toByte(),
    )

    private fun syncsafe(v: Int): ByteArray = byteArrayOf(
        ((v ushr 21) and 0x7F).toByte(),
        ((v ushr 14) and 0x7F).toByte(),
        ((v ushr 7) and 0x7F).toByte(),
        (v and 0x7F).toByte(),
    )
}
