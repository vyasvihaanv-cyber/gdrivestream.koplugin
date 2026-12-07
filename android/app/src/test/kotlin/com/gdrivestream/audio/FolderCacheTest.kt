package com.gdrivestream.audio

import com.gdrivestream.audio.data.FolderCache
import com.gdrivestream.audio.model.DriveItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderCacheTest {
    private fun item(id: String) = DriveItem(id = id, name = "$id.mp3", isAudio = true)

    @Test
    fun keysNormaliseQueryAndRoot() {
        val cache = FolderCache()
        assertEquals(
            "GDRIVE|acc|root|dune",
            cache.key("GDRIVE", "acc", "", "  DuNe "),
        )
        assertEquals(
            "GDRIVE|acc|f1|",
            cache.key("GDRIVE", "acc", "f1", ""),
        )
    }

    @Test
    fun storesAndExpiresEntries() {
        var now = 1_000L
        val cache = FolderCache(ttlMillis = 100L, clock = { now })
        val key = cache.key("p", "a", "f", "")
        cache.put(key, listOf(item("1")))

        val entry = cache.get(key)
        assertNotNull(entry)
        assertTrue(cache.isFresh(entry!!))

        now += 100L
        assertFalse(cache.isFresh(entry))
        assertNotNull(cache.get(key)) // stale entries are still served
    }

    @Test
    fun evictsLeastRecentlyUsed() {
        val cache = FolderCache(maxEntries = 2)
        cache.put("a", listOf(item("a")))
        cache.put("b", listOf(item("b")))
        cache.get("a") // a is now most recent
        cache.put("c", listOf(item("c")))

        assertEquals(2, cache.size())
        assertNotNull(cache.get("a"))
        assertNull(cache.get("b"))
        assertNotNull(cache.get("c"))
    }

    @Test
    fun invalidatesOneOrAll() {
        val cache = FolderCache()
        cache.put("a", listOf(item("a")))
        cache.put("b", listOf(item("b")))
        cache.invalidate("a")
        assertNull(cache.get("a"))
        assertNotNull(cache.get("b"))
        cache.invalidate()
        assertNull(cache.get("b"))
    }
}
