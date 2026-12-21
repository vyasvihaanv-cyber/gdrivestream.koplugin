package com.gdrivestream.audio.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import com.gdrivestream.audio.model.DriveCreds
import com.gdrivestream.audio.model.DriveItem
import com.gdrivestream.audio.model.LanConfig
import com.gdrivestream.audio.model.OfflineBookRecord
import com.gdrivestream.audio.model.OfflineTrackRecord
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

data class ActiveDownloadProgress(
    val key: String,
    val title: String,
    val completedTracks: Int,
    val totalTracks: Int,
    val currentTrackName: String,
    val currentTrackFraction: Float,
    val bytesDownloaded: Long,
)

data class OfflineDownloadsState(
    val books: Map<String, OfflineBookRecord> = emptyMap(),
    val activeDownload: ActiveDownloadProgress? = null,
    val queuedKeys: List<String> = emptyList(),
    val totalStorageBytes: Long = 0L,
)

class OfflineDownloadManager(
    private val context: Context,
    private val prefsStore: PrefsStore,
    private val streamingHttp: OkHttpClient,
    private val driveApi: DriveApiClient,
    private val getCreds: () -> DriveCreds?,
    private val getLan: () -> LanConfig?,
) {
    private val rootDir = File(context.filesDir, "offline_audiobooks").apply { mkdirs() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()

    private data class QueuedJob(
        val key: String,
        val title: String,
        val kind: String,
        val folderId: String?,
        val tracks: List<DriveItem>,
    )

    private val queue = ArrayDeque<QueuedJob>()
    private val activeJobs = ConcurrentHashMap<String, Job>()

    @Volatile
    private var currentActiveKey: String? = null

    private val _state = MutableStateFlow(buildSnapshot(null))
    val state: StateFlow<OfflineDownloadsState> = _state.asStateFlow()

    private fun buildSnapshot(active: ActiveDownloadProgress?): OfflineDownloadsState {
        val books = prefsStore.loadOfflineBooks()
        val verified = linkedMapOf<String, OfflineBookRecord>()
        var totalBytes = 0L
        for ((k, rec) in books) {
            val validTracks = rec.tracks.filter {
                val f = File(it.localPath)
                f.exists() && f.length() > 0L
            }
            if (validTracks.isNotEmpty()) {
                val bytes = validTracks.sumOf { File(it.localPath).length() }
                totalBytes += bytes
                verified[k] = rec.copy(tracks = validTracks, totalBytes = bytes)
            }
        }
        return OfflineDownloadsState(
            books = verified,
            activeDownload = active,
            queuedKeys = synchronized(lock) { queue.map { it.key } },
            totalStorageBytes = totalBytes,
        )
    }

    fun getOfflineFile(bookKey: String, trackId: String): File? {
        val rec = _state.value.books[bookKey] ?: return null
        val t = rec.tracks.firstOrNull { it.id == trackId } ?: return null
        val file = File(t.localPath)
        return if (file.exists() && file.length() > 0L) file else null
    }

    fun getOfflineTrackUri(bookKey: String, trackId: String): String? =
        getOfflineFile(bookKey, trackId)?.let { Uri.fromFile(it).toString() }

    fun isBookFullyOffline(bookKey: String, tracks: List<DriveItem>): Boolean {
        if (tracks.isEmpty()) return false
        val rec = _state.value.books[bookKey] ?: return false
        val presentIds = rec.tracks.asSequence()
            .filter { File(it.localPath).let { f -> f.exists() && f.length() > 0L } }
            .map { it.id }
            .toSet()
        return tracks.all { presentIds.contains(it.id) }
    }

    fun isBookDownloading(bookKey: String): Boolean {
        val cur = _state.value.activeDownload
        if (cur?.key == bookKey) return true
        return _state.value.queuedKeys.contains(bookKey)
    }

    fun isUnmeteredNetworkAvailable(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    fun enqueueDownload(
        key: String,
        title: String,
        kind: String,
        folderId: String?,
        tracks: List<DriveItem>,
        allowMeteredOverride: Boolean = false,
        onError: ((String) -> Unit)? = null,
    ): Boolean {
        if (key.isBlank() || tracks.isEmpty()) {
            onError?.invoke("No tracks to download.")
            return false
        }
        val prefs = prefsStore.loadUserPrefs()
        if (prefs.offlineWifiOnly && !allowMeteredOverride && !isUnmeteredNetworkAvailable()) {
            onError?.invoke("Wi-Fi only downloads is enabled in Settings. Connect to Wi-Fi or turn it off in Settings.")
            return false
        }
        synchronized(lock) {
            if (currentActiveKey == key || queue.any { it.key == key }) {
                return false
            }
            queue.addLast(QueuedJob(key, title, kind, folderId, tracks))
        }
        publishState(_state.value.activeDownload)
        pumpQueue(onError)
        return true
    }

    fun cancelDownload(key: String) {
        synchronized(lock) {
            val iter = queue.iterator()
            while (iter.hasNext()) {
                if (iter.next().key == key) iter.remove()
            }
        }
        activeJobs[key]?.cancel()
        if (currentActiveKey == key) {
            currentActiveKey = null
        }
        publishState(if (_state.value.activeDownload?.key == key) null else _state.value.activeDownload)
    }

    fun removeBook(key: String): Long {
        cancelDownload(key)
        val books = prefsStore.loadOfflineBooks().toMutableMap()
        val removed = books.remove(key)
        prefsStore.saveOfflineBooks(books)
        val bookDir = File(rootDir, NaturalSort.safeFileId(key))
        var freed = removed?.totalBytes ?: 0L
        if (bookDir.exists()) {
            freed = maxOf(freed, folderBytes(bookDir))
            runCatching { bookDir.deleteRecursively() }
        }
        publishState(_state.value.activeDownload)
        return freed
    }

    fun clearAll(): Long {
        synchronized(lock) { queue.clear() }
        activeJobs.values.forEach { it.cancel() }
        activeJobs.clear()
        currentActiveKey = null
        val freed = _state.value.totalStorageBytes
        prefsStore.saveOfflineBooks(emptyMap())
        runCatching { rootDir.deleteRecursively() }
        rootDir.mkdirs()
        publishState(null)
        return freed
    }

    fun onBookMarkedFinished(key: String): Long {
        val prefs = prefsStore.loadUserPrefs()
        return if (prefs.autoDeleteOfflineOnFinish && _state.value.books.containsKey(key)) {
            removeBook(key)
        } else {
            0L
        }
    }

    private fun pumpQueue(onError: ((String) -> Unit)?) {
        val next = synchronized(lock) {
            if (currentActiveKey != null || queue.isEmpty()) return
            val job = queue.removeFirst()
            currentActiveKey = job.key
            job
        }

        val jobHandle = scope.launch {
            try {
                downloadBookJob(next)
            } catch (t: Throwable) {
                if (isActive) {
                    onError?.invoke(t.message ?: "Offline download failed")
                }
            } finally {
                synchronized(lock) {
                    activeJobs.remove(next.key)
                    if (currentActiveKey == next.key) {
                        currentActiveKey = null
                    }
                }
                publishState(null)
                pumpQueue(onError)
            }
        }
        activeJobs[next.key] = jobHandle
    }

    private suspend fun downloadBookJob(job: QueuedJob) {
        val bookDir = File(rootDir, NaturalSort.safeFileId(job.key)).apply { mkdirs() }
        val existingTracks = _state.value.books[job.key]?.tracks?.associateBy { it.id }.orEmpty()
        val downloadedTracks = mutableListOf<OfflineTrackRecord>()
        var bytesDoneTotal = 0L

        job.tracks.forEachIndexed { idx, track ->
            val old = existingTracks[track.id]?.let { File(it.localPath) }
            if (old != null && old.exists() && old.length() > 0L) {
                val len = old.length()
                bytesDoneTotal += len
                downloadedTracks.add(
                    OfflineTrackRecord(
                        id = track.id,
                        name = track.name,
                        ext = track.ext,
                        mimeType = track.mimeType,
                        sizeBytes = len,
                        localPath = old.absolutePath,
                        downloadedAt = existingTracks[track.id]?.downloadedAt ?: (System.currentTimeMillis() / 1000L),
                    )
                )
                return@forEachIndexed
            }

            publishState(
                ActiveDownloadProgress(
                    key = job.key,
                    title = job.title,
                    completedTracks = idx,
                    totalTracks = job.tracks.size,
                    currentTrackName = track.name,
                    currentTrackFraction = 0f,
                    bytesDownloaded = bytesDoneTotal,
                )
            )

            val extSuffix = track.ext.lowercase().ifBlank { "bin" }
            val safeTrack = NaturalSort.safeFileId(track.id).take(48)
            val destFile = File(bookDir, "${String.format("%03d", idx + 1)}_$safeTrack.$extSuffix")
            val partFile = File(bookDir, "${destFile.name}.part")

            val url = resolveDownloadUrl(track.id)
                ?: throw IOException("Not connected to cloud storage or Kindle LAN.")

            val req = Request.Builder().url(url).get().build()
            streamingHttp.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IOException("Download failed (HTTP ${resp.code}) for ${track.name}")
                }
                val body = resp.body ?: throw IOException("Empty response body for ${track.name}")
                val totalLen = body.contentLength().takeIf { it > 0L } ?: track.size
                body.byteStream().use { input ->
                    FileOutputStream(partFile).use { output ->
                        val buf = ByteArray(32 * 1024)
                        var trackRead = 0L
                        var lastUiMs = 0L
                        while (true) {
                            val r = input.read(buf)
                            if (r < 0) break
                            output.write(buf, 0, r)
                            trackRead += r
                            bytesDoneTotal += r
                            val now = System.currentTimeMillis()
                            if (now - lastUiMs >= 250L) {
                                lastUiMs = now
                                val frac = if (totalLen > 0L) (trackRead.toFloat() / totalLen.toFloat()).coerceIn(0f, 1f) else 0f
                                publishState(
                                    ActiveDownloadProgress(
                                        key = job.key,
                                        title = job.title,
                                        completedTracks = idx,
                                        totalTracks = job.tracks.size,
                                        currentTrackName = track.name,
                                        currentTrackFraction = frac,
                                        bytesDownloaded = bytesDoneTotal,
                                    )
                                )
                            }
                        }
                    }
                }
            }
            if (!partFile.renameTo(destFile)) {
                partFile.copyTo(destFile, overwrite = true)
                partFile.delete()
            }
            val nowSec = System.currentTimeMillis() / 1000L
            downloadedTracks.add(
                OfflineTrackRecord(
                    id = track.id,
                    name = track.name,
                    ext = track.ext,
                    mimeType = track.mimeType,
                    sizeBytes = destFile.length(),
                    localPath = destFile.absolutePath,
                    downloadedAt = nowSec,
                )
            )
            saveBookProgress(job, downloadedTracks)
        }
        saveBookProgress(job, downloadedTracks)
    }

    private fun saveBookProgress(job: QueuedJob, tracks: List<OfflineTrackRecord>) {
        val books = prefsStore.loadOfflineBooks().toMutableMap()
        books[job.key] = OfflineBookRecord(
            key = job.key,
            title = job.title,
            kind = job.kind,
            folderId = job.folderId,
            tracks = tracks,
            totalBytes = tracks.sumOf { it.sizeBytes },
            downloadedAt = System.currentTimeMillis() / 1000L,
        )
        prefsStore.saveOfflineBooks(books)
        publishState(_state.value.activeDownload)
    }

    private fun resolveDownloadUrl(trackId: String): String? {
        val creds = getCreds()
        if (creds != null && creds.hasValidAuth()) {
            return driveApi.buildStreamUrl(trackId, creds)
        }
        val lan = getLan()
        if (lan != null) {
            return "${lan.baseUrl}/stream?id=${DriveApiClient.urlEncode(trackId)}&pin=${DriveApiClient.urlEncode(lan.pin)}"
        }
        return null
    }

    private fun publishState(active: ActiveDownloadProgress?) {
        _state.value = buildSnapshot(active)
    }

    private fun folderBytes(dir: File): Long {
        var total = 0L
        dir.listFiles()?.forEach { f ->
            total += if (f.isDirectory) folderBytes(f) else f.length()
        }
        return total
    }
}
