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
}
