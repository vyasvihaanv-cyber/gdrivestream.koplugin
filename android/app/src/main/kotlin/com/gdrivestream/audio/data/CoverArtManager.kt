package com.gdrivestream.audio.data

import android.content.Context
import android.util.LruCache
import com.gdrivestream.audio.model.DriveCreds
import com.gdrivestream.audio.model.DriveItem
import com.gdrivestream.audio.model.LanConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

class CoverArtManager(
    context: Context,
    private val publicHttp: OkHttpClient,
    private val streamingHttp: OkHttpClient,
    private val driveApi: DriveApiClient,
    private val kindleLan: KindleLanClient,
    private val offlineDownloads: OfflineDownloadManager,
) {
    private val cacheDir = File(context.cacheDir, "covers").apply { mkdirs() }
    private val memoryCache = LruCache<String, ByteArray>(32)
    private val negativeMissKeys = ConcurrentHashMap.newKeySet<String>()
    private val inFlightMutex = Mutex()
    private val _revisions = MutableStateFlow<Map<String, Int>>(emptyMap())
    val revisions: StateFlow<Map<String, Int>> = _revisions.asStateFlow()

    fun getCachedCoverBytes(key: String): ByteArray? {
        if (key.isBlank()) return null
        val diskKey = diskKeyFor(key)
        memoryCache.get(diskKey)?.let { return it }
        val file = File(cacheDir, "$diskKey.img")
        if (!file.exists() || file.length() <= 32L) return null
        val bytes = runCatching { file.readBytes() }.getOrNull()?.takeIf { it.size > 32 } ?: return null
        memoryCache.put(diskKey, bytes)
        return bytes
    }

    suspend fun resolveCoverBytes(
        key: String,
        title: String,
        folderId: String? = null,
        sampleTrack: DriveItem? = null,
        lan: LanConfig? = null,
        creds: DriveCreds? = null,
        allowExternalLookup: Boolean = true,
    ): ByteArray? = withContext(Dispatchers.IO) {
        if (key.isBlank()) return@withContext null
        getCachedCoverBytes(key)?.let { return@withContext it }
        if (negativeMissKeys.contains(diskKeyFor(key))) return@withContext null

        inFlightMutex.withLock {
            getCachedCoverBytes(key)?.let { return@withLock it }
            if (negativeMissKeys.contains(diskKeyFor(key))) return@withLock null

            var resolved: ByteArray? = null

            // 1. Embedded artwork in offline local file (zero network!)
            if (sampleTrack != null) {
                val localFile = offlineDownloads.getOfflineFile(key, sampleTrack.id)
                if (localFile != null) {
                    val tags = AudioTagReader.readTags(sampleTrack.ext, FileRangeFetcher(localFile))
                    resolved = tags.coverBytes
                }
            }

            // 2. Folder cover image (cover.jpg, cover.png, folder.jpg, etc.)
            if (resolved == null && !folderId.isNullOrBlank() && creds != null) {
                val coverItem = driveApi.findCoverImageInFolder(folderId)
                if (coverItem != null) {
                    resolved = fetchBytes(streamingHttp, driveApi.buildStreamUrl(coverItem.id, creds))
                }
            }

            // 3. Embedded artwork from Kindle LAN companion /api/cover
            if (resolved == null && lan != null && sampleTrack != null) {
                resolved = kindleLan.fetchCoverBytes(lan, sampleTrack.id)
            }

            // 4. Embedded artwork directly via cloud HTTP Range
            if (resolved == null && creds != null && sampleTrack != null) {
                val url = driveApi.buildStreamUrl(sampleTrack.id, creds)
                val tags = AudioTagReader.readTags(
                    ext = sampleTrack.ext,
                    fetcher = HttpRangeFetcher(streamingHttp, url, sampleTrack.size.takeIf { it > 0L }),
                )
                resolved = tags.coverBytes
            }

            // 5. Free external book cover lookup (iTunes Audiobook Search -> Open Library Covers)
            if (resolved == null && allowExternalLookup && title.isNotBlank()) {
                resolved = lookupExternalCover(publicHttp, title)
            }

            if (resolved != null && resolved.size > 32) {
                saveToCache(key, resolved)
                return@withLock resolved
            }

            negativeMissKeys.add(diskKeyFor(key))
            null
        }
    }

    fun clearCache(): Long {
        memoryCache.evictAll()
        negativeMissKeys.clear()
        var freed = 0L
        cacheDir.listFiles()?.forEach { f ->
            freed += f.length()
            runCatching { f.delete() }
        }
        _revisions.value = emptyMap()
        return freed
    }

    private fun saveToCache(key: String, bytes: ByteArray) {
        val dk = diskKeyFor(key)
        memoryCache.put(dk, bytes)
        negativeMissKeys.remove(dk)
        runCatching {
            File(cacheDir, "$dk.img").writeBytes(bytes)
        }
        val cur = _revisions.value.toMutableMap()
        cur[key] = (cur[key] ?: 0) + 1
        _revisions.value = cur
    }

    private fun diskKeyFor(key: String): String {
        val md = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
        return md.joinToString("") { "%02x".format(it) }.take(32)
    }

    companion object {
        private val EXT_REGEX = Regex("\\.(mp3|m4b|m4a|mp4|aac|ogg|oga|opus|flac|wav|epub|pdf|mobi|azw3|fb2|cbz|cbr|txt)$", RegexOption.IGNORE_CASE)
        private val BRACKET_TAG_REGEX = Regex("\\s*(\\[[^\\]]*]|\\([^)]*(unabridged|abridged|audiobook|part\\s*\\d+|disc\\s*\\d+|cd\\s*\\d+|\\d{4})[^)]*\\))", RegexOption.IGNORE_CASE)
        private val PREFIX_NUM_REGEX = Regex("^\\d{1,3}\\s*[-._)]\\s*")
        private val YEAR_REGEX = Regex("\\b(19|20)\\d{2}\\b")

        fun cleanSearchTitle(rawTitle: String): String {
            var s = rawTitle.trim()
            s = s.replace(EXT_REGEX, "")
            s = s.replace('_', ' ')
            s = s.replace(PREFIX_NUM_REGEX, "")
            s = s.replace(BRACKET_TAG_REGEX, " ")
            s = s.replace(YEAR_REGEX, " ")
            s = s.replace(Regex("\\bunabridged\\b", RegexOption.IGNORE_CASE), " ")
            s = s.replace(Regex("\\s+"), " ").trim(' ', '-', ':', '.')
            return s.take(120)
        }

        fun extractAuthorHint(cleaned: String): Pair<String, String?> {
            val parts = cleaned.split(" - ", limit = 2).map { it.trim() }.filter { it.isNotBlank() }
            return if (parts.size == 2) {
                parts[0] to parts[1]
            } else {
                cleaned to null
            }
        }

        fun lookupExternalCover(http: OkHttpClient, rawTitle: String): ByteArray? {
            val cleaned = cleanSearchTitle(rawTitle)
            if (cleaned.length < 2) return null

            // 1. Apple iTunes Search API (audiobook first, then ebook) — free, no key needed
            val itunesUrl = findItunesArtworkUrl(http, cleaned, "audiobook")
                ?: findItunesArtworkUrl(http, cleaned, "ebook")
            if (itunesUrl != null) {
                fetchBytes(http, itunesUrl)?.let { return it }
            }

            // 2. Open Library Search + Covers API — free, no key needed
            val olUrl = findOpenLibraryCoverUrl(http, cleaned)
            if (olUrl != null) {
                fetchBytes(http, olUrl)?.let { return it }
            }
            return null
        }

        internal fun upgradeItunesArtworkUrl(raw: String): String {
            val clean = raw.trim()
            return if (clean.contains("100x100")) clean.replace("100x100", "600x600") else clean
        }

        private fun findItunesArtworkUrl(http: OkHttpClient, query: String, media: String): String? {
            val encoded = DriveApiClient.urlEncode(query)
            val url = "https://itunes.apple.com/search?term=$encoded&media=$media&limit=3"
            val req = Request.Builder().url(url).header("Accept", "application/json").get().build()
            return runCatching {
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val obj = JSONObject(resp.body?.string().orEmpty())
                    val arr = obj.optJSONArray("results") ?: return@use null
                    for (i in 0 until arr.length()) {
                        val item = arr.optJSONObject(i) ?: continue
                        val art = item.optString("artworkUrl100", "")
                            .ifBlank { item.optString("artworkUrl60", "") }
                        if (art.startsWith("https://")) {
                            return@use upgradeItunesArtworkUrl(art)
                        }
                    }
                    null
                }
            }.getOrNull()
        }

        private fun findOpenLibraryCoverUrl(http: OkHttpClient, query: String): String? {
            val (mainTitle, _) = extractAuthorHint(query)
            val encoded = DriveApiClient.urlEncode(mainTitle)
            val url = "https://openlibrary.org/search.json?title=$encoded&fields=cover_i,title&limit=5"
            val req = Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .header("User-Agent", "GDriveStreamAudio/1.12 (Android)")
                .get()
                .build()
            return runCatching {
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val obj = JSONObject(resp.body?.string().orEmpty())
                    val docs = obj.optJSONArray("docs") ?: return@use null
                    for (i in 0 until docs.length()) {
                        val doc = docs.optJSONObject(i) ?: continue
                        val coverId = doc.optLong("cover_i", 0L)
                        if (coverId > 0L) {
                            return@use "https://covers.openlibrary.org/b/id/$coverId-L.jpg?default=false"
                        }
                    }
                    null
                }
            }.getOrNull()
        }

        private fun fetchBytes(http: OkHttpClient, url: String): ByteArray? = runCatching {
            val req = Request.Builder().url(url).get().build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val bytes = resp.body?.bytes() ?: return@use null
                if (bytes.size in 64..(4 * 1024 * 1024)) bytes else null
            }
        }.getOrNull()
    }
}
