package com.gdrivestream.audio.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CoverArtManagerTest {
    @Test
    fun cleanSearchTitleStripsExtensionsTagsAndPrefixes() {
        assertEquals(
            "Project Hail Mary",
            CoverArtManager.cleanSearchTitle("01 - Project_Hail_Mary [Unabridged] (2021).m4b"),
        )
        assertEquals(
            "Dune",
            CoverArtManager.cleanSearchTitle("Dune (Part 1).epub"),
        )
        assertEquals(
            "The Hobbit - J.R.R. Tolkien",
            CoverArtManager.cleanSearchTitle("The Hobbit - J.R.R. Tolkien (Unabridged) [Disc 2].mp3"),
        )
    }

    @Test
    fun extractAuthorHintSplitsBookAndAuthor() {
        val (title, author) = CoverArtManager.extractAuthorHint("Project Hail Mary - Andy Weir")
        assertEquals("Project Hail Mary", title)
        assertEquals("Andy Weir", author)

        val (single, noAuthor) = CoverArtManager.extractAuthorHint("Neuromancer")
        assertEquals("Neuromancer", single)
        assertNull(noAuthor)
    }

    @Test
    fun upgradeItunesArtworkUrlPromotesResolution() {
        assertEquals(
            "https://is1-ssl.mzstatic.com/image/thumb/Music/v4/600x600bb.jpg",
            CoverArtManager.upgradeItunesArtworkUrl("https://is1-ssl.mzstatic.com/image/thumb/Music/v4/100x100bb.jpg"),
        )
    }
}
