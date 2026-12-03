package com.gdrivestream.audio.model

import org.json.JSONArray
import org.json.JSONObject

data class DriveCreds(
    val authMode: String = "oauth", // "oauth" or "api_key"
    val clientId: String = "",
    val clientSecret: String = "",
    val tokenProxyUrl: String = "",
    val refreshToken: String = "",
    val accessToken: String = "",
    val tokenExpiresAt: Long = 0L,
    val apiKey: String = "",
    val rootFolderId: String = "root",
    val rootFolderName: String = "My Drive",
    val audioFolderId: String? = null,
    val audioFolderName: String? = null,
    val syncProgressToDrive: Boolean = true,
) {
    fun hasValidAuth(): Boolean = when (authMode) {
        "api_key" -> apiKey.isNotBlank()
        else -> refreshToken.isNotBlank() && (clientId.isNotBlank() || tokenProxyUrl.isNotBlank())
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("v", 1)
        put("auth_mode", authMode)
        put("client_id", clientId)
        put("client_secret", clientSecret)
        if (tokenProxyUrl.isNotBlank()) put("token_proxy_url", tokenProxyUrl)
        put("refresh_token", refreshToken)
        put("access_token", accessToken)
        put("token_expires_at", tokenExpiresAt)
        put("api_key", apiKey)
        put("root_folder_id", rootFolderId)
        put("root_folder_name", rootFolderName)
        if (!audioFolderId.isNullOrBlank()) put("audio_folder_id", audioFolderId)
        if (!audioFolderName.isNullOrBlank()) put("audio_folder_name", audioFolderName)
        put("sync_progress_to_drive", syncProgressToDrive)
    }

    companion object {
        fun fromJson(obj: JSONObject): DriveCreds {
            val sec = obj.optJSONObject("installed") ?: obj.optJSONObject("web") ?: obj
            return DriveCreds(
                authMode = obj.optString("auth_mode", "oauth").ifBlank { "oauth" },
                clientId = sec.optString("client_id", obj.optString("client_id", "")).trim(),
                clientSecret = sec.optString("client_secret", obj.optString("client_secret", "")).trim(),
                tokenProxyUrl = normalizeProxyUrl(obj.optString("token_proxy_url", "")),
                refreshToken = obj.optString("refresh_token", "").trim(),
                accessToken = obj.optString("access_token", "").trim(),
                tokenExpiresAt = obj.optLong("token_expires_at", 0L),
                apiKey = obj.optString("api_key", "").trim(),
                rootFolderId = obj.optString("root_folder_id", "root").ifBlank { "root" },
                rootFolderName = obj.optString("root_folder_name", "My Drive").ifBlank { "My Drive" },
                audioFolderId = obj.optString("audio_folder_id", "").ifBlank { null },
                audioFolderName = obj.optString("audio_folder_name", "").ifBlank { null },
                syncProgressToDrive = if (obj.has("sync_progress_to_drive")) obj.optBoolean("sync_progress_to_drive", true) else true,
            )
        }

        fun normalizeProxyUrl(raw: String?): String {
            val s = raw.orEmpty().trim().trimEnd('/')
            if (s.isBlank()) return ""
            return if (s.startsWith("http://", ignoreCase = true) || s.startsWith("https://", ignoreCase = true)) s
            else "https://$s"
        }
    }
}

data class LanConfig(
    val baseUrl: String,
    val pin: String,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("base", baseUrl)
        put("pin", pin)
    }

    companion object {
        fun fromJson(obj: JSONObject): LanConfig? {
            val b = obj.optString("base", "").trim().trimEnd('/')
            val p = obj.optString("pin", "").trim()
            return if (b.isNotBlank() && p.isNotBlank()) LanConfig(b, p) else null
        }
    }
}

data class UserPrefs(
    val skipSeconds: Int = 30,
    val smartRewind: Boolean = true,
    val dailyGoalMinutes: Int = 30,
)

data class DriveItem(
    val id: String,
    val name: String,
    val ext: String = "",
    val size: Long = 0L,
    val mimeType: String = "",
    val isFolder: Boolean = false,
    val isAudio: Boolean = false,
    val localUri: String? = null,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("ext", ext)
        put("size", size)
        put("mimeType", mimeType)
        put("is_folder", isFolder)
        put("is_audio", isAudio)
    }

    companion object {
        val AUDIO_EXTS = setOf("mp3", "m4b", "m4a", "aac", "ogg", "oga", "opus", "flac", "wav")

        fun fromRawDriveJson(raw: JSONObject): DriveItem {
            val mime = raw.optString("mimeType", "")
            val isFolder = mime == "application/vnd.google-apps.folder"
            val name = raw.optString("name", "Untitled").ifBlank { "Untitled" }
            val dotIdx = name.lastIndexOf('.')
            val ext = if (!isFolder && dotIdx > 0 && dotIdx < name.length - 1) {
                val e = name.substring(dotIdx + 1).lowercase()
                if (e.length <= 8) e else ""
            } else ""
            val isAudio = !isFolder && AUDIO_EXTS.contains(ext)
            return DriveItem(
                id = raw.optString("id", ""),
                name = name,
                ext = ext,
                size = raw.optLong("size", 0L),
                mimeType = mime,
                isFolder = isFolder,
                isAudio = isAudio,
            )
        }

        fun fromCompanionJson(raw: JSONObject): DriveItem {
            val name = raw.optString("name", "Audio")
            val isFolder = raw.optBoolean("is_folder", false)
            val ext = raw.optString("ext", "").lowercase().ifBlank {
                val dot = name.lastIndexOf('.')
                if (!isFolder && dot > 0 && dot < name.length - 1) name.substring(dot + 1).lowercase() else ""
            }
            val isAudio = raw.optBoolean("is_audio", !isFolder && AUDIO_EXTS.contains(ext))
            return DriveItem(
                id = raw.optString("id", ""),
                name = name,
                ext = ext,
                size = raw.optLong("size", 0L),
                mimeType = raw.optString("mimeType", ""),
                isFolder = isFolder,
                isAudio = isAudio,
            )
        }
    }
}

data class ChapterInfo(
    val title: String,
    val startSeconds: Double,
)

data class AudioBookmark(
    val trackIndex: Int, // 1-based matching Kindle
    val trackName: String = "",
    val posSeconds: Long,
    val name: String = "",
    val createdAt: Long = System.currentTimeMillis() / 1000L,
) {
    fun signature(): String = "$trackIndex|$posSeconds"

    fun toJson(): JSONObject = JSONObject().apply {
        put("track_index", trackIndex)
        if (trackName.isNotBlank()) put("track_name", trackName)
        put("pos_seconds", posSeconds)
        if (name.isNotBlank()) put("name", name)
        put("created_at", createdAt)
    }

    companion object {
        fun fromJson(obj: JSONObject): AudioBookmark = AudioBookmark(
            trackIndex = obj.optInt("track_index", 1).coerceAtLeast(1),
            trackName = obj.optString("track_name", ""),
            posSeconds = obj.optLong("pos_seconds", 0L).coerceAtLeast(0L),
            name = obj.optString("name", ""),
            createdAt = obj.optLong("created_at", System.currentTimeMillis() / 1000L),
        )
    }
}

data class AudiobookRecord(
    val key: String,
    val kind: String = "file",
    val folderId: String? = null,
    val title: String,
    val trackId: String = "",
    val trackName: String = "",
    val trackIndex: Int = 1, // 1-based matching Kindle
    val trackCount: Int = 1,
    val posSeconds: Long = 0L,
    val durationSeconds: Long? = null,
    val speed: Double = 1.0,
    val device: String = "android",
    val updatedAt: Long = System.currentTimeMillis() / 1000L,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("key", key)
        put("kind", kind)
        if (!folderId.isNullOrBlank()) put("folder_id", folderId)
        put("title", title)
        if (trackId.isNotBlank()) put("track_id", trackId)
        if (trackName.isNotBlank()) put("track_name", trackName)
        put("track_index", trackIndex)
        put("track_count", trackCount)
        put("pos_seconds", posSeconds)
        if (durationSeconds != null && durationSeconds > 0) put("duration_seconds", durationSeconds)
        put("speed", speed)
        put("device", device)
        put("updated_at", updatedAt)
    }

    companion object {
        fun fromJson(keyHint: String, obj: JSONObject): AudiobookRecord? {
            val tidx = obj.optInt("track_index", 0)
            if (tidx <= 0) return null
            val k = obj.optString("key", "").ifBlank { keyHint }
            val ts = obj.optLong("updated_at", obj.optLong("updated", 0L))
            val dur = if (obj.has("duration_seconds") && !obj.isNull("duration_seconds")) {
                obj.optLong("duration_seconds", 0L).takeIf { it > 0L }
            } else null
            return AudiobookRecord(
                key = k,
                kind = obj.optString("kind", "file").ifBlank { "file" },
                folderId = obj.optString("folder_id", "").ifBlank { null },
                title = obj.optString("title", obj.optString("track_name", "Audiobook")),
                trackId = obj.optString("track_id", ""),
                trackName = obj.optString("track_name", ""),
                trackIndex = tidx,
                trackCount = obj.optInt("track_count", 1).coerceAtLeast(1),
                posSeconds = obj.optLong("pos_seconds", 0L).coerceAtLeast(0L),
                durationSeconds = dur,
                speed = obj.optDouble("speed", 1.0).coerceIn(0.5, 2.0),
                device = obj.optString("device", ""),
                updatedAt = ts,
            )
        }
    }
}

data class ActiveKindleSession(
    val key: String,
    val kind: String,
    val folderId: String?,
    val title: String,
    val state: String,
    val trackIndex: Int,
    val trackCount: Int,
    val trackName: String,
    val trackId: String,
    val posSeconds: Long,
    val durationSeconds: Long?,
    val speed: Double,
    val tracks: List<DriveItem>,
) {
    companion object {
        fun fromJson(obj: JSONObject?): ActiveKindleSession? {
            if (obj == null) return null
            val arr = obj.optJSONArray("tracks") ?: return null
            val tracks = buildList {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { add(DriveItem.fromCompanionJson(it)) }
                }
            }
            if (tracks.isEmpty()) return null
            return ActiveKindleSession(
                key = obj.optString("key", ""),
                kind = obj.optString("kind", "file"),
                folderId = obj.optString("folder_id", "").ifBlank { null },
                title = obj.optString("title", "Kindle Audiobook"),
                state = obj.optString("state", ""),
                trackIndex = obj.optInt("track_index", 1).coerceAtLeast(1),
                trackCount = obj.optInt("track_count", tracks.size).coerceAtLeast(1),
                trackName = obj.optString("track_name", ""),
                trackId = obj.optString("track_id", ""),
                posSeconds = obj.optLong("pos_seconds", 0L).coerceAtLeast(0L),
                durationSeconds = obj.optLong("duration_seconds", 0L).takeIf { it > 0L },
                speed = obj.optDouble("speed", 1.0).coerceIn(0.5, 2.0),
                tracks = tracks,
            )
        }
    }
}

data class SyncState(
    val items: MutableMap<String, AudiobookRecord> = linkedMapOf(),
    val bookmarks: MutableMap<String, MutableList<AudioBookmark>> = linkedMapOf(),
    val finishedAudio: MutableMap<String, Long> = linkedMapOf(),
    var activeKindle: ActiveKindleSession? = null,
) {
    fun toPayloadJson(nowSeconds: Long = System.currentTimeMillis() / 1000L): JSONObject = JSONObject().apply {
        put("updated_at", nowSeconds)
        put("items", JSONObject().apply {
            for ((k, rec) in items) put(k, rec.toJson())
        })
        put("bookmarks", JSONObject().apply {
            for ((k, list) in bookmarks) {
                if (list.isNotEmpty()) {
                    put(k, JSONArray().apply { list.forEach { put(it.toJson()) } })
                }
            }
        })
        put("finished_audio", JSONObject().apply {
            for ((k, ts) in finishedAudio) put(k, ts)
        })
    }

    companion object {
        fun fromJson(obj: JSONObject?): SyncState {
            val st = SyncState()
            if (obj == null) return st
            obj.optJSONObject("items")?.let { itemsObj ->
                for (k in itemsObj.keys()) {
                    val recObj = itemsObj.optJSONObject(k) ?: continue
                    AudiobookRecord.fromJson(k, recObj)?.let { st.items[k] = it }
                }
            }
            obj.optJSONObject("bookmarks")?.let { bmObj ->
                for (k in bmObj.keys()) {
                    val arr = bmObj.optJSONArray(k) ?: continue
                    val list = mutableListOf<AudioBookmark>()
                    for (i in 0 until arr.length()) {
                        arr.optJSONObject(i)?.let { list.add(AudioBookmark.fromJson(it)) }
                    }
                    if (list.isNotEmpty()) st.bookmarks[k] = list
                }
            }
            obj.optJSONObject("finished_audio")?.let { finObj ->
                for (k in finObj.keys()) {
                    val ts = finObj.optLong(k, 0L)
                    if (ts > 0L) st.finishedAudio[k] = ts
                }
            }
            return st
        }
    }
}
