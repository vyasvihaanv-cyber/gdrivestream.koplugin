package com.gdrivestream.audio.data

import com.gdrivestream.audio.model.ActiveKindleSession
import com.gdrivestream.audio.model.AudioBookmark
import com.gdrivestream.audio.model.AudiobookRecord
import com.gdrivestream.audio.model.DriveCreds
import com.gdrivestream.audio.model.LanConfig
import com.gdrivestream.audio.model.SyncState
import org.json.JSONObject

data class SyncResult(
    val mergedState: SyncState,
    val viaLabel: String,
    val syncedAtMillis: Long,
    val mergedListeningStats: ListeningStatsState? = null,
)

class SyncEngine(
    private val driveApi: DriveApiClient,
    private val kindleLan: KindleLanClient,
) {
    companion object {
        const val AUDIO_INDEX_FILE = "gdrivestream_audio_index.json"

        fun mergeListeningStatsFromJson(
            current: ListeningStatsState?,
            remote: JSONObject?,
        ): ListeningStatsState? {
            val statsObj = remote?.optJSONObject("listening_stats") ?: return current
            val incoming = ListeningStatsState.fromJson(statsObj)
            val base = current ?: ListeningStatsState()
            val mergedDays = linkedMapOf<String, Long>()
            for ((d, sec) in base.dailySeconds) {
                if (sec > 0L) mergedDays[d] = sec
            }
            for ((d, sec) in incoming.dailySeconds) {
                if (sec > (mergedDays[d] ?: 0L)) {
                    mergedDays[d] = sec
                }
            }
            return ListeningStatsState(
                dailySeconds = mergedDays,
                longestStreakDays = maxOf(base.longestStreakDays, incoming.longestStreakDays),
            )
        }

        fun mergeBookmarkLists(
            localList: List<AudioBookmark>?,
            remoteList: List<AudioBookmark>?,
        ): MutableList<AudioBookmark> {
            val out = mutableListOf<AudioBookmark>()
            val bySig = hashMapOf<String, Int>()
            localList?.forEach { bm ->
                bySig[bm.signature()] = out.size
                out.add(bm.copy())
            }
            remoteList?.forEach { bm ->
                val sig = bm.signature()
                val existingIdx = bySig[sig]
                if (existingIdx == null) {
                    bySig[sig] = out.size
                    out.add(bm.copy())
                } else if (out[existingIdx].name.isBlank() && bm.name.isNotBlank()) {
                    out[existingIdx] = out[existingIdx].copy(name = bm.name)
                }
            }
            out.sortBy { it.createdAt }
            return if (out.size > 50) out.takeLast(50).toMutableList() else out
        }

        fun mergeRemoteJson(target: SyncState, remote: JSONObject, nowSeconds: Long = System.currentTimeMillis() / 1000L) {
            remote.optJSONObject("active")?.let { actObj ->
                target.activeKindle = ActiveKindleSession.fromJson(actObj)
            }
            remote.optJSONObject("items")?.let { rItems ->
                for (k in rItems.keys()) {
                    val recObj = rItems.optJSONObject(k) ?: continue
                    val rec = AudiobookRecord.fromJson(k, recObj) ?: continue
                    val loc = target.items[k]
                    val lTs = loc?.updatedAt ?: 0L
                    if (rec.updatedAt > lTs) {
                        target.items[k] = rec
                    }
                    recObj.optJSONArray("bookmarks")?.let { arr ->
                        val remBms = buildList {
                            for (i in 0 until arr.length()) {
                                arr.optJSONObject(i)?.let { add(AudioBookmark.fromJson(it)) }
                            }
                        }
                        if (remBms.isNotEmpty()) {
                            target.bookmarks[k] = mergeBookmarkLists(target.bookmarks[k], remBms)
                        }
                    }
                    if (recObj.optBoolean("finished", false) && !target.finishedAudio.containsKey(k)) {
                        target.finishedAudio[k] = nowSeconds
                    }
                }
            }
            remote.optJSONObject("bookmarks")?.let { rBms ->
                for (k in rBms.keys()) {
                    val arr = rBms.optJSONArray(k) ?: continue
                    val remBms = buildList {
                        for (i in 0 until arr.length()) {
                            arr.optJSONObject(i)?.let { add(AudioBookmark.fromJson(it)) }
                        }
                    }
                    if (remBms.isNotEmpty()) {
                        target.bookmarks[k] = mergeBookmarkLists(target.bookmarks[k], remBms)
                    }
                }
            }
            remote.optJSONObject("finished_audio")?.let { rFin ->
                for (k in rFin.keys()) {
                    val ts = rFin.optLong(k, 0L)
                    if (ts > 0L && !target.finishedAudio.containsKey(k)) {
                        target.finishedAudio[k] = ts
                    }
                }
            }
        }

        fun buildPerBookSnapshot(state: SyncState, key: String): JSONObject? {
            val rec = state.items[key] ?: return null
            return rec.toJson().apply {
                val bms = state.bookmarks[key]
                if (!bms.isNullOrEmpty()) {
                    put("bookmarks", org.json.JSONArray().apply { bms.forEach { put(it.toJson()) } })
                }
                if (state.finishedAudio.containsKey(key)) {
                    put("finished", true)
                }
            }
        }

        const val READING_INDEX_FILE = "gdrivestream_reading_index.json"

        fun mergeReadingAndQueue(state: SyncState, remote: JSONObject): Boolean {
            var changed = false
            val rBooks = remote.optJSONObject("reading_books") ?: remote.optJSONObject("books")
            if (rBooks != null) {
                for (fid in rBooks.keys()) {
                    val obj = rBooks.optJSONObject(fid) ?: continue
                    val incoming = com.gdrivestream.audio.model.EbookProgressRecord.fromJson(fid, obj) ?: continue
                    val existing = state.readingBooks[fid]
                    if (existing == null || incoming.updatedAt > existing.updatedAt) {
                        val mergedHighlights = if (incoming.highlights.isNotEmpty()) {
                            incoming.highlights
                        } else {
                            existing?.highlights ?: emptyList()
                        }
                        state.readingBooks[fid] = incoming.copy(
                            highlights = mergedHighlights,
                            annotationCount = maxOf(incoming.annotationCount, mergedHighlights.size),
                        )
                        changed = true
                    } else if (existing.highlights.size < incoming.highlights.size) {
                        state.readingBooks[fid] = existing.copy(
                            highlights = incoming.highlights,
                            annotationCount = maxOf(existing.annotationCount, incoming.highlights.size),
                        )
                        changed = true
                    }
                }
            }

            val rQueue = remote.optJSONObject("reading_queue")
            if (rQueue != null) {
                for (qid in rQueue.keys()) {
                    val qObj = rQueue.optJSONObject(qid) ?: continue
                    val incoming = com.gdrivestream.audio.model.ReadingQueueItem.fromJson(qid, qObj) ?: continue
                    val existing = state.readingQueue[qid]
                    if (existing == null || incoming.updatedAt > existing.updatedAt) {
                        state.readingQueue[qid] = incoming
                        changed = true
                    }
                }
            }
            return changed
        }

        fun buildEbookHighlightsMarkdown(rec: com.gdrivestream.audio.model.EbookProgressRecord): String {
            val cleanTitle = CoverArtManager.cleanSearchTitle(rec.fileName).ifBlank { rec.fileName }
            val sb = StringBuilder("# ").append(cleanTitle).append("\n\n")
            val pct = (rec.percentFinished * 100.0).toInt().coerceIn(0, 100)
            sb.append("_Kindle progress: ").append(pct).append("% · ")
                .append(rec.highlights.size).append(" highlights/notes_\n\n")
            for (hl in rec.highlights) {
                val loc = buildString {
                    append(if (hl.page > 0) "Page ${hl.page}" else "Bookmark")
                    if (hl.chapter.isNotBlank()) append(" · ${hl.chapter}")
                }
                if (hl.text.isNotBlank()) {
                    sb.append("- **").append(loc).append("**: ").append(hl.text).append("\n")
                } else {
                    sb.append("- **").append(loc).append("**\n")
                }
                if (hl.note.isNotBlank()) {
                    sb.append("  > Note: ").append(hl.note).append("\n")
                }
            }
            return sb.toString()
        }

        fun buildBookmarksMarkdown(state: SyncState): Pair<String, Int> {
            val sb = StringBuilder("# Google Drive Stream — Audiobook Bookmarks\n\n")
            var count = 0
            for ((k, list) in state.bookmarks) {
                if (list.isEmpty()) continue
                val title = state.items[k]?.title ?: k
                sb.append("## ").append(title).append("\n\n")
                for (bm in list) {
                    count++
                    val loc = buildString {
                        if (bm.trackIndex > 1) append("Track ${bm.trackIndex} · ")
                        append(NaturalSort.formatClock(bm.posSeconds))
                    }
                    val label = bm.name.ifBlank { bm.trackName.ifBlank { "Bookmark" } }
                    sb.append("- **").append(loc).append("** — ").append(label).append("\n")
                }
                sb.append("\n")
            }
            return sb.toString() to count
        }
    }

    suspend fun syncAll(
        state: SyncState,
        lan: LanConfig?,
        creds: DriveCreds?,
        activeKey: String?,
        listeningStats: ListeningStatsState? = null,
        dailyGoalMinutes: Int = 30,
    ): SyncResult {
        var curStats = listeningStats
        val payload = state.toPayloadJson().apply {
            if (curStats != null) {
                put("listening_stats", curStats.toJson().put("daily_goal_minutes", dailyGoalMinutes))
            }
        }
        val via = mutableListOf<String>()

        if (lan != null) {
            val lanRes = kindleLan.postSync(lan, payload)
            mergeRemoteJson(state, lanRes.stateJson)
            mergeReadingAndQueue(state, lanRes.stateJson)
            curStats = mergeListeningStatsFromJson(curStats, lanRes.stateJson)
            val viaCloud = creds?.providerDisplayName() ?: "Cloud"
            via.add(if (lanRes.cloudSynced) "Kindle + $viaCloud" else "Kindle Wi-Fi")
        } else if (creds != null && creds.syncProgressToDrive &&
            (creds.authMode == "oauth" || creds.cloudProvider() == com.gdrivestream.audio.model.CloudProvider.WEBDAV)
        ) {
            val remoteIdx = driveApi.readAppDataJson(AUDIO_INDEX_FILE)
            if (remoteIdx != null) {
                mergeRemoteJson(state, remoteIdx)
                curStats = mergeListeningStatsFromJson(curStats, remoteIdx)
            }
            val mergedPayload = state.toPayloadJson().apply {
                if (curStats != null) {
                    put("listening_stats", curStats.toJson().put("daily_goal_minutes", dailyGoalMinutes))
                }
            }
            driveApi.writeAppDataJson(AUDIO_INDEX_FILE, mergedPayload)
            if (!activeKey.isNullOrBlank()) {
                buildPerBookSnapshot(state, activeKey)?.let { single ->
                    driveApi.writeAppDataJson("gdrivestream_audio_${NaturalSort.safeFileId(activeKey)}.json", single)
                }
            }
            runCatching {
                val remoteReading = driveApi.readAppDataJson(READING_INDEX_FILE)
                if (remoteReading != null) {
                    mergeReadingAndQueue(state, remoteReading)
                }
                if (state.readingBooks.isNotEmpty() || state.readingQueue.isNotEmpty()) {
                    driveApi.writeAppDataJson(READING_INDEX_FILE, state.toReadingPayloadJson())
                }
            }
            via.add(creds.providerDisplayName())
        }

        return SyncResult(
            mergedState = state,
            viaLabel = via.joinToString(" & ").ifBlank { "Local" },
            syncedAtMillis = System.currentTimeMillis(),
            mergedListeningStats = curStats,
        )
    }

    suspend fun fetchLatestForAudiobook(
        state: SyncState,
        key: String,
        lan: LanConfig?,
        creds: DriveCreds?,
    ): AudiobookRecord? {
        runCatching {
            if (lan != null) {
                val st = kindleLan.fetchState(lan, pullCloud = true)
                mergeRemoteJson(state, st)
            } else if (creds != null && creds.syncProgressToDrive &&
                (creds.authMode == "oauth" || creds.cloudProvider() == com.gdrivestream.audio.model.CloudProvider.WEBDAV)
            ) {
                val rem = driveApi.readAppDataJson("gdrivestream_audio_${NaturalSort.safeFileId(key)}.json")
                if (rem != null) {
                    val wrapper = JSONObject().put("items", JSONObject().put(key, rem))
                    mergeRemoteJson(state, wrapper)
                }
            }
        }
        return state.items[key]
    }
}
