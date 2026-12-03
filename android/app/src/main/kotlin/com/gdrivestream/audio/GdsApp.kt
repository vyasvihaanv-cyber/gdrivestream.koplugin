package com.gdrivestream.audio

import android.app.Application
import com.gdrivestream.audio.data.DriveApiClient
import com.gdrivestream.audio.data.KindleLanClient
import com.gdrivestream.audio.data.ListeningStatsManager
import com.gdrivestream.audio.data.ListeningStatsState
import com.gdrivestream.audio.data.PrefsStore
import com.gdrivestream.audio.data.SyncEngine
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

    @Volatile
    var currentCreds: DriveCreds? = null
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

    val serviceEvents = MutableSharedFlow<ServicePlaybackEvent>(extraBufferCapacity = 8)

    val syncStateLock = Any()
    lateinit var syncState: SyncState
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        prefsStore = PrefsStore(this)
        currentCreds = prefsStore.loadCreds()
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
            .addInterceptor(DriveAuthInterceptor(driveApi) { currentCreds })
            .build()
    }

    fun setCreds(creds: DriveCreds?) {
        currentCreds = creds
        prefsStore.saveCreds(creds)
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

    fun persistSyncState() {
        synchronized(syncStateLock) {
            prefsStore.saveState(syncState)
        }
    }

    private class DriveAuthInterceptor(
        private val driveApi: DriveApiClient,
        private val getCreds: () -> DriveCreds?,
    ) : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val orig = chain.request()
            val creds = getCreds()
            val isGoogleApi = orig.url.host.endsWith("googleapis.com")
            if (!isGoogleApi || creds == null || creds.authMode != "oauth") {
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
