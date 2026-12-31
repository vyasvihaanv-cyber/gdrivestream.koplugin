package com.gdrivestream.audio.model

import org.json.JSONArray
import org.json.JSONObject

enum class CloudProvider(
    val id: String,
    val displayName: String,
    val defaultRootId: String,
    val defaultRootName: String,
) {
    GDRIVE("gdrive", "Google Drive", "root", "My Drive"),
    DROPBOX("dropbox", "Dropbox", "", "Dropbox"),
    ONEDRIVE("onedrive", "OneDrive", "root", "OneDrive"),
    WEBDAV("webdav", "WebDAV", "/", "WebDAV");

    companion object {
        fun fromId(raw: String?): CloudProvider {
            return when (raw.orEmpty().trim().lowercase()) {
                "dropbox", "dbx" -> DROPBOX
                "onedrive", "msgraph", "microsoft" -> ONEDRIVE
                "webdav", "nextcloud", "dav" -> WEBDAV
                else -> GDRIVE
            }
        }
    }
}

data class DriveCreds(
    val provider: String = CloudProvider.GDRIVE.id, // "gdrive", "dropbox", "onedrive", "webdav"
    val authMode: String = "oauth", // "oauth", "api_key", or "webdav"
    val accountId: String = "",
    val profileName: String = "",
    val clientId: String = "",
    val clientSecret: String = "",
    val tokenProxyUrl: String = "",
    val refreshToken: String = "",
    val accessToken: String = "",
    val tokenExpiresAt: Long = 0L,
    val apiKey: String = "",
    val webdavUrl: String = "",
    val webdavUsername: String = "",
    val webdavPassword: String = "",
    val rootFolderId: String = "root",
    val rootFolderName: String = "My Drive",
    val audioFolderId: String? = null,
    val audioFolderName: String? = null,
    val syncProgressToDrive: Boolean = true,
) {
    fun cloudProvider(): CloudProvider = CloudProvider.fromId(provider)

    fun effectiveAccountId(): String = accountId.ifBlank {
        when (cloudProvider()) {
            CloudProvider.WEBDAV -> "webdav:${webdavUrl.trim().lowercase()}"
            CloudProvider.GDRIVE -> "gdrive:$authMode:$rootFolderId:${clientId.take(12)}:${apiKey.take(8)}"
            else -> "${cloudProvider().id}:${rootFolderId}:${clientId.take(12)}:${refreshToken.take(8)}"
        }
    }

    fun providerDisplayName(): String = cloudProvider().displayName

    fun accountDisplayTitle(): String = profileName.ifBlank {
        when (cloudProvider()) {
            CloudProvider.WEBDAV -> webdavUrl.removePrefix("https://").removePrefix("http://").substringBefore('/').ifBlank { "WebDAV" }
            else -> "${cloudProvider().displayName} · ${rootFolderName.ifBlank { cloudProvider().defaultRootName }}"
        }
    }

    fun hasValidAuth(): Boolean = when {
        cloudProvider() == CloudProvider.WEBDAV || authMode == "webdav" -> webdavUrl.isNotBlank()
        cloudProvider() == CloudProvider.GDRIVE && authMode == "api_key" -> apiKey.isNotBlank()
        else -> refreshToken.isNotBlank() && (clientId.isNotBlank() || tokenProxyUrl.isNotBlank())
    }

    fun toJson(): JSONObject = JSONObject().apply {
        val cp = cloudProvider()
        put("v", 1)
        put("provider", cp.id)
        put("auth_mode", if (cp == CloudProvider.WEBDAV) "webdav" else authMode)
        if (accountId.isNotBlank()) put("account_id", accountId)
        if (profileName.isNotBlank()) put("profile_name", profileName)
        put("client_id", clientId)
        put("client_secret", clientSecret)
        if (tokenProxyUrl.isNotBlank()) put("token_proxy_url", tokenProxyUrl)
        put("refresh_token", refreshToken)
        put("access_token", accessToken)
        put("token_expires_at", tokenExpiresAt)
        put("api_key", apiKey)
        if (webdavUrl.isNotBlank()) put("webdav_url", webdavUrl)
        if (webdavUsername.isNotBlank()) put("webdav_username", webdavUsername)
        if (webdavPassword.isNotBlank()) put("webdav_password", webdavPassword)
        put("root_folder_id", rootFolderId)
        put("root_folder_name", rootFolderName)
        if (!audioFolderId.isNullOrBlank()) put("audio_folder_id", audioFolderId)
        if (!audioFolderName.isNullOrBlank()) put("audio_folder_name", audioFolderName)
        put("sync_progress_to_drive", syncProgressToDrive)
    }

    companion object {
        fun fromJson(obj: JSONObject): DriveCreds {
            val sec = obj.optJSONObject("installed") ?: obj.optJSONObject("web") ?: obj
            val wdUrl = normalizeWebDavUrl(obj.optString("webdav_url", ""))
            val inferredProv = when {
                obj.optString("provider", "").isNotBlank() -> CloudProvider.fromId(obj.optString("provider"))
                wdUrl.isNotBlank() || obj.optString("auth_mode", "") == "webdav" -> CloudProvider.WEBDAV
                else -> CloudProvider.GDRIVE
            }
            val rawMode = obj.optString("auth_mode", "").ifBlank {
                if (inferredProv == CloudProvider.WEBDAV) "webdav" else "oauth"
            }
            val hasExplicitRoot = obj.has("root_folder_id")
            val rawRootId = obj.optString("root_folder_id", "")
            val rootId = when {
                hasExplicitRoot && inferredProv == CloudProvider.DROPBOX -> rawRootId.trim()
                rawRootId.isNotBlank() -> rawRootId.trim()
                else -> inferredProv.defaultRootId
            }
            val rootName = obj.optString("root_folder_name", "").trim().ifBlank { inferredProv.defaultRootName }
            return DriveCreds(
                provider = inferredProv.id,
                authMode = if (inferredProv == CloudProvider.WEBDAV) "webdav" else rawMode,
                accountId = obj.optString("account_id", "").trim(),
                profileName = obj.optString("profile_name", "").trim(),
                clientId = sec.optString("client_id", obj.optString("client_id", "")).trim(),
                clientSecret = sec.optString("client_secret", obj.optString("client_secret", "")).trim(),
                tokenProxyUrl = normalizeProxyUrl(obj.optString("token_proxy_url", "")),
                refreshToken = obj.optString("refresh_token", "").trim(),
                accessToken = obj.optString("access_token", "").trim(),
                tokenExpiresAt = obj.optLong("token_expires_at", 0L),
                apiKey = obj.optString("api_key", "").trim(),
                webdavUrl = wdUrl,
                webdavUsername = obj.optString("webdav_username", "").trim(),
                webdavPassword = obj.optString("webdav_password", ""),
                rootFolderId = rootId,
                rootFolderName = rootName,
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

        fun normalizeWebDavUrl(raw: String?): String {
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

enum class ThemeMode(val id: String, val label: String) {
    SYSTEM("system", "System"),
    DARK("dark", "Dark"),
    AMOLED("amoled", "AMOLED"),
    LIGHT("light", "Light");

    companion object {
        fun fromId(id: String?): ThemeMode =
            entries.firstOrNull { it.id == id } ?: DARK
    }
}

data class UserPrefs(
    val skipSeconds: Int = 30,
    val smartRewind: Boolean = true,
    val dailyGoalMinutes: Int = 30,
    val boostDb: Int = 0,
    val skipSilence: Boolean = false,
    val offlineWifiOnly: Boolean = true,
    val autoDeleteOfflineOnFinish: Boolean = false,
    val autoFetchCovers: Boolean = true,
    val themeMode: String = ThemeMode.DARK.id,
    val shakeToExtendSleep: Boolean = false,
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

        fun extractExt(name: String, isFolder: Boolean): String {
            if (isFolder) return ""
            val dotIdx = name.lastIndexOf('.')
            if (dotIdx <= 0 || dotIdx >= name.length - 1) return ""
            val e = name.substring(dotIdx + 1).lowercase()
            return if (e.length <= 8) e else ""
        }

        fun fromRawDriveJson(raw: JSONObject): DriveItem {
            val mime = raw.optString("mimeType", "")
            val isFolder = mime == "application/vnd.google-apps.folder"
            val name = raw.optString("name", "Untitled").ifBlank { "Untitled" }
            val ext = extractExt(name, isFolder)
            val isAudio = !isFolder && (AUDIO_EXTS.contains(ext) || mime.startsWith("audio/"))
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

        fun fromDropboxJson(raw: JSONObject): DriveItem {
            val tag = raw.optString(".tag", "").lowercase()
            val isFolder = tag == "folder"
            val name = raw.optString("name", "Untitled").ifBlank { "Untitled" }
            val id = raw.optString("id", "").ifBlank { raw.optString("path_lower", raw.optString("path_display", "")) }
            val ext = extractExt(name, isFolder)
            val isAudio = !isFolder && AUDIO_EXTS.contains(ext)
            return DriveItem(
                id = id,
                name = name,
                ext = ext,
                size = raw.optLong("size", 0L),
                mimeType = if (isFolder) "application/vnd.folder" else "",
                isFolder = isFolder,
                isAudio = isAudio,
            )
        }

        fun fromOneDriveJson(raw: JSONObject): DriveItem {
            val remote = raw.optJSONObject("remoteItem")
            val isFolder = raw.has("folder") || (remote?.has("folder") == true)
            val name = raw.optString("name", remote?.optString("name", "Untitled") ?: "Untitled").ifBlank { "Untitled" }
            val id = raw.optString("id", remote?.optString("id", "") ?: "")
            val fileObj = raw.optJSONObject("file") ?: remote?.optJSONObject("file")
            val mime = if (isFolder) "application/vnd.folder" else fileObj?.optString("mimeType", "").orEmpty()
            val ext = extractExt(name, isFolder)
            val isAudio = !isFolder && (AUDIO_EXTS.contains(ext) || mime.startsWith("audio/"))
            val size = raw.optLong("size", remote?.optLong("size", 0L) ?: 0L)
            return DriveItem(
                id = id,
                name = name,
                ext = ext,
                size = size,
                mimeType = mime,
                isFolder = isFolder,
                isAudio = isAudio,
            )
        }

        fun fromCompanionJson(raw: JSONObject): DriveItem {
            val name = raw.optString("name", "Audio")
            val isFolder = raw.optBoolean("is_folder", false)
            val ext = raw.optString("ext", "").lowercase().ifBlank { extractExt(name, isFolder) }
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

data class OfflineTrackRecord(
    val id: String,
    val name: String,
    val ext: String = "",
    val mimeType: String = "",
    val sizeBytes: Long = 0L,
    val localPath: String = "",
    val downloadedAt: Long = 0L,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        if (ext.isNotBlank()) put("ext", ext)
        if (mimeType.isNotBlank()) put("mime_type", mimeType)
        if (sizeBytes > 0L) put("size_bytes", sizeBytes)
        if (localPath.isNotBlank()) put("local_path", localPath)
        if (downloadedAt > 0L) put("downloaded_at", downloadedAt)
    }

    companion object {
        fun fromJson(obj: JSONObject?): OfflineTrackRecord? {
            if (obj == null) return null
            val id = obj.optString("id", "").trim()
            if (id.isBlank()) return null
            return OfflineTrackRecord(
                id = id,
                name = obj.optString("name", id),
                ext = obj.optString("ext", ""),
                mimeType = obj.optString("mime_type", ""),
                sizeBytes = obj.optLong("size_bytes", 0L),
                localPath = obj.optString("local_path", ""),
                downloadedAt = obj.optLong("downloaded_at", 0L),
            )
        }
    }
}

data class OfflineBookRecord(
    val key: String,
    val title: String,
    val kind: String = "folder",
    val folderId: String? = null,
    val tracks: List<OfflineTrackRecord> = emptyList(),
    val totalBytes: Long = 0L,
    val downloadedAt: Long = 0L,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("key", key)
        put("title", title)
        put("kind", kind)
        if (!folderId.isNullOrBlank()) put("folder_id", folderId)
        put("total_bytes", totalBytes)
        put("downloaded_at", downloadedAt)
        put("tracks", JSONArray().apply { tracks.forEach { put(it.toJson()) } })
    }

    companion object {
        fun fromJson(key: String, obj: JSONObject?): OfflineBookRecord? {
            if (obj == null || key.isBlank()) return null
            val arr = obj.optJSONArray("tracks")
            val tracks = buildList {
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        OfflineTrackRecord.fromJson(arr.optJSONObject(i))?.let { add(it) }
                    }
                }
            }
            return OfflineBookRecord(
                key = key,
                title = obj.optString("title", key),
                kind = obj.optString("kind", "folder"),
                folderId = obj.optString("folder_id", "").ifBlank { null },
                tracks = tracks,
                totalBytes = obj.optLong("total_bytes", tracks.sumOf { it.sizeBytes }),
                downloadedAt = obj.optLong("downloaded_at", 0L),
            )
        }
    }
}

data class EbookHighlight(
    val page: Int = 0,
    val text: String = "",
    val note: String = "",
    val chapter: String = "",
    val datetime: String = "",
    val kind: String = "highlight",
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("page", page)
        if (text.isNotBlank()) put("text", text)
        if (note.isNotBlank()) put("note", note)
        if (chapter.isNotBlank()) put("chapter", chapter)
        if (datetime.isNotBlank()) put("datetime", datetime)
        if (kind.isNotBlank()) put("kind", kind)
    }

    companion object {
        fun fromJson(obj: JSONObject?): EbookHighlight? {
            if (obj == null) return null
            val text = obj.optString("text", "").trim()
            val note = obj.optString("note", "").trim()
            if (text.isBlank() && note.isBlank()) return null
            return EbookHighlight(
                page = obj.optInt("page", 0),
                text = text,
                note = note,
                chapter = obj.optString("chapter", "").trim(),
                datetime = obj.optString("datetime", "").trim(),
                kind = obj.optString("kind", "highlight").trim().ifBlank { "highlight" },
            )
        }
    }
}

data class EbookProgressRecord(
    val fileId: String,
    val fileName: String,
    val ext: String = "",
    val percentFinished: Double = 0.0,
    val lastPage: Int = 0,
    val status: String = "reading",
    val updatedAt: Long = 0L,
    val annotationCount: Int = 0,
    val inQueue: Boolean = false,
    val highlights: List<EbookHighlight> = emptyList(),
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("file_id", fileId)
        put("file_name", fileName)
        if (ext.isNotBlank()) put("ext", ext)
        put("percent_finished", percentFinished)
        put("last_page", lastPage)
        put("status", status)
        put("updated_at", updatedAt)
        put("annotation_count", annotationCount)
        put("in_queue", inQueue)
        if (highlights.isNotEmpty()) {
            put("highlights", JSONArray().apply { highlights.forEach { put(it.toJson()) } })
        }
    }

    companion object {
        fun fromJson(fileId: String, obj: JSONObject?): EbookProgressRecord? {
            if (obj == null || fileId.isBlank()) return null
            val rawName = obj.optString("file_name", "").ifBlank { obj.optString("title", fileId) }
            val hlArr = obj.optJSONArray("highlights")
            val highlights = buildList {
                if (hlArr != null) {
                    for (i in 0 until hlArr.length()) {
                        EbookHighlight.fromJson(hlArr.optJSONObject(i))?.let { add(it) }
                    }
                }
            }
            val pct = obj.optDouble("percent_finished", 0.0).let { if (it.isNaN()) 0.0 else it.coerceIn(0.0, 1.0) }
            val status = obj.optString("status", if (pct >= 0.98) "complete" else "reading")
            return EbookProgressRecord(
                fileId = fileId,
                fileName = rawName,
                ext = obj.optString("ext", ""),
                percentFinished = pct,
                lastPage = obj.optInt("last_page", 0),
                status = status,
                updatedAt = obj.optLong("updated_at", 0L),
                annotationCount = maxOf(obj.optInt("annotation_count", 0), highlights.size),
                inQueue = obj.optBoolean("in_queue", false),
                highlights = highlights,
            )
        }
    }
}

data class ReadingQueueItem(
    val id: String,
    val title: String = "",
    val kind: String = "ebook",
    val ext: String = "",
    val queued: Boolean = true,
    val updatedAt: Long = 0L,
    val device: String = "android",
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("title", title)
        put("kind", kind)
        if (ext.isNotBlank()) put("ext", ext)
        put("queued", queued)
        put("updated_at", updatedAt)
        if (device.isNotBlank()) put("device", device)
    }

    companion object {
        fun fromJson(id: String, obj: JSONObject?): ReadingQueueItem? {
            if (obj == null || id.isBlank()) return null
            return ReadingQueueItem(
                id = obj.optString("id", id).ifBlank { id },
                title = obj.optString("title", ""),
                kind = obj.optString("kind", "ebook").ifBlank { "ebook" },
                ext = obj.optString("ext", ""),
                queued = obj.optBoolean("queued", true),
                updatedAt = obj.optLong("updated_at", 0L),
                device = obj.optString("device", "remote"),
            )
        }
    }
}

data class SyncState(
    val items: MutableMap<String, AudiobookRecord> = linkedMapOf(),
    val bookmarks: MutableMap<String, MutableList<AudioBookmark>> = linkedMapOf(),
    val finishedAudio: MutableMap<String, Long> = linkedMapOf(),
    var activeKindle: ActiveKindleSession? = null,
    val readingBooks: MutableMap<String, EbookProgressRecord> = linkedMapOf(),
    val readingQueue: MutableMap<String, ReadingQueueItem> = linkedMapOf(),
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
        if (readingBooks.isNotEmpty()) {
            put("reading_books", JSONObject().apply {
                for ((k, rec) in readingBooks) put(k, rec.toJson())
            })
        }
        if (readingQueue.isNotEmpty()) {
            put("reading_queue", JSONObject().apply {
                for ((k, rec) in readingQueue) put(k, rec.toJson())
            })
        }
    }

    fun toReadingPayloadJson(nowSeconds: Long = System.currentTimeMillis() / 1000L): JSONObject = JSONObject().apply {
        put("updated_at", nowSeconds)
        put("books", JSONObject().apply {
            for ((k, rec) in readingBooks) put(k, rec.toJson())
        })
        put("reading_queue", JSONObject().apply {
            for ((k, rec) in readingQueue) put(k, rec.toJson())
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
            val rBooks = obj.optJSONObject("reading_books") ?: obj.optJSONObject("books")
            rBooks?.let { booksObj ->
                for (k in booksObj.keys()) {
                    val bObj = booksObj.optJSONObject(k) ?: continue
                    EbookProgressRecord.fromJson(k, bObj)?.let { st.readingBooks[k] = it }
                }
            }
            obj.optJSONObject("reading_queue")?.let { qObj ->
                for (k in qObj.keys()) {
                    val qRec = qObj.optJSONObject(k) ?: continue
                    ReadingQueueItem.fromJson(k, qRec)?.let { st.readingQueue[k] = it }
                }
            }
            return st
        }
    }
}
