package com.gdrivestream.audio.data

import com.gdrivestream.audio.model.AudioBookmark
import com.gdrivestream.audio.model.AudiobookRecord
import com.gdrivestream.audio.model.SyncState
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncEngineTest {
    @Test
    fun newerTimestampWinsAndBookmarksMergeWithoutDuplicates() {
        val state = SyncState()
        state.items["book1"] = AudiobookRecord(
            key = "book1",
            kind = "folder",
            folderId = "book1",
            title = "Project Hail Mary",
            trackId = "t1",
            trackName = "Ch01.mp3",
            trackIndex = 1,
            trackCount = 10,
            posSeconds = 120L,
            speed = 1.25,
            device = "phone",
            updatedAt = 1000L,
        )
        state.bookmarks["book1"] = mutableListOf(
            AudioBookmark(trackIndex = 1, posSeconds = 120L, name = "", createdAt = 1000L),
        )

        val remote = JSONObject().apply {
            put("items", JSONObject().apply {
                put("book1", JSONObject().apply {
                    put("kind", "folder")
                    put("folder_id", "book1")
                    put("title", "Project Hail Mary")
                    put("track_id", "t3")
                    put("track_name", "Ch03.mp3")
                    put("track_index", 3)
                    put("track_count", 10)
                    put("pos_seconds", 450)
                    put("speed", 1.5)
                    put("device", "kindle")
                    put("updated_at", 2000L)
                    put("finished", true)
                })
            })
            put("bookmarks", JSONObject().apply {
                put("book1", JSONArray().apply {
                    put(JSONObject().apply {
                        put("track_index", 1)
                        put("pos_seconds", 120)
                        put("name", "Great quote")
                        put("created_at", 1005L)
                    })
                    put(JSONObject().apply {
                        put("track_index", 3)
                        put("pos_seconds", 400)
                        put("name", "Reveal")
                        put("created_at", 2000L)
                    })
                })
            })
        }

        SyncEngine.mergeRemoteJson(state, remote, nowSeconds = 2005L)

        val merged = state.items["book1"]
        assertNotNull(merged)
        assertEquals(3, merged!!.trackIndex)
        assertEquals(450L, merged.posSeconds)
        assertEquals("kindle", merged.device)
        assertEquals(1.5, merged.speed, 0.001)
        assertTrue(state.finishedAudio.containsKey("book1"))

        val bms = state.bookmarks["book1"]!!
        assertEquals(2, bms.size)
        assertEquals("Great quote", bms[0].name)
        assertEquals("Reveal", bms[1].name)

        val (md, count) = SyncEngine.buildBookmarksMarkdown(state)
        assertEquals(2, count)
        assertTrue(md.contains("## Project Hail Mary"))
        assertTrue(md.contains("Track 3 · 6:40"))
    }

    @Test
    fun olderRemoteRecordDoesNotOverwriteNewerLocalProgress() {
        val state = SyncState()
        state.items["book2"] = AudiobookRecord(
            key = "book2",
            title = "Dune",
            trackIndex = 5,
            posSeconds = 900L,
            device = "phone",
            updatedAt = 5000L,
        )
        val staleRemote = JSONObject().put(
            "items",
            JSONObject().put(
                "book2",
                JSONObject().apply {
                    put("title", "Dune")
                    put("track_index", 2)
                    put("pos_seconds", 100)
                    put("device", "kindle")
                    put("updated_at", 3000L)
                },
            ),
        )
        SyncEngine.mergeRemoteJson(state, staleRemote)
        assertEquals(5, state.items["book2"]!!.trackIndex)
        assertEquals(900L, state.items["book2"]!!.posSeconds)
    }

    @Test
    fun mergesSyncedReadingBooksHighlightsAndQueue() {
        val state = SyncState()
        val payload = JSONObject().apply {
            put("reading_books", JSONObject().apply {
                put("eb1", JSONObject().apply {
                    put("file_id", "eb1")
                    put("file_name", "Dune_Messiah.epub")
                    put("ext", "epub")
                    put("percent_finished", 0.64)
                    put("last_page", 182)
                    put("status", "reading")
                    put("updated_at", 4000L)
                    put("annotation_count", 2)
                    put("highlights", JSONArray().apply {
                        put(JSONObject().apply {
                            put("page", 44)
                            put("chapter", "Chapter 3")
                            put("text", "History is written on Arrakis.")
                            put("note", "Great motif")
                            put("kind", "highlight")
                        })
                    })
                })
            })
            put("reading_queue", JSONObject().apply {
                put("eb2", JSONObject().apply {
                    put("id", "eb2")
                    put("title", "Children of Dune")
                    put("kind", "ebook")
                    put("ext", "epub")
                    put("queued", true)
                    put("updated_at", 4500L)
                    put("device", "kindle")
                })
            })
        }

        assertTrue(SyncEngine.mergeReadingAndQueue(state, payload))
        val eb = state.readingBooks["eb1"]
        assertNotNull(eb)
        assertEquals(0.64, eb!!.percentFinished, 0.001)
        assertEquals(182, eb.lastPage)
        assertEquals(1, eb.highlights.size)
        assertEquals("Great motif", eb.highlights[0].note)

        val qItem = state.readingQueue["eb2"]
        assertNotNull(qItem)
        assertTrue(qItem!!.queued)
        assertEquals("Children of Dune", qItem.title)

        val md = SyncEngine.buildEbookHighlightsMarkdown(eb)
        assertTrue(md.contains("# Dune Messiah"))
        assertTrue(md.contains("Page 44"))
        assertTrue(md.contains("Note: Great motif"))
    }

    @Test
    fun mergesListeningStatsFromJsonPreservesMaxDailyAndStreak() {
        val local = ListeningStatsState(
            dailySeconds = mapOf("2026-12-20" to 120L, "2026-12-21" to 400L),
            longestStreakDays = 3,
        )
        val remote = JSONObject().put(
            "listening_stats",
            JSONObject().apply {
                put("longest_streak", 6)
                put(
                    "days",
                    JSONObject().apply {
                        put("2026-12-20", 350L)
                        put("2026-12-21", 100L)
                        put("2026-12-22", 600L)
                    },
                )
            },
        )
        val merged = SyncEngine.mergeListeningStatsFromJson(local, remote)
        assertNotNull(merged)
        assertEquals(350L, merged!!.dailySeconds["2026-12-20"])
        assertEquals(400L, merged.dailySeconds["2026-12-21"])
        assertEquals(600L, merged.dailySeconds["2026-12-22"])
        assertEquals(6, merged.longestStreakDays)
    }

    @Test
    fun webDavPresetsIncludeStandardHostsAndNotes() {
        val ids = CloudProviders.WEBDAV_PRESETS.map { it.id }.toSet()
        assertTrue(ids.contains("nextcloud"))
        assertTrue(ids.contains("synology"))
        assertTrue(ids.contains("koofr"))
        assertTrue(ids.contains("pcloud"))
        assertTrue(ids.contains("custom"))
        CloudProviders.WEBDAV_PRESETS.forEach { preset ->
            assertTrue(preset.label.isNotBlank())
            assertTrue(preset.exampleUrl.startsWith("https://"))
            assertTrue(preset.defaultRoot.startsWith("/"))
            assertTrue(preset.note.isNotBlank())
        }
    }
}
