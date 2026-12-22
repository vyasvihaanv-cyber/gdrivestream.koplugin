package com.gdrivestream.audio

import android.app.Application
import com.gdrivestream.audio.data.CloudProviders
import com.gdrivestream.audio.data.CoverArtManager
import com.gdrivestream.audio.data.DriveApiClient
import com.gdrivestream.audio.data.KindleLanClient
import com.gdrivestream.audio.data.ListeningStatsManager
import com.gdrivestream.audio.data.ListeningStatsState
import com.gdrivestream.audio.data.OfflineDownloadManager
import com.gdrivestream.audio.data.PrefsStore
import com.gdrivestream.audio.data.SyncEngine
import com.gdrivestream.audio.model.CloudProvider
import com.gdrivestream.audio.model.DriveCreds
import com.gdrivestream.audio.model.DriveItem
import com.gdrivestream.audio.model.LanConfig
import com.gdrivestream.audio.model.SyncState
import com.gdrivestream.audio.model.UserPrefs
import com.gdrivestream.audio.player.SleepTimerManager
import kotlinx.coroutines.flow.MutableSharedFlow
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.net.URI
import java.util.concurrent.TimeUnit

data class ActiveSessionMeta(
    val key: String,
    val kind: String,
    val folderId: String?,
    val title: String,
    val tracks: List<DriveItem>,
    val speed: Double = 1.0,
)

sealed class ServicePlaybackEvent {
    data class BookmarkAdded(val label: String) : ServicePlaybackEvent()
    data class SessionLoadedFromAuto(val meta: ActiveSessionMeta) : ServicePlaybackEvent()
}

class GdsApp : Application() {
    lateinit var prefsStore: PrefsStore
        private set
    lateinit var apiHttpClient: OkHttpClient
        private set
    lateinit var streamingHttpClient: OkHttpClient
        private set
    lateinit var driveApi: DriveApiClient
        private set
    lateinit var kindleLan: KindleLanClient
        private set
    lateinit var syncEngine: SyncEngine
        private set
    lateinit var sleepTimer: SleepTimerManager
        private set
    lateinit var offlineDownloads: OfflineDownloadManager
        private set
    lateinit var coverArt: CoverArtManager
        private set

    @Volatile
    var currentCreds: DriveCreds? = null
        private set

    @Volatile
    var savedAccounts: List<DriveCreds> = emptyList()
        private set

    @Volatile
    var currentLan: LanConfig? = null
        private set

    @Volatile
    var currentUserPrefs: UserPrefs = UserPrefs()
        private set

    val statsLock = Any()
    @Volatile
    var listeningStats: ListeningStatsState = ListeningStatsState()
        private set

    @Volatile
    var activeSessionMeta: ActiveSessionMeta? = null

    @Volatile
    var currentTrackChapters: List<com.gdrivestream.audio.model.ChapterInfo> = emptyList()

    val serviceEvents = MutableSharedFlow<ServicePlaybackEvent>(extraBufferCapacity = 8)

    val syncStateLock = Any()
    lateinit var syncState: SyncState
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        prefsStore = PrefsStore(this)
        currentCreds = prefsStore.loadCreds()
        savedAccounts = prefsStore.loadSavedAccounts()
        currentLan = prefsStore.loadLan()
        currentUserPrefs = prefsStore.loadUserPrefs()
        listeningStats = prefsStore.loadListeningStats()
        syncState = prefsStore.loadState()

        apiHttpClient = DriveApiClient.defaultHttpClient()
        driveApi = DriveApiClient(
            http = apiHttpClient,
            getCreds = { currentCreds },
            updateCreds = { updated -> setCreds(updated) },
        )
        kindleLan = KindleLanClient(apiHttpClient)
        syncEngine = SyncEngine(driveApi, kindleLan)
        sleepTimer = SleepTimerManager()

        streamingHttpClient = OkHttpClient.Builder()
            .connectTimeout(25, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .addInterceptor(CloudAuthInterceptor(apiHttpClient, driveApi) { currentCreds })
            .build()

        offlineDownloads = OfflineDownloadManager(
            context = this,
            prefsStore = prefsStore,
            streamingHttp = streamingHttpClient,
            driveApi = driveApi,
            getCreds = { currentCreds },
            getLan = { currentLan },
        )
        coverArt = CoverArtManager(
            context = this,
            publicHttp = apiHttpClient,
            streamingHttp = streamingHttpClient,
            driveApi = driveApi,
            kindleLan = kindleLan,
            offlineDownloads = offlineDownloads,
        )
    }

    fun setCreds(creds: DriveCreds?) {
        if (creds == null) {
            currentCreds = null
            savedAccounts = emptyList()
            prefsStore.saveCreds(null)
            prefsStore.saveAccountsList(emptyList())
            CloudProviders.clearCachedLinks()
            return
        }
        val list = prefsStore.upsertAccount(creds, activate = true)
        savedAccounts = list
        currentCreds = list.firstOrNull { it.effectiveAccountId() == creds.effectiveAccountId() } ?: creds
    }

    fun switchAccount(accountId: String): DriveCreds? {
        val target = prefsStore.switchActiveAccount(accountId) ?: return null
        CloudProviders.clearCachedLinks()
        currentCreds = target
        return target
    }

    fun removeAccount(accountId: String): DriveCreds? {
        val (list, nextActive) = prefsStore.removeAccount(accountId)
        savedAccounts = list
        currentCreds = nextActive
        CloudProviders.clearCachedLinks()
        return nextActive
    }

    fun setLan(lan: LanConfig?) {
        currentLan = lan
        prefsStore.saveLan(lan)
    }

    fun setUserPrefs(prefs: UserPrefs) {
        currentUserPrefs = prefs
        prefsStore.saveUserPrefs(prefs)
    }

    fun recordListeningSeconds(deltaSeconds: Long): ListeningStatsState {
        if (deltaSeconds <= 0L) return listeningStats
        val updated = synchronized(statsLock) {
            val next = ListeningStatsManager.recordSeconds(listeningStats, deltaSeconds)
            listeningStats = next
            next
        }
        prefsStore.saveListeningStats(updated)
        return updated
    }

    fun mergeListeningStats(remote: ListeningStatsState): ListeningStatsState {
        val updated = synchronized(statsLock) {
            val cur = listeningStats
            val mergedDays = cur.dailySeconds.toMutableMap()
            var changed = false
            for ((day, sec) in remote.dailySeconds) {
                if (sec > (mergedDays[day] ?: 0L)) {
                    mergedDays[day] = sec
                    changed = true
                }
            }
            val bestStreak = maxOf(cur.longestStreakDays, remote.longestStreakDays)
            if (bestStreak != cur.longestStreakDays) changed = true
            val next = if (changed) ListeningStatsState(dailySeconds = mergedDays, longestStreakDays = bestStreak) else cur
            listeningStats = next
            next
        }
        prefsStore.saveListeningStats(updated)
        return updated
    }

    fun persistSyncState() {
        synchronized(syncStateLock) {
            prefsStore.saveState(syncState)
        }
    }

    private class CloudAuthInterceptor(
        private val apiHttp: OkHttpClient,
        private val driveApi: DriveApiClient,
        private val getCreds: () -> DriveCreds?,
    ) : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val orig = chain.request()
            val creds = getCreds() ?: return chain.proceed(orig)
            val host = orig.url.host.lowercase()

            // Dropbox virtual stream resolver -> temp CDN URL (auto-refreshes if expired)
            if (host == CloudProviders.DROPBOX_VIRTUAL_HOST && creds.cloudProvider() == CloudProvider.DROPBOX) {
                val pathParam = orig.url.queryParameter("path").orEmpty()
                if (pathParam.isBlank()) return chain.proceed(orig)
                val tempUrl = CloudProviders.dropboxGetTempLinkBlocking(
                    http = apiHttp,
                    filePathOrId = pathParam,
                    forceRefresh = false,
                    getToken = { f -> driveApi.getValidAccessTokenBlocking(f) },
                )
                val firstReq = orig.newBuilder().url(tempUrl).build()
                val resp = chain.proceed(firstReq)
                if (resp.code != 401 && resp.code != 403 && resp.code != 410) {
                    return resp
                }
                resp.close()
                val freshUrl = CloudProviders.dropboxGetTempLinkBlocking(
                    http = apiHttp,
                    filePathOrId = pathParam,
                    forceRefresh = true,
                    getToken = { f -> driveApi.getValidAccessTokenBlocking(f) },
                )
                return chain.proceed(orig.newBuilder().url(freshUrl).build())
            }

            // WebDAV Basic Auth (restricted strictly to matching WebDAV server host)
            if (creds.cloudProvider() == CloudProvider.WEBDAV) {
                val wdHost = runCatching { URI(creds.webdavUrl).host?.lowercase() }.getOrNull()
                if (!wdHost.isNullOrBlank() && host == wdHost) {
                    val basic = CloudProviders.webdavAuthHeader(creds)
                    if (!basic.isNullOrBlank()) {
                        return chain.proceed(orig.newBuilder().header("Authorization", basic).build())
                    }
                }
                return chain.proceed(orig)
            }

            // Google Drive / OneDrive Graph OAuth Bearer Auth
            val needsBearer = when (creds.cloudProvider()) {
                CloudProvider.GDRIVE -> host.endsWith("googleapis.com") && creds.authMode == "oauth"
                CloudProvider.ONEDRIVE -> (host == "graph.microsoft.com" || host.endsWith(".graph.microsoft.com")) && creds.authMode == "oauth"
                else -> false
            }
            if (!needsBearer) {
                return chain.proceed(orig)
            }
            val token = driveApi.getValidAccessTokenBlocking(false)
            val authedReq = orig.newBuilder()
                .header("Authorization", "Bearer $token")
                .build()
            val resp = chain.proceed(authedReq)
            if (resp.code != 401) {
                return resp
            }
            resp.close()
            val refreshed = driveApi.getValidAccessTokenBlocking(true)
            val retryReq = orig.newBuilder()
                .header("Authorization", "Bearer $refreshed")
                .build()
            return chain.proceed(retryReq)
        }
    }

    companion object {
        lateinit var instance: GdsApp
            private set
    }
}
