package com.gdrivestream.audio.ui

import android.app.Application
import android.content.ComponentName
import android.net.Uri
import android.os.Bundle
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import com.gdrivestream.audio.ActiveSessionMeta
import com.gdrivestream.audio.GdsApp
import com.gdrivestream.audio.ServicePlaybackEvent
import com.gdrivestream.audio.data.AudioTagReader
import com.gdrivestream.audio.data.CloudProviders
import com.gdrivestream.audio.data.DriveApiClient
import com.gdrivestream.audio.data.FileRangeFetcher
import com.gdrivestream.audio.data.FolderCache
import com.gdrivestream.audio.data.HttpRangeFetcher
import com.gdrivestream.audio.data.ListeningStatsManager
import com.gdrivestream.audio.data.ListeningStatsSummary
import com.gdrivestream.audio.data.NaturalSort
import com.gdrivestream.audio.data.OfflineDownloadsState
import com.gdrivestream.audio.data.PairingParser
import com.gdrivestream.audio.data.PlaylistOrder
import com.gdrivestream.audio.data.ParsedQrOrUrl
import com.gdrivestream.audio.data.SyncEngine
import com.gdrivestream.audio.model.ActiveKindleSession
import com.gdrivestream.audio.model.AudioBookmark
import com.gdrivestream.audio.model.AudiobookRecord
import com.gdrivestream.audio.model.ChapterInfo
import com.gdrivestream.audio.model.CloudProvider
import com.gdrivestream.audio.model.DriveCreds
import com.gdrivestream.audio.model.DriveItem
import com.gdrivestream.audio.model.EbookProgressRecord
import com.gdrivestream.audio.model.LanConfig
import com.gdrivestream.audio.model.OfflineBookRecord
import com.gdrivestream.audio.model.ReadingQueueItem
import com.gdrivestream.audio.model.ThemeMode
import com.gdrivestream.audio.model.UserPrefs
import com.gdrivestream.audio.player.PlaybackService
import com.gdrivestream.audio.player.SleepTimerState
import com.gdrivestream.audio.widget.PlayerWidgetProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets

enum class MainTab { CONTINUE, LIBRARY, BOOKS }
enum class PlayerSubTab { TRACKS, CHAPTERS, BOOKMARKS }

data class FolderStackEntry(val id: String, val name: String)

data class BannerMessage(val text: String, val isError: Boolean = false)

data class MainUiState(
    val activeTab: MainTab = MainTab.CONTINUE,
    val isPlayerOpen: Boolean = false,
    val isSettingsOpen: Boolean = false,
    val subTab: PlayerSubTab = PlayerSubTab.TRACKS,
    val banner: BannerMessage? = null,
    val creds: DriveCreds? = null,
    val savedAccounts: List<DriveCreds> = emptyList(),
    val lan: LanConfig? = null,
    val prefs: UserPrefs = UserPrefs(),
    val lastSyncAtMillis: Long = 0L,
    val syncStatusText: String = "Not synced yet.",
    val isSyncing: Boolean = false,
    val listeningStats: ListeningStatsSummary = ListeningStatsSummary(),
    // Active Audiobook in Phone Player
    val activeKey: String? = null,
    val activeKind: String = "file",
    val activeFolderId: String? = null,
    val activeTitle: String = "",
    val playlist: List<DriveItem> = emptyList(),
    val currentTrackIndex: Int = 0,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val speed: Double = 1.0,
    val chapters: List<ChapterInfo> = emptyList(),
    val bookmarks: List<AudioBookmark> = emptyList(),
    val finishedIds: Set<String> = emptySet(),
    val sleepTimer: SleepTimerState = SleepTimerState(),
    // Continue tab & Offline & Synced Ebooks
    val kindleLive: ActiveKindleSession? = null,
    val recentBooks: List<AudiobookRecord> = emptyList(),
    val offlineState: OfflineDownloadsState = OfflineDownloadsState(),
    val readingBooks: List<EbookProgressRecord> = emptyList(),
    val readingQueue: List<ReadingQueueItem> = emptyList(),
    val queuedIds: Set<String> = emptySet(),
    // Library tab
    val libLoading: Boolean = false,
    val libError: String? = null,
    val libStack: List<FolderStackEntry> = emptyList(),
    val libSearchQuery: String = "",
    val libItems: List<DriveItem> = emptyList(),
    // Settings / OAuth / Multi-Cloud fields
    val selectedLoginProvider: CloudProvider = CloudProvider.GDRIVE,
    val authModeTab: String = "native_google", // "native_google", "oauth" (browser), "api_key", or "webdav"
    val hasBuiltInPublisherClient: Boolean = false,
    val hasBuiltInDropboxKey: Boolean = false,
    val hasBuiltInOneDriveClient: Boolean = false,
    val webClientIdInput: String = "",
    val webClientSecretInput: String = "",
    val tokenProxyUrlInput: String = "",
    val apkSha1: String = "",
    val clientIdInput: String = "",
    val clientSecretInput: String = "",
    val dropboxAppKeyInput: String = "",
    val onedriveClientIdInput: String = "",
    val webdavUrlInput: String = "",
    val webdavUserInput: String = "",
    val webdavPassInput: String = "",
    val apiKeyInput: String = "",
    val folderUrlInput: String = "root",
    val lanUrlInput: String = "",
    val callbackUrlInput: String = "",
    val lastKindlePushedHost: String? = null,
    val pendingKindleSetupLan: LanConfig? = null,
    val pendingGoogleSignInTrigger: Int = 0,
)

class PlayerControllerViewModel(application: Application) : AndroidViewModel(application) {
    private val app: GdsApp = application as GdsApp
    private val _uiState = MutableStateFlow(MainUiState())
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    private var mediaController: MediaController? = null
    private var pausedAtMillis: Long? = null
    private var lastSyncedSec: Long = -1L
    private var bannerJob: Job? = null
    private val folderCache = FolderCache()
    private var oauthServerSocket: ServerSocket? = null
    private var pendingOAuthVerifier: String = ""
    private var pendingOAuthRedirectUri: String = ""
    private var pendingOAuthProvider: CloudProvider = CloudProvider.GDRIVE

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (!isPlaying) {
                pausedAtMillis = System.currentTimeMillis()
                snapshotCurrentPlayback()
                syncAll(interactive = false)
            } else {
                pausedAtMillis = null
            }
            refreshFromController()
            PlayerWidgetProvider.updateAll(app)
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val ctrl = mediaController ?: return
            val prevIdx = _uiState.value.currentTrackIndex
            val curIdx = ctrl.currentMediaItemIndex
            val list = _uiState.value.playlist
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO && prevIdx in list.indices && prevIdx != curIdx) {
                markIdFinished(list[prevIdx].id, sync = false)
            }
            refreshFromController()
            list.getOrNull(curIdx)?.let { tr ->
                viewModelScope.launch { loadChaptersForTrack(tr) }
            }
            snapshotCurrentPlayback()
            syncAll(interactive = false)
            PlayerWidgetProvider.updateAll(app)
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED) {
                val st = _uiState.value
                val tr = st.playlist.getOrNull(st.currentTrackIndex)
                if (tr != null) markIdFinished(tr.id, sync = false)
                if (st.activeKey != null) markIdFinished(st.activeKey, sync = false)
                app.persistSyncState()
                syncAll(interactive = false)
                showBanner("Audiobook finished! Marked Done ✓.")
            }
            refreshFromController()
            PlayerWidgetProvider.updateAll(app)
        }

        override fun onPlayerError(error: PlaybackException) {
            showBanner("Playback error: ${error.localizedMessage ?: error.errorCodeName}", isError = true)
        }
    }

    init {
        val hasConn = app.currentCreds != null || app.currentLan != null
        val hasHistory = synchronized(app.syncStateLock) {
            app.syncState.items.isNotEmpty() || app.syncState.activeKindle != null
        }
        val oauthCfg = app.prefsStore.loadOAuthAppConfig()
        val sha1 = ApkSignatureHelper.getSigningSha1(app)
        val builtInPublisher = com.gdrivestream.audio.BuildConfig.GDS_DEFAULT_WEB_CLIENT_ID.isNotBlank()
        val builtInDbx = com.gdrivestream.audio.BuildConfig.GDS_DEFAULT_DROPBOX_APP_KEY.isNotBlank()
        val builtInOd = com.gdrivestream.audio.BuildConfig.GDS_DEFAULT_ONEDRIVE_CLIENT_ID.isNotBlank()
        val initialProvider = app.currentCreds?.cloudProvider() ?: CloudProvider.GDRIVE
        val initialAuthTab = when {
            initialProvider == CloudProvider.WEBDAV || app.currentCreds?.authMode == "webdav" -> "webdav"
            app.currentCreds?.authMode == "api_key" -> "api_key"
            else -> if (oauthCfg.webClientId.isNotBlank() || oauthCfg.desktopClientId.isBlank()) "native_google" else "oauth"
        }
        val startTab = if (hasConn && !hasHistory) MainTab.LIBRARY else MainTab.CONTINUE
        _uiState.update {
            it.copy(
                creds = app.currentCreds,
                savedAccounts = app.savedAccounts,
                lan = app.currentLan,
                prefs = app.currentUserPrefs,
                offlineState = app.offlineDownloads.state.value,
                activeTab = startTab,
                isSettingsOpen = false,
                selectedLoginProvider = initialProvider,
                authModeTab = initialAuthTab,
                hasBuiltInPublisherClient = builtInPublisher,
                hasBuiltInDropboxKey = builtInDbx,
                hasBuiltInOneDriveClient = builtInOd,
                webClientIdInput = oauthCfg.webClientId,
                webClientSecretInput = oauthCfg.webClientSecret,
                tokenProxyUrlInput = oauthCfg.tokenProxyUrl,
                apkSha1 = sha1,
                clientIdInput = (if (initialProvider == CloudProvider.GDRIVE) app.currentCreds?.clientId else null)?.ifBlank { oauthCfg.desktopClientId } ?: oauthCfg.desktopClientId,
                clientSecretInput = (if (initialProvider == CloudProvider.GDRIVE) app.currentCreds?.clientSecret else null)?.ifBlank { oauthCfg.desktopClientSecret } ?: oauthCfg.desktopClientSecret,
                dropboxAppKeyInput = (if (initialProvider == CloudProvider.DROPBOX) app.currentCreds?.clientId else null)?.ifBlank { oauthCfg.dropboxAppKey } ?: oauthCfg.dropboxAppKey,
                onedriveClientIdInput = (if (initialProvider == CloudProvider.ONEDRIVE) app.currentCreds?.clientId else null)?.ifBlank { oauthCfg.onedriveClientId } ?: oauthCfg.onedriveClientId,
                webdavUrlInput = app.currentCreds?.webdavUrl.orEmpty(),
                webdavUserInput = app.currentCreds?.webdavUsername.orEmpty(),
                webdavPassInput = app.currentCreds?.webdavPassword.orEmpty(),
                apiKeyInput = app.currentCreds?.apiKey.orEmpty(),
                folderUrlInput = app.currentCreds?.rootFolderId ?: initialProvider.defaultRootId,
            )
        }
        rebuildStateLists()
        if (startTab == MainTab.LIBRARY) {
            openQuickFolder(if (!app.currentCreds?.audioFolderId.isNullOrBlank()) "audio" else "root")
        }
        connectController()
        startTicker()
        viewModelScope.launch {
            app.offlineDownloads.state.collect { dlState ->
                _uiState.update { it.copy(offlineState = dlState) }
            }
        }
        viewModelScope.launch {
            app.coverArt.revisions.collect {
                PlayerWidgetProvider.updateAll(app)
            }
        }
        viewModelScope.launch {
            app.sleepTimer.state.collect { st ->
                _uiState.update { it.copy(sleepTimer = st) }
            }
        }
        viewModelScope.launch {
            app.serviceEvents.collect { ev ->
                when (ev) {
                    is ServicePlaybackEvent.BookmarkAdded -> {
                        rebuildStateLists()
                        syncAll(interactive = false)
                        showBanner("Bookmarked at ${ev.label}")
                    }
                    is ServicePlaybackEvent.SessionLoadedFromAuto -> {
                        val m = ev.meta
                        _uiState.update {
                            it.copy(
                                activeKey = m.key,
                                activeKind = m.kind,
                                activeFolderId = m.folderId,
                                activeTitle = m.title,
                                playlist = m.tracks,
                                speed = m.speed,
                            )
                        }
                        rebuildStateLists()
                    }
                }
            }
        }
        if (hasConn) {
            syncAll(interactive = false)
        }
    }

    private fun connectController() {
        viewModelScope.launch {
            runCatching {
                val token = SessionToken(app, ComponentName(app, PlaybackService::class.java))
                val future = MediaController.Builder(app, token).buildAsync()
                val ctrl = future.await()
                mediaController = ctrl
                ctrl.addListener(playerListener)
                val bgMeta = app.activeSessionMeta
                if (bgMeta != null && _uiState.value.playlist.isEmpty() && ctrl.mediaItemCount > 0) {
                    _uiState.update {
                        it.copy(
                            activeKey = bgMeta.key,
                            activeKind = bgMeta.kind,
                            activeFolderId = bgMeta.folderId,
                            activeTitle = bgMeta.title,
                            playlist = bgMeta.tracks,
                            speed = bgMeta.speed,
                        )
                    }
                    rebuildStateLists()
                }
                refreshFromController()
            }
        }
    }

    private fun startTicker() {
        viewModelScope.launch {
            var tickCount = 0
            while (isActive) {
                delay(500L)
                val ctrl = mediaController
                if (ctrl != null && _uiState.value.playlist.isNotEmpty()) {
                    val pos = ctrl.currentPosition.coerceAtLeast(0L)
                    val dur = ctrl.duration.takeIf { it > 0L } ?: 0L
                    _uiState.update {
                        it.copy(
                            positionMs = pos,
                            durationMs = dur,
                            isPlaying = ctrl.isPlaying,
                            currentTrackIndex = ctrl.currentMediaItemIndex.coerceIn(0, maxOf(0, it.playlist.size - 1)),
                        )
                    }
                    val curSec = pos / 1000L
                    if (ctrl.isPlaying && curSec != lastSyncedSec) {
                        lastSyncedSec = curSec
                        snapshotCurrentPlayback()
                    }
                    tickCount++
                    if (ctrl.isPlaying && tickCount % 10 == 0) {
                        _uiState.update { it.copy(listeningStats = computeCurrentStatsSummary()) }
                    }
                    if (ctrl.isPlaying && tickCount >= 40) { // ~20 seconds
                        tickCount = 0
                        syncAll(interactive = false)
                    }
                }
            }
        }
    }

    private fun refreshFromController() {
        val ctrl = mediaController ?: return
        _uiState.update { st ->
            val idx = if (st.playlist.isEmpty()) 0 else ctrl.currentMediaItemIndex.coerceIn(0, st.playlist.size - 1)
            st.copy(
                currentTrackIndex = idx,
                isPlaying = ctrl.isPlaying,
                positionMs = ctrl.currentPosition.coerceAtLeast(0L),
                durationMs = ctrl.duration.takeIf { it > 0L } ?: 0L,
            )
        }
    }

    fun showBanner(text: String, isError: Boolean = false) {
        bannerJob?.cancel()
        _uiState.update { it.copy(banner = BannerMessage(text, isError)) }
        bannerJob = viewModelScope.launch {
            delay(if (isError) 6000L else 3500L)
            _uiState.update { it.copy(banner = null) }
        }
    }

    fun dismissBanner() {
        bannerJob?.cancel()
        _uiState.update { it.copy(banner = null) }
    }

    fun openSettings() {
        _uiState.update { it.copy(isSettingsOpen = true, isPlayerOpen = false) }
    }

    fun closeSettings() {
        _uiState.update { it.copy(isSettingsOpen = false) }
    }

    fun openPlayer() {
        _uiState.update { it.copy(isPlayerOpen = true, isSettingsOpen = false) }
    }

    fun closePlayer() {
        _uiState.update { it.copy(isPlayerOpen = false) }
    }

    fun selectTab(tab: MainTab) {
        _uiState.update { it.copy(activeTab = tab, isSettingsOpen = false, isPlayerOpen = false) }
        if (tab == MainTab.LIBRARY && _uiState.value.libStack.isEmpty() && (app.currentCreds != null || app.currentLan != null)) {
            openQuickFolder(if (!app.currentCreds?.audioFolderId.isNullOrBlank()) "audio" else "root")
        }
        if (tab == MainTab.CONTINUE || tab == MainTab.BOOKS) {
            rebuildStateLists()
        }
    }

    private fun enterWorkspaceAfterSignIn(creds: DriveCreds?) {
        val hasHistory = synchronized(app.syncStateLock) {
            app.syncState.items.isNotEmpty() || app.syncState.activeKindle != null
        }
        if (hasHistory) {
            _uiState.update { it.copy(activeTab = MainTab.CONTINUE, isSettingsOpen = false) }
            rebuildStateLists()
        } else {
            _uiState.update { it.copy(activeTab = MainTab.LIBRARY, isSettingsOpen = false) }
            openQuickFolder(if (!creds?.audioFolderId.isNullOrBlank()) "audio" else "root")
        }
    }

    fun selectSubTab(sub: PlayerSubTab) {
        _uiState.update { it.copy(subTab = sub) }
    }

    private fun computeCurrentStatsSummary(): ListeningStatsSummary {
        val (finCount, bmCount) = synchronized(app.syncStateLock) {
            app.syncState.finishedAudio.size to app.syncState.bookmarks.values.sumOf { it.size }
        }
        val stSnapshot = synchronized(app.statsLock) { app.listeningStats }
        return ListeningStatsManager.computeSummary(
            state = stSnapshot,
            dailyGoalMinutes = app.currentUserPrefs.dailyGoalMinutes,
            booksFinished = finCount,
            bookmarksCount = bmCount,
        )
    }

    private fun rebuildStateLists() {
        val stSnapshot = synchronized(app.syncStateLock) {
            val s = app.syncState
            val key = _uiState.value.activeKey
            val bms = if (key != null) s.bookmarks[key]?.toList().orEmpty() else emptyList()
            val fin = s.finishedAudio.keys.toSet()
            val recent = s.items.entries
                .map { it.value.copy(key = it.key) }
                .sortedByDescending { it.updatedAt }
            val ebooks = s.readingBooks.values.sortedByDescending { it.updatedAt }
            val queue = s.readingQueue.values.filter { it.queued }.sortedByDescending { it.updatedAt }
            val qIds = queue.map { it.id }.toSet()
            listOf(s.activeKindle, recent, bms, fin, ebooks, queue, qIds)
        }
        @Suppress("UNCHECKED_CAST")
        val kl = stSnapshot[0] as? ActiveKindleSession
        @Suppress("UNCHECKED_CAST")
        val recent = stSnapshot[1] as List<AudiobookRecord>
        @Suppress("UNCHECKED_CAST")
        val bms = stSnapshot[2] as List<AudioBookmark>
        @Suppress("UNCHECKED_CAST")
        val fin = stSnapshot[3] as Set<String>
        @Suppress("UNCHECKED_CAST")
        val ebooks = stSnapshot[4] as List<EbookProgressRecord>
        @Suppress("UNCHECKED_CAST")
        val queue = stSnapshot[5] as List<ReadingQueueItem>
        @Suppress("UNCHECKED_CAST")
        val qIds = stSnapshot[6] as Set<String>
        val lastMs = _uiState.value.lastSyncAtMillis
        val age = if (lastMs > 0L) "${((System.currentTimeMillis() - lastMs) / 1000L)}s ago" else "not yet this session"
        val statsSummary = computeCurrentStatsSummary()
        val modeDesc = if (app.currentCreds != null || app.currentLan != null) {
            val cloudLabel = app.currentCreds?.providerDisplayName() ?: "LAN"
            "Mode: " + (if (app.currentLan != null) "Kindle Wi-Fi + " else "") +
                cloudLabel + " · Last sync: $age"
        } else {
            "Not paired yet."
        }
        _uiState.update {
            it.copy(
                creds = app.currentCreds,
                savedAccounts = app.savedAccounts,
                lan = app.currentLan,
                kindleLive = kl,
                recentBooks = recent,
                bookmarks = bms,
                finishedIds = fin,
                readingBooks = ebooks,
                readingQueue = queue,
                queuedIds = qIds,
                offlineState = app.offlineDownloads.state.value,
                syncStatusText = modeDesc,
                listeningStats = statsSummary,
            )
        }
        PlayerWidgetProvider.updateAll(app)
    }

    // ---------------- Pairing & Auth ----------------

    fun handleQrOrLink(raw: String) {
        when (val parsed = PairingParser.parseQrOrLink(raw)) {
            is ParsedQrOrUrl.KindleLan -> {
                _uiState.update { it.copy(lanUrlInput = raw) }
                handleKindleLanQr(parsed.baseUrl, parsed.pin)
            }
            is ParsedQrOrUrl.DirectCreds -> {
                val cp = parsed.creds.cloudProvider()
                app.setCreds(parsed.creds)
                _uiState.update {
                    it.copy(
                        creds = parsed.creds,
                        savedAccounts = app.savedAccounts,
                        selectedLoginProvider = cp,
                        authModeTab = if (cp == CloudProvider.WEBDAV) "webdav" else parsed.creds.authMode,
                        clientIdInput = if (cp == CloudProvider.GDRIVE) parsed.creds.clientId else it.clientIdInput,
                        clientSecretInput = if (cp == CloudProvider.GDRIVE) parsed.creds.clientSecret else it.clientSecretInput,
                        dropboxAppKeyInput = if (cp == CloudProvider.DROPBOX) parsed.creds.clientId else it.dropboxAppKeyInput,
                        onedriveClientIdInput = if (cp == CloudProvider.ONEDRIVE) parsed.creds.clientId else it.onedriveClientIdInput,
                        webdavUrlInput = if (cp == CloudProvider.WEBDAV) parsed.creds.webdavUrl else it.webdavUrlInput,
                        webdavUserInput = if (cp == CloudProvider.WEBDAV) parsed.creds.webdavUsername else it.webdavUserInput,
                        webdavPassInput = if (cp == CloudProvider.WEBDAV) parsed.creds.webdavPassword else it.webdavPassInput,
                        apiKeyInput = parsed.creds.apiKey,
                        folderUrlInput = parsed.creds.rootFolderId,
                        libStack = emptyList(),
                        libSearchQuery = "",
                    )
                }
                rebuildStateLists()
                enterWorkspaceAfterSignIn(parsed.creds)
                viewModelScope.launch {
                    pushPendingKindleIfAny(parsed.creds, "${parsed.creds.providerDisplayName()} access configured on phone!")
                    syncAll(interactive = true)
                }
            }
            is ParsedQrOrUrl.ClientSecretOnly -> {
                if (parsed.clientType == "web") {
                    _uiState.update {
                        it.copy(
                            selectedLoginProvider = CloudProvider.GDRIVE,
                            authModeTab = "native_google",
                            webClientIdInput = parsed.clientId,
                            webClientSecretInput = parsed.clientSecret,
                        )
                    }
                    persistCurrentOAuthAppConfig()
                    showBanner("Loaded Web OAuth Client! Tap \"Log in with Google\" to pick your device account.")
                } else {
                    _uiState.update {
                        it.copy(
                            selectedLoginProvider = CloudProvider.GDRIVE,
                            authModeTab = "oauth",
                            clientIdInput = parsed.clientId,
                            clientSecretInput = parsed.clientSecret,
                        )
                    }
                    persistCurrentOAuthAppConfig()
                    showBanner("Loaded Desktop OAuth Client ID! Tap \"Log in via Browser\" in Settings.")
                }
            }
            null -> showBanner("Unrecognized QR code, URL, or JSON.", isError = true)
        }
    }

    fun pairFromUrlInput() {
        handleQrOrLink(_uiState.value.lanUrlInput)
    }

    private suspend fun pushPendingKindleIfAny(creds: DriveCreds, defaultBanner: String) {
        val pending = _uiState.value.pendingKindleSetupLan
        if (pending == null) {
            showBanner(defaultBanner)
            return
        }
        _uiState.update { it.copy(pendingKindleSetupLan = null) }
        runCatching {
            app.kindleLan.pushCredentialsToSetup(pending, creds)
        }.onSuccess {
            _uiState.update { it.copy(lastKindlePushedHost = pending.baseUrl, lanUrlInput = "") }
            showBanner("Kindle & phone linked! Your ${creds.providerDisplayName()} is opening on your Kindle now.")
        }.onFailure { e ->
            showBanner("Signed in on phone, but couldn't reach Kindle (${e.message}). Scan Kindle QR again to finish linking.", isError = true)
        }
    }

    private fun handleKindleLanQr(baseUrl: String, pin: String) {
        viewModelScope.launch {
            val lan = LanConfig(baseUrl, pin)
            // First check if this QR belongs to Kindle's Cloud Link / Setup Portal (8765-8775)
            val setupInfo = app.kindleLan.probeSetupInfo(lan)
            if (setupInfo != null) {
                val creds = app.currentCreds
                if (creds == null || !creds.hasValidAuth()) {
                    val hasWebClient = _uiState.value.webClientIdInput.isNotBlank() &&
                        _uiState.value.selectedLoginProvider == CloudProvider.GDRIVE
                    _uiState.update { st ->
                        st.copy(
                            pendingKindleSetupLan = lan,
                            pendingGoogleSignInTrigger = if (hasWebClient) st.pendingGoogleSignInTrigger + 1 else st.pendingGoogleSignInTrigger,
                        )
                    }
                    showBanner(
                        if (hasWebClient) {
                            "Kindle found! Choose your cloud account to link your Kindle automatically."
                        } else {
                            "Kindle found and queued! Sign in to a cloud service below and Kindle will link automatically."
                        },
                        isError = false,
                    )
                    return@launch
                }
                _uiState.update { it.copy(pendingKindleSetupLan = null) }
                runCatching {
                    app.kindleLan.pushCredentialsToSetup(lan, creds)
                }.onSuccess {
                    _uiState.update { it.copy(lastKindlePushedHost = baseUrl, lanUrlInput = "", isSettingsOpen = false) }
                    showBanner("Kindle linked! Your ${creds.providerDisplayName()} is opening on your Kindle now.")
                    syncAll(interactive = false)
                }.onFailure { e ->
                    showBanner("Failed to send credentials to Kindle: ${e.message}", isError = true)
                }
                return@launch
            }

            // Otherwise treat as Kindle Phone Companion (8776-8786) for audio streaming & 2-way sync
            runCatching {
                val pairResp = app.kindleLan.fetchPairing(lan)
                val stateJson = app.kindleLan.fetchState(lan, pullCloud = true)
                app.setLan(lan)
                if (app.currentCreds?.hasValidAuth() != true && pairResp.pairing != null && pairResp.pairing.hasValidAuth()) {
                    app.setCreds(pairResp.pairing)
                }
                synchronized(app.syncStateLock) {
                    SyncEngine.mergeRemoteJson(app.syncState, stateJson)
                    SyncEngine.mergeReadingAndQueue(app.syncState, stateJson)
                }
                SyncEngine.mergeListeningStatsFromJson(app.listeningStats, stateJson)?.let {
                    app.mergeListeningStats(it)
                }
                app.persistSyncState()
                rebuildStateLists()
                _uiState.update {
                    it.copy(
                        activeTab = MainTab.CONTINUE,
                        isSettingsOpen = false,
                        lan = lan,
                        creds = app.currentCreds,
                        savedAccounts = app.savedAccounts,
                    )
                }
                showBanner("Paired with Kindle Wi-Fi Companion!")
            }.onFailure { e ->
                showBanner("Could not connect to Kindle: ${e.message}", isError = true)
            }
        }
    }

    fun pushCurrentCredsToKindleUrl() {
        val raw = _uiState.value.lanUrlInput.trim()
        if (raw.isBlank()) {
            showBanner("Scan the Kindle Setup QR or enter its URL first.", isError = true)
            return
        }
        handleQrOrLink(raw)
    }

    fun importAuthJsonUri(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val raw = app.contentResolver.openInputStream(uri)?.use {
                    BufferedReader(InputStreamReader(it, StandardCharsets.UTF_8)).readText()
                } ?: error("Cannot read selected file")
                withContext(Dispatchers.Main) {
                    handleQrOrLink(raw)
                }
            }.onFailure { e ->
                withContext(Dispatchers.Main) {
                    showBanner("Invalid JSON file: ${e.message}", isError = true)
                }
            }
        }
    }

    private fun persistCurrentOAuthAppConfig() {
        val st = _uiState.value
        app.prefsStore.saveOAuthAppConfig(
            com.gdrivestream.audio.data.OAuthAppConfig(
                webClientId = st.webClientIdInput,
                webClientSecret = st.webClientSecretInput,
                tokenProxyUrl = st.tokenProxyUrlInput,
                desktopClientId = st.clientIdInput,
                desktopClientSecret = st.clientSecretInput,
                dropboxAppKey = st.dropboxAppKeyInput,
                onedriveClientId = st.onedriveClientIdInput,
            )
        )
    }

    fun updateOAuthInputs(
        authModeTab: String? = null,
        webClientId: String? = null,
        webClientSecret: String? = null,
        tokenProxyUrl: String? = null,
        clientId: String? = null,
        clientSecret: String? = null,
        dropboxAppKey: String? = null,
        onedriveClientId: String? = null,
        webdavUrl: String? = null,
        webdavUser: String? = null,
        webdavPass: String? = null,
        selectedLoginProvider: CloudProvider? = null,
        apiKey: String? = null,
        folderUrl: String? = null,
        lanUrl: String? = null,
        callbackUrl: String? = null,
    ) {
        _uiState.update { st ->
            val nextProv = selectedLoginProvider ?: st.selectedLoginProvider
            val nextFolder = if (folderUrl != null) {
                folderUrl
            } else if (selectedLoginProvider != null && (
                    st.folderUrlInput.isBlank() ||
                        st.folderUrlInput == CloudProvider.GDRIVE.defaultRootId ||
                        st.folderUrlInput == CloudProvider.DROPBOX.defaultRootId ||
                        st.folderUrlInput == CloudProvider.ONEDRIVE.defaultRootId ||
                        st.folderUrlInput == CloudProvider.WEBDAV.defaultRootId
                    )
            ) {
                nextProv.defaultRootId
            } else {
                st.folderUrlInput
            }
            st.copy(
                selectedLoginProvider = nextProv,
                authModeTab = authModeTab ?: st.authModeTab,
                webClientIdInput = webClientId ?: st.webClientIdInput,
                webClientSecretInput = webClientSecret ?: st.webClientSecretInput,
                tokenProxyUrlInput = tokenProxyUrl ?: st.tokenProxyUrlInput,
                clientIdInput = clientId ?: st.clientIdInput,
                clientSecretInput = clientSecret ?: st.clientSecretInput,
                dropboxAppKeyInput = dropboxAppKey ?: st.dropboxAppKeyInput,
                onedriveClientIdInput = onedriveClientId ?: st.onedriveClientIdInput,
                webdavUrlInput = webdavUrl ?: st.webdavUrlInput,
                webdavUserInput = webdavUser ?: st.webdavUserInput,
                webdavPassInput = webdavPass ?: st.webdavPassInput,
                apiKeyInput = apiKey ?: st.apiKeyInput,
                folderUrlInput = nextFolder,
                lanUrlInput = lanUrl ?: st.lanUrlInput,
                callbackUrlInput = callbackUrl ?: st.callbackUrlInput,
            )
        }
        if (webClientId != null || webClientSecret != null || tokenProxyUrl != null ||
            clientId != null || clientSecret != null || dropboxAppKey != null || onedriveClientId != null
        ) {
            persistCurrentOAuthAppConfig()
        }
    }

    fun switchCloudAccount(accountId: String) {
        val target = app.switchAccount(accountId) ?: return
        val cp = target.cloudProvider()
        _uiState.update { st ->
            st.copy(
                creds = target,
                savedAccounts = app.savedAccounts,
                selectedLoginProvider = cp,
                authModeTab = if (cp == CloudProvider.WEBDAV) "webdav" else target.authMode,
                folderUrlInput = target.rootFolderId,
                webdavUrlInput = target.webdavUrl,
                webdavUserInput = target.webdavUsername,
                webdavPassInput = target.webdavPassword,
                libStack = emptyList(),
                libSearchQuery = "",
                libItems = emptyList(),
            )
        }
        rebuildStateLists()
        if (_uiState.value.activeTab == MainTab.LIBRARY) {
            openQuickFolder(if (!target.audioFolderId.isNullOrBlank()) "audio" else "root")
        }
        showBanner("Switched source to ${target.accountDisplayTitle()}")
        syncAll(interactive = false)
    }

    fun removeCloudAccount(accountId: String) {
        val next = app.removeAccount(accountId)
        if (next == null) {
            mediaController?.let { ctrl ->
                runCatching {
                    ctrl.stop()
                    ctrl.clearMediaItems()
                }
            }
            app.activeSessionMeta = null
        }
        val cp = next?.cloudProvider() ?: CloudProvider.GDRIVE
        _uiState.update { st ->
            st.copy(
                creds = next,
                savedAccounts = app.savedAccounts,
                selectedLoginProvider = cp,
                folderUrlInput = next?.rootFolderId ?: cp.defaultRootId,
                activeKey = if (next == null) null else st.activeKey,
                activeFolderId = if (next == null) null else st.activeFolderId,
                activeTitle = if (next == null) "" else st.activeTitle,
                playlist = if (next == null) emptyList() else st.playlist,
                currentTrackIndex = if (next == null) 0 else st.currentTrackIndex,
                isPlaying = if (next == null) false else st.isPlaying,
                positionMs = if (next == null) 0L else st.positionMs,
                durationMs = if (next == null) 0L else st.durationMs,
                libStack = emptyList(),
                libSearchQuery = "",
                libItems = emptyList(),
            )
        }
        rebuildStateLists()
        if (next != null) {
            if (_uiState.value.activeTab == MainTab.LIBRARY) {
                openQuickFolder(if (!next.audioFolderId.isNullOrBlank()) "audio" else "root")
            }
            showBanner("Removed account. Switched to ${next.accountDisplayTitle()}")
        } else {
            showBanner("Signed out.")
        }
    }

    fun connectWebDav(
        url: String = _uiState.value.webdavUrlInput,
        username: String = _uiState.value.webdavUserInput,
        password: String = _uiState.value.webdavPassInput,
        rootPath: String = _uiState.value.folderUrlInput,
        profileName: String = "",
    ) {
        val cleanUrl = DriveCreds.normalizeWebDavUrl(url)
        if (!cleanUrl.startsWith("http://", ignoreCase = true) && !cleanUrl.startsWith("https://", ignoreCase = true)) {
            showBanner("Enter a full WebDAV URL starting with https:// or http://", isError = true)
            return
        }
        val parsedRoot = PairingParser.parseRootFolderForProvider(CloudProvider.WEBDAV, rootPath) ?: "/"
        val rootName = if (parsedRoot == "/") "WebDAV" else parsedRoot.substringAfterLast('/').ifBlank { "WebDAV" }
        val creds = DriveCreds(
            provider = CloudProvider.WEBDAV.id,
            authMode = "webdav",
            profileName = profileName.trim(),
            webdavUrl = cleanUrl,
            webdavUsername = username.trim(),
            webdavPassword = password,
            rootFolderId = parsedRoot,
            rootFolderName = rootName,
            syncProgressToDrive = true,
        )
        viewModelScope.launch {
            showBanner("Testing WebDAV connection…")
            runCatching {
                withContext(Dispatchers.IO) {
                    CloudProviders.webdavListFolder(
                        http = app.apiHttpClient,
                        creds = creds,
                        folderId = parsedRoot,
                        searchQuery = "",
                    )
                }
            }.onSuccess {
                app.setCreds(creds)
                _uiState.update {
                    it.copy(
                        creds = creds,
                        savedAccounts = app.savedAccounts,
                        selectedLoginProvider = CloudProvider.WEBDAV,
                        authModeTab = "webdav",
                        webdavUrlInput = cleanUrl,
                        webdavUserInput = username.trim(),
                        webdavPassInput = password,
                        folderUrlInput = parsedRoot,
                        libStack = emptyList(),
                        libSearchQuery = "",
                    )
                }
                rebuildStateLists()
                enterWorkspaceAfterSignIn(creds)
                pushPendingKindleIfAny(creds, "WebDAV connected!")
                syncAll(interactive = false)
            }.onFailure { e ->
                showBanner("WebDAV connection failed: ${e.message}", isError = true)
            }
        }
    }

    fun handleNativeGoogleAuthResult(serverAuthCode: String?, accessToken: String?) {
        val webCid = _uiState.value.webClientIdInput.trim()
        val webSec = _uiState.value.webClientSecretInput.trim()
        val proxyUrl = _uiState.value.tokenProxyUrlInput.trim()
        val folderId = PairingParser.parseDriveFolderId(_uiState.value.folderUrlInput) ?: "root"

        viewModelScope.launch {
            if (!serverAuthCode.isNullOrBlank()) {
                runCatching {
                    val baseCreds = app.driveApi.exchangeServerAuthCode(
                        webClientId = webCid,
                        webClientSecret = webSec,
                        serverAuthCode = serverAuthCode,
                        tokenProxyUrl = proxyUrl,
                    )
                    val creds = baseCreds.copy(
                        provider = CloudProvider.GDRIVE.id,
                        rootFolderId = folderId,
                        rootFolderName = if (folderId == "root") "My Drive" else "Linked Folder",
                    )
                    app.setCreds(creds)
                    persistCurrentOAuthAppConfig()
                    _uiState.update {
                        it.copy(
                            creds = creds,
                            savedAccounts = app.savedAccounts,
                            selectedLoginProvider = CloudProvider.GDRIVE,
                            folderUrlInput = folderId,
                            libStack = emptyList(),
                            libSearchQuery = "",
                        )
                    }
                    rebuildStateLists()
                    enterWorkspaceAfterSignIn(creds)
                    pushPendingKindleIfAny(
                        creds,
                        "Signed in with Google! Tap ☰ → Scan Kindle QR anytime to link your Kindle.",
                    )
                    syncAll(interactive = false)
                }.onFailure { e ->
                    showBanner("Google Sign-In token exchange failed: ${e.message}", isError = true)
                }
            } else if (!accessToken.isNullOrBlank()) {
                val now = System.currentTimeMillis() / 1000L
                val creds = DriveCreds(
                    provider = CloudProvider.GDRIVE.id,
                    authMode = "oauth",
                    clientId = webCid,
                    clientSecret = webSec,
                    accessToken = accessToken,
                    tokenExpiresAt = now + 3300L,
                    rootFolderId = folderId,
                    rootFolderName = if (folderId == "root") "My Drive" else "Linked Folder",
                    syncProgressToDrive = true,
                )
                app.setCreds(creds)
                _uiState.update {
                    it.copy(
                        creds = creds,
                        savedAccounts = app.savedAccounts,
                        selectedLoginProvider = CloudProvider.GDRIVE,
                        folderUrlInput = folderId,
                        libStack = emptyList(),
                        libSearchQuery = "",
                    )
                }
                rebuildStateLists()
                enterWorkspaceAfterSignIn(creds)
                pushPendingKindleIfAny(
                    creds,
                    "Signed in (short-lived token). Add Web Client Secret for offline Kindle refresh.",
                )
            } else {
                showBanner("Google did not return an authorization code.", isError = true)
            }
        }
    }

    fun saveApiKeyCredentials() {
        val key = _uiState.value.apiKeyInput.trim()
        val folderId = PairingParser.parseDriveFolderId(_uiState.value.folderUrlInput)
        if (key.isBlank()) {
            showBanner("Enter a Google API Key (AIza...).", isError = true)
            return
        }
        if (folderId == null || folderId == "root") {
            showBanner("Shared Folder mode requires a specific Google Drive Folder URL or ID.", isError = true)
            return
        }
        val creds = DriveCreds(
            provider = CloudProvider.GDRIVE.id,
            authMode = "api_key",
            apiKey = key,
            rootFolderId = folderId,
            rootFolderName = "Shared Folder",
            syncProgressToDrive = false,
        )
        app.setCreds(creds)
        _uiState.update {
            it.copy(
                creds = creds,
                savedAccounts = app.savedAccounts,
                selectedLoginProvider = CloudProvider.GDRIVE,
                folderUrlInput = folderId,
                libStack = emptyList(),
                libSearchQuery = "",
            )
        }
        rebuildStateLists()
        enterWorkspaceAfterSignIn(creds)
        viewModelScope.launch {
            pushPendingKindleIfAny(
                creds,
                "Shared Folder connected!",
            )
        }
    }

    fun applyFolderScopeUpdate() {
        val creds = app.currentCreds ?: return
        val cp = creds.cloudProvider()
        val folderId = PairingParser.parseRootFolderForProvider(cp, _uiState.value.folderUrlInput)
        if (folderId == null) {
            showBanner("Invalid ${cp.displayName} folder URL or path.", isError = true)
            return
        }
        if (cp == CloudProvider.GDRIVE && creds.authMode == "api_key" && folderId == "root") {
            showBanner("Shared Folder mode requires a specific folder URL or ID.", isError = true)
            return
        }
        val rootName = when {
            folderId == cp.defaultRootId -> cp.defaultRootName
            cp == CloudProvider.DROPBOX || cp == CloudProvider.WEBDAV -> folderId.substringAfterLast('/').ifBlank { cp.defaultRootName }
            else -> "Linked Folder"
        }
        val updated = creds.copy(
            rootFolderId = folderId,
            rootFolderName = rootName,
        )
        app.setCreds(updated)
        _uiState.update {
            it.copy(
                creds = updated,
                savedAccounts = app.savedAccounts,
                folderUrlInput = folderId,
                libStack = emptyList(),
            )
        }
        showBanner("Root folder updated to: ${updated.rootFolderName}")
        if (_uiState.value.activeTab == MainTab.LIBRARY) {
            openQuickFolder("root")
        }
    }

    /** Starts a local 127.0.0.1 loopback server to capture OAuth redirect cleanly, and returns Consent URL. */
    fun prepareOAuthConsentUrl(provider: CloudProvider = CloudProvider.GDRIVE): String? {
        val st = _uiState.value
        val cid = when (provider) {
            CloudProvider.DROPBOX -> st.dropboxAppKeyInput.trim()
            CloudProvider.ONEDRIVE -> st.onedriveClientIdInput.trim()
            else -> st.clientIdInput.trim()
        }
        if (cid.isBlank()) {
            val what = when (provider) {
                CloudProvider.DROPBOX -> "Enter your Dropbox App Key first."
                CloudProvider.ONEDRIVE -> "Enter your OneDrive Application (client) ID first."
                else -> "Import client_secret_*.json or enter your OAuth Client ID first."
            }
            showBanner(what, isError = true)
            return null
        }
        runCatching { oauthServerSocket?.close() }
        val server = runCatching { ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")) }.getOrNull()
        val redirectUri = if (server != null) {
            oauthServerSocket = server
            listenForOAuthCallback(server)
            "http://127.0.0.1:${server.localPort}/callback"
        } else {
            "http://127.0.0.1:1/callback"
        }
        pendingOAuthProvider = provider
        pendingOAuthVerifier = DriveApiClient.generatePkceVerifier()
        pendingOAuthRedirectUri = redirectUri
        val challenge = DriveApiClient.pkceChallengeS256(pendingOAuthVerifier)
        showBanner("Approve ${provider.displayName} access, then return here.")
        return CloudProviders.buildConsentUrl(provider, cid, redirectUri, challenge)
    }

    private fun listenForOAuthCallback(server: ServerSocket) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                server.soTimeout = 180_000
                server.accept().use { client ->
                    client.soTimeout = 5000
                    val reader = BufferedReader(InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8))
                    val reqLine = reader.readLine().orEmpty()
                    val path = reqLine.split(' ').getOrNull(1).orEmpty()
                    val code = PairingParser.extractOAuthCode(path)
                    val html = if (!code.isNullOrBlank()) {
                        "<html><body style='font-family:sans-serif;background:#0f1116;color:#f3f4f6;text-align:center;padding:40px'><h2>Sign-In Complete</h2><p>Return to GDriveStream Audio to continue.</p></body></html>"
                    } else {
                        "<html><body style='font-family:sans-serif;background:#0f1116;color:#fecaca;text-align:center;padding:40px'><h2>Sign-In Cancelled</h2><p>No authorization code was received.</p></body></html>"
                    }
                    val resp = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${html.toByteArray().size}\r\nConnection: close\r\n\r\n$html"
                    client.getOutputStream().write(resp.toByteArray(StandardCharsets.UTF_8))
                    client.getOutputStream().flush()
                    if (!code.isNullOrBlank()) {
                        withContext(Dispatchers.Main) {
                            completeOAuthWithCode(code)
                        }
                    }
                }
            }
            runCatching { server.close() }
        }
    }

    fun finishManualOAuth() {
        val code = PairingParser.extractOAuthCode(_uiState.value.callbackUrlInput)
        if (code.isNullOrBlank()) {
            showBanner("Paste redirected callback URL first.", isError = true)
            return
        }
        completeOAuthWithCode(code)
    }

    private fun completeOAuthWithCode(code: String) {
        val provider = pendingOAuthProvider
        val st = _uiState.value
        val cid = when (provider) {
            CloudProvider.DROPBOX -> st.dropboxAppKeyInput.trim()
            CloudProvider.ONEDRIVE -> st.onedriveClientIdInput.trim()
            else -> st.clientIdInput.trim()
        }
        val csec = if (provider == CloudProvider.GDRIVE) st.clientSecretInput.trim() else ""
        val rawFolderInput = if (st.selectedLoginProvider == provider) st.folderUrlInput else provider.defaultRootId
        val folderId = PairingParser.parseRootFolderForProvider(provider, rawFolderInput) ?: provider.defaultRootId
        val folderName = when {
            folderId == provider.defaultRootId -> provider.defaultRootName
            provider == CloudProvider.DROPBOX -> folderId.substringAfterLast('/').ifBlank { provider.defaultRootName }
            else -> "Linked Folder"
        }
        val redirect = pendingOAuthRedirectUri.ifBlank { "http://127.0.0.1:1/callback" }
        viewModelScope.launch {
            runCatching {
                val baseCreds = app.driveApi.exchangeOAuthCode(
                    clientId = cid,
                    clientSecret = csec,
                    code = code,
                    codeVerifier = pendingOAuthVerifier,
                    redirectUri = redirect,
                    provider = provider,
                )
                val creds = baseCreds.copy(
                    provider = provider.id,
                    rootFolderId = folderId,
                    rootFolderName = folderName,
                )
                app.setCreds(creds)
                persistCurrentOAuthAppConfig()
                _uiState.update {
                    it.copy(
                        creds = creds,
                        savedAccounts = app.savedAccounts,
                        selectedLoginProvider = provider,
                        folderUrlInput = folderId,
                        callbackUrlInput = "",
                        libStack = emptyList(),
                        libSearchQuery = "",
                    )
                }
                rebuildStateLists()
                enterWorkspaceAfterSignIn(creds)
                pushPendingKindleIfAny(
                    creds,
                    "Signed in to ${provider.displayName}!",
                )
                syncAll(interactive = false)
            }.onFailure { e ->
                showBanner("${provider.displayName} sign-in failed: ${e.message}", isError = true)
            }
        }
    }

    fun clearCredentials() {
        mediaController?.let { ctrl ->
            runCatching {
                ctrl.stop()
                ctrl.clearMediaItems()
            }
        }
        app.activeSessionMeta = null
        app.setCreds(null)
        app.setLan(null)
        _uiState.update {
            it.copy(
                creds = null,
                savedAccounts = emptyList(),
                lan = null,
                selectedLoginProvider = CloudProvider.GDRIVE,
                folderUrlInput = CloudProvider.GDRIVE.defaultRootId,
                isPlayerOpen = false,
                isSettingsOpen = false,
                activeTab = MainTab.CONTINUE,
                activeKey = null,
                activeFolderId = null,
                activeTitle = "",
                playlist = emptyList(),
                currentTrackIndex = 0,
                isPlaying = false,
                positionMs = 0L,
                durationMs = 0L,
                chapters = emptyList(),
                lastKindlePushedHost = null,
                pendingKindleSetupLan = null,
                libStack = emptyList(),
                libSearchQuery = "",
                libItems = emptyList(),
            )
        }
        rebuildStateLists()
        showBanner("Signed out.")
    }

    fun setSkipSeconds(sec: Int) {
        val updated = app.currentUserPrefs.copy(skipSeconds = sec)
        app.setUserPrefs(updated)
        _uiState.update { it.copy(prefs = updated) }
        mediaController?.sendCustomCommand(SessionCommand(PlaybackService.CMD_REFRESH_LAYOUT, Bundle.EMPTY), Bundle.EMPTY)
    }

    fun setSmartRewind(enabled: Boolean) {
        val updated = app.currentUserPrefs.copy(smartRewind = enabled)
        app.setUserPrefs(updated)
        _uiState.update { it.copy(prefs = updated) }
    }

    fun setDailyGoalMinutes(minutes: Int) {
        val clamped = minutes.coerceIn(5, 360)
        val updated = app.currentUserPrefs.copy(dailyGoalMinutes = clamped)
        app.setUserPrefs(updated)
        _uiState.update {
            it.copy(
                prefs = updated,
                listeningStats = computeCurrentStatsSummary(),
            )
        }
    }

    fun setBoostDb(db: Int) {
        val clamped = db.coerceIn(0, 12)
        val updated = app.currentUserPrefs.copy(boostDb = clamped)
        app.setUserPrefs(updated)
        _uiState.update { it.copy(prefs = updated) }
        PlaybackService.activeInstance?.applyAudioEffects(forceRecreate = false)
        showBanner(if (clamped == 0) "Voice Boost off" else "Voice Boost: +${clamped} dB")
    }

    fun setSkipSilence(enabled: Boolean) {
        val updated = app.currentUserPrefs.copy(skipSilence = enabled)
        app.setUserPrefs(updated)
        _uiState.update { it.copy(prefs = updated) }
        PlaybackService.activeInstance?.applyAudioEffects(forceRecreate = false)
        showBanner(if (enabled) "Skip Silence enabled" else "Skip Silence disabled")
    }

    fun setOfflineWifiOnly(enabled: Boolean) {
        val updated = app.currentUserPrefs.copy(offlineWifiOnly = enabled)
        app.setUserPrefs(updated)
        _uiState.update { it.copy(prefs = updated) }
    }

    fun setAutoDeleteOfflineOnFinish(enabled: Boolean) {
        val updated = app.currentUserPrefs.copy(autoDeleteOfflineOnFinish = enabled)
        app.setUserPrefs(updated)
        _uiState.update { it.copy(prefs = updated) }
    }

    fun setAutoFetchCovers(enabled: Boolean) {
        val updated = app.currentUserPrefs.copy(autoFetchCovers = enabled)
        app.setUserPrefs(updated)
        _uiState.update { it.copy(prefs = updated) }
    }

    fun setThemeMode(mode: ThemeMode) {
        val updated = app.currentUserPrefs.copy(themeMode = mode.id)
        app.setUserPrefs(updated)
        _uiState.update { it.copy(prefs = updated) }
    }

    fun setShakeToExtendSleep(enabled: Boolean) {
        val updated = app.currentUserPrefs.copy(shakeToExtendSleep = enabled)
        app.setUserPrefs(updated)
        _uiState.update { it.copy(prefs = updated) }
    }

    fun clearCoverCache() {
        val freed = app.coverArt.clearCache()
        PlayerWidgetProvider.updateAll(app)
        showBanner("Cleared cover cache (${NaturalSort.formatBytes(freed)} freed).")
    }

    fun downloadActiveAudiobook() {
        val st = _uiState.value
        val key = st.activeKey ?: return
        if (st.playlist.isEmpty()) return
        enqueueOfflineBook(
            key = key,
            title = st.activeTitle.ifBlank { st.playlist.first().name },
            kind = st.activeKind,
            folderId = st.activeFolderId,
            tracks = st.playlist,
        )
    }

    fun downloadCurrentFolderAudiobook() {
        val st = _uiState.value
        val top = st.libStack.lastOrNull() ?: return
        val tracks = st.libItems.filter { it.isAudio }.sortedWith { a, b -> NaturalSort.compare(a.name, b.name) }
        if (tracks.isEmpty()) {
            showBanner("No audio tracks in this folder.", isError = true)
            return
        }
        enqueueOfflineBook(
            key = top.id,
            title = top.name,
            kind = "folder",
            folderId = top.id,
            tracks = tracks,
        )
    }

    fun downloadFolderItem(folder: DriveItem) {
        viewModelScope.launch {
            runCatching {
                val lan = app.currentLan
                val tracks = if (lan != null) {
                    app.kindleLan.listFolder(lan, folder.id).filter { it.isAudio }
                        .sortedWith { a, b -> NaturalSort.compare(a.name, b.name) }
                } else {
                    app.driveApi.listAudioInFolder(folder.id)
                }
                if (tracks.isEmpty()) {
                    showBanner("No audio files inside ${folder.name}.", isError = true)
                    return@runCatching
                }
                enqueueOfflineBook(
                    key = folder.id,
                    title = folder.name,
                    kind = "folder",
                    folderId = folder.id,
                    tracks = tracks,
                )
            }.onFailure { e ->
                showBanner("Could not inspect folder: ${e.message}", isError = true)
            }
        }
    }

    fun downloadSingleItem(item: DriveItem) {
        enqueueOfflineBook(
            key = item.id,
            title = item.name,
            kind = "file",
            folderId = null,
            tracks = listOf(item),
        )
    }

    fun downloadRecentBook(rec: AudiobookRecord) {
        viewModelScope.launch {
            runCatching {
                val lan = app.currentLan
                val tracks = if (rec.kind == "folder" && !rec.folderId.isNullOrBlank()) {
                    if (lan != null) {
                        app.kindleLan.listFolder(lan, rec.folderId).filter { it.isAudio }
                            .sortedWith { a, b -> NaturalSort.compare(a.name, b.name) }
                    } else {
                        app.driveApi.listAudioInFolder(rec.folderId)
                    }
                } else if (rec.trackId.isNotBlank()) {
                    listOf(DriveItem(id = rec.trackId, name = rec.trackName.ifBlank { rec.title }, isAudio = true))
                } else {
                    emptyList()
                }
                if (tracks.isEmpty()) {
                    showBanner("No tracks found to download.", isError = true)
                    return@runCatching
                }
                enqueueOfflineBook(
                    key = rec.key,
                    title = rec.title.ifBlank { rec.trackName },
                    kind = rec.kind,
                    folderId = rec.folderId,
                    tracks = tracks,
                )
            }.onFailure { e ->
                showBanner("Download error: ${e.message}", isError = true)
            }
        }
    }

    private fun enqueueOfflineBook(
        key: String,
        title: String,
        kind: String,
        folderId: String?,
        tracks: List<DriveItem>,
    ) {
        val enqueued = app.offlineDownloads.enqueueDownload(
            key = key,
            title = title,
            kind = kind,
            folderId = folderId,
            tracks = tracks,
            onError = { msg -> showBanner(msg, isError = true) },
        )
        if (enqueued) {
            showBanner("Downloading \"$title\" (${tracks.size} track${if (tracks.size == 1) "" else "s"}) for offline use.")
        }
    }

    fun cancelOfflineDownload(key: String) {
        app.offlineDownloads.cancelDownload(key)
        showBanner("Download cancelled.")
    }

    fun removeOfflineBook(key: String) {
        val freed = app.offlineDownloads.removeBook(key)
        showBanner("Removed offline files (${NaturalSort.formatBytes(freed)} freed).")
    }

    fun clearAllOfflineBooks() {
        val freed = app.offlineDownloads.clearAll()
        showBanner("Cleared all offline downloads (${NaturalSort.formatBytes(freed)} freed).")
    }

    fun resumeOfflineBook(book: OfflineBookRecord) {
        val tracks = book.tracks.mapNotNull { ot ->
            val file = File(ot.localPath)
            if (!file.exists() || file.length() <= 0L) null
            else DriveItem(
                id = ot.id,
                name = ot.name,
                mimeType = ot.mimeType,
                size = file.length(),
                isFolder = false,
                isAudio = true,
                ext = ot.ext,
                localUri = Uri.fromFile(file).toString(),
            )
        }
        if (tracks.isEmpty()) {
            showBanner("Offline files no longer exist on storage.", isError = true)
            app.offlineDownloads.removeBook(book.key)
            return
        }
        val saved = synchronized(app.syncStateLock) { app.syncState.items[book.key] }
        startAudiobook(
            key = book.key,
            kind = book.kind,
            folderId = book.folderId,
            title = book.title,
            tracks = tracks,
            trackIndex0 = ((saved?.trackIndex ?: 1) - 1).coerceIn(0, tracks.lastIndex),
            startSeconds = maxOf(0L, (saved?.posSeconds ?: 0L) - 5L),
            speed = saved?.speed ?: 1.0,
            askResume = false,
        )
    }

    fun toggleReadingQueue(id: String, title: String, kind: String = "ebook", ext: String = "") {
        val added = synchronized(app.syncStateLock) {
            val prev = app.syncState.readingQueue[id]
            val nowQueued = !(prev?.queued == true)
            app.syncState.readingQueue[id] = ReadingQueueItem(
                id = id,
                title = title.ifBlank { prev?.title ?: id },
                kind = kind,
                ext = ext.ifBlank { prev?.ext ?: "" },
                queued = nowQueued,
                updatedAt = System.currentTimeMillis() / 1000L,
                device = "android",
            )
            nowQueued
        }
        app.persistSyncState()
        rebuildStateLists()
        syncAll(interactive = false)
        showBanner(if (added) "Added \"$title\" to Reading Queue" else "Removed \"$title\" from Reading Queue")
    }

    fun buildEbookHighlightsMarkdown(rec: EbookProgressRecord): String =
        SyncEngine.buildEbookHighlightsMarkdown(rec)

    data class DiagnosticCheck(
        val label: String,
        val ok: Boolean,
        val detail: String,
    )

    fun runSelfDiagnostics(): Pair<String, List<DiagnosticCheck>> {
        val creds = app.currentCreds
        val lan = app.currentLan
        val off = _uiState.value.offlineState
        val prefs = _uiState.value.prefs
        val freeBytes = runCatching { app.filesDir.usableSpace }.getOrDefault(0L)
        val hasNotifPerm = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            androidx.core.content.ContextCompat.checkSelfPermission(
                app,
                android.Manifest.permission.POST_NOTIFICATIONS,
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        } else true
        val enhancerSupported = runCatching {
            android.media.audiofx.LoudnessEnhancer(0).also { it.release() }
            true
        }.getOrElse {
            // Audio session 0 may fail on some HALs even when real ExoPlayer session works
            android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O
        }

        val checks = listOf(
            DiagnosticCheck(
                label = "Cloud Account Credentials",
                ok = creds?.hasValidAuth() == true,
                detail = if (creds?.hasValidAuth() == true) {
                    "${creds.providerDisplayName()} (${creds.authMode}) · Root: ${creds.rootFolderName}"
                } else "No cloud credentials configured.",
            ),
            DiagnosticCheck(
                label = "Kindle Wi-Fi Companion Link",
                ok = lan != null,
                detail = lan?.baseUrl ?: "Not linked on LAN (Cloud AppData sync still works).",
            ),
            DiagnosticCheck(
                label = "Offline Storage & Cache",
                ok = freeBytes > 50L * 1024L * 1024L,
                detail = "${off.books.size} offline book(s) (${com.gdrivestream.audio.data.NaturalSort.formatBytes(off.totalStorageBytes)}) · Free: ${com.gdrivestream.audio.data.NaturalSort.formatBytes(freeBytes)}",
            ),
            DiagnosticCheck(
                label = "Media Notification Permission",
                ok = hasNotifPerm,
                detail = if (hasNotifPerm) "Granted (lock-screen & widget controls active)" else "Denied — grant notification permission in Android Settings.",
            ),
            DiagnosticCheck(
                label = "Audio Effects (Boost & Silence Skip)",
                ok = enhancerSupported,
                detail = "Boost: +${prefs.boostDb}dB · Skip silence: ${if (prefs.skipSilence) "ON" else "OFF"}",
            ),
            DiagnosticCheck(
                label = "Auto Cover Lookup",
                ok = true,
                detail = if (prefs.autoFetchCovers) "Enabled (embedded -> folder -> LAN -> iTunes -> Open Library)" else "Local/embedded only",
            ),
        )
        val okCount = checks.count { it.ok }
        val report = buildString {
            append("# GDriveStream Android Self-Diagnostics (Redacted)\n")
            append("Version: ").append(com.gdrivestream.audio.BuildConfig.VERSION_NAME)
                .append(" (").append(com.gdrivestream.audio.BuildConfig.VERSION_CODE).append(")\n")
            append("Score: ").append(okCount).append(" / ").append(checks.size).append(" checks ready\n\n")
            checks.forEach { c ->
                append(if (c.ok) "- [OK] " else "- [WARN] ")
                    .append("**").append(c.label).append("** — ")
                    .append(c.detail).append("\n")
            }
            append("\n_No OAuth tokens, API keys, or passwords are included._")
        }
        return report to checks
    }

    // ---------------- Sync ----------------

    fun syncAll(interactive: Boolean) {
        if (app.currentLan == null && app.currentCreds == null) return
        if (_uiState.value.isSyncing && !interactive) return
        snapshotCurrentPlayback()
        _uiState.update { it.copy(isSyncing = true) }
        viewModelScope.launch {
            runCatching {
                val stateCopy = synchronized(app.syncStateLock) { app.syncState }
                val res = app.syncEngine.syncAll(
                    state = stateCopy,
                    lan = app.currentLan,
                    creds = app.currentCreds,
                    activeKey = _uiState.value.activeKey,
                    listeningStats = app.listeningStats,
                    dailyGoalMinutes = app.currentUserPrefs.dailyGoalMinutes,
                )
                res.mergedListeningStats?.let { app.mergeListeningStats(it) }
                app.persistSyncState()
                _uiState.update { it.copy(lastSyncAtMillis = res.syncedAtMillis, isSyncing = false) }
                rebuildStateLists()
                if (interactive) showBanner("Synced cleanly via ${res.viaLabel}.")
            }.onFailure { e ->
                _uiState.update { it.copy(isSyncing = false) }
                if (interactive) showBanner("Sync note: ${e.message}", isError = true)
            }
        }
    }

    private fun snapshotCurrentPlayback() {
        val st = _uiState.value
        val key = st.activeKey ?: return
        val tr = st.playlist.getOrNull(st.currentTrackIndex) ?: return
        val ctrl = mediaController
        val posSec = ((ctrl?.currentPosition ?: st.positionMs) / 1000L).coerceAtLeast(0L)
        val durSec = (ctrl?.duration ?: st.durationMs).takeIf { it > 0L }?.div(1000L)
        val rec = AudiobookRecord(
            key = key,
            kind = st.activeKind,
            folderId = st.activeFolderId,
            title = st.activeTitle.ifBlank { tr.name },
            trackId = tr.id,
            trackName = tr.name,
            trackIndex = st.currentTrackIndex + 1,
            trackCount = st.playlist.size,
            posSeconds = posSec,
            durationSeconds = durSec,
            speed = st.speed,
            device = "phone",
            updatedAt = System.currentTimeMillis() / 1000L,
        )
        synchronized(app.syncStateLock) {
            app.syncState.items[key] = rec
        }
        app.persistSyncState()
        rebuildStateLists()
    }

    // ---------------- Library Browser ----------------

    fun openQuickFolder(which: String) {
        val creds = app.currentCreds
        val cp = creds?.cloudProvider() ?: CloudProvider.GDRIVE
        _uiState.update { it.copy(libStack = emptyList(), libSearchQuery = "") }
        if (which == "audio" && !creds?.audioFolderId.isNullOrBlank()) {
            loadFolder(creds!!.audioFolderId!!, creds.audioFolderName ?: "Audiobooks", pushStack = true, searchQuery = "")
        } else {
            loadFolder(
                creds?.rootFolderId ?: cp.defaultRootId,
                creds?.rootFolderName ?: cp.defaultRootName,
                pushStack = true,
                searchQuery = "",
            )
        }
    }

    fun loadFolder(
        folderId: String,
        folderName: String,
        pushStack: Boolean,
        searchQuery: String,
        forceRefresh: Boolean = false,
    ) {
        val creds = app.currentCreds
        val lan = app.currentLan
        val cacheKey = folderCache.key(
            provider = creds?.cloudProvider()?.name ?: if (lan != null) "KINDLE_LAN" else "NONE",
            account = creds?.effectiveAccountId() ?: lan?.baseUrl.orEmpty(),
            folderId = folderId,
            query = searchQuery,
        )
        val cached = folderCache.get(cacheKey)
        fun showItems(items: List<DriveItem>) {
            _uiState.update { st ->
                val stack =
                    if (pushStack) st.libStack + FolderStackEntry(folderId, folderName.ifBlank { "Folder" })
                    else st.libStack
                st.copy(
                    libLoading = false,
                    libError = null,
                    libStack = stack,
                    libSearchQuery = searchQuery,
                    libItems = items.filter { it.isFolder || it.isAudio },
                )
            }
        }
        if (cached != null && !forceRefresh) {
            // Show the cached listing immediately, then revalidate when stale.
            showItems(cached.items)
            if (folderCache.isFresh(cached)) return
        }
        viewModelScope.launch {
            if (cached == null) {
                _uiState.update { it.copy(libLoading = true, libError = null) }
            }
            runCatching {
                val items = if (lan != null) {
                    app.kindleLan.listFolder(lan, folderId, searchQuery)
                } else {
                    app.driveApi.listFolder(folderId, searchQuery)
                }
                folderCache.put(cacheKey, items)
                items
            }.onSuccess { items ->
                showItems(items)
                prefetchSubfolders(items)
            }.onFailure { e ->
                if (cached != null) {
                    // Keep the cached list on screen; only surface a soft warning.
                    _uiState.update { it.copy(libLoading = false) }
                    showBanner(
                        "Couldn't refresh folder: ${e.message ?: "network error"}. Showing cached list.",
                        isError = true,
                    )
                } else {
                    _uiState.update {
                        it.copy(libLoading = false, libError = e.message ?: "Failed to load folder")
                    }
                }
            }
        }
    }

    /**
     * Warm the cache for at most two subfolders of the listing just shown, so
     * opening the most likely next folder is instant. Best-effort: failures are
     * ignored and nothing is written to disk.
     */
    private fun prefetchSubfolders(items: List<DriveItem>) {
        val creds = app.currentCreds
        val lan = app.currentLan
        val provider = creds?.cloudProvider()?.name ?: if (lan != null) "KINDLE_LAN" else "NONE"
        val account = creds?.effectiveAccountId() ?: lan?.baseUrl.orEmpty()
        val targets = items.asSequence()
            .filter { it.isFolder }
            .take(2)
            .filter { folderCache.get(folderCache.key(provider, account, it.id, "")) == null }
            .toList()
        if (targets.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            for (folder in targets) {
                val key = folderCache.key(provider, account, folder.id, "")
                if (folderCache.get(key) != null) continue
                runCatching {
                    val listed = if (lan != null) {
                        app.kindleLan.listFolder(lan, folder.id, "")
                    } else {
                        app.driveApi.listFolder(folder.id, "")
                    }
                    folderCache.put(key, listed)
                }
            }
        }
    }

    fun jumpToStackIndex(targetIndex: Int) {
        val st = _uiState.value
        val cur = st.libStack
        if (targetIndex < 0 || targetIndex >= cur.size) return
        if (targetIndex == cur.lastIndex && st.libSearchQuery.isBlank()) return
        val nextStack = cur.take(targetIndex + 1)
        _uiState.update { it.copy(libStack = nextStack) }
        val target = nextStack.last()
        loadFolder(target.id, target.name, pushStack = false, searchQuery = "")
    }

    fun goUpLibrary() {
        val st = _uiState.value
        if (st.libSearchQuery.isNotBlank()) {
            val top = st.libStack.lastOrNull()
            if (top != null) loadFolder(top.id, top.name, pushStack = false, searchQuery = "")
            return
        }
        if (st.libStack.size > 1) {
            val popped = st.libStack.dropLast(1)
            _uiState.update { it.copy(libStack = popped) }
            val top = popped.last()
            loadFolder(top.id, top.name, pushStack = false, searchQuery = "")
        }
    }

    fun tapLibraryItem(item: DriveItem) {
        if (item.isFolder) {
            loadFolder(item.id, item.name, pushStack = true, searchQuery = "")
            return
        }
        val st = _uiState.value
        val top = st.libStack.lastOrNull()
        val folderTracks = st.libItems.filter { it.isAudio }
        if (st.libSearchQuery.isBlank() && folderTracks.size > 1 && top != null) {
            val idx = folderTracks.indexOfFirst { it.id == item.id }.coerceAtLeast(0)
            startAudiobook(
                key = top.id,
                kind = "folder",
                folderId = top.id,
                title = top.name,
                tracks = folderTracks,
                trackIndex0 = idx,
                startSeconds = 0L,
                speed = 1.0,
                askResume = true,
            )
        } else {
            startAudiobook(
                key = item.id,
                kind = "file",
                folderId = null,
                title = item.name,
                tracks = listOf(item),
                trackIndex0 = 0,
                startSeconds = 0L,
                speed = 1.0,
                askResume = true,
            )
        }
    }

    fun playCurrentFolderAsAudiobook() {
        val st = _uiState.value
        val top = st.libStack.lastOrNull() ?: return
        val tracks = st.libItems.filter { it.isAudio }
        if (tracks.isEmpty()) return
        startAudiobook(
            key = top.id,
            kind = "folder",
            folderId = top.id,
            title = top.name,
            tracks = tracks,
            trackIndex0 = 0,
            startSeconds = 0L,
            speed = 1.0,
            askResume = true,
        )
    }

    // ---------------- Continue / Resume / Playback Control ----------------

    fun takeOverFromKindle() {
        val kl = _uiState.value.kindleLive ?: return
        startAudiobook(
            key = kl.key,
            kind = kl.kind,
            folderId = kl.folderId,
            title = kl.title,
            tracks = kl.tracks,
            trackIndex0 = (kl.trackIndex - 1).coerceAtLeast(0),
            startSeconds = (kl.posSeconds - 5L).coerceAtLeast(0L),
            speed = kl.speed,
            askResume = false,
        )
    }

    fun resumeRecent(record: AudiobookRecord) {
        viewModelScope.launch {
            runCatching {
                val offlineBook = app.offlineDownloads.state.value.books[record.key]
                if (offlineBook != null && offlineBook.tracks.isNotEmpty() &&
                    app.currentLan == null && (app.currentCreds == null || offlineBook.tracks.all { File(it.localPath).exists() })
                ) {
                    val offlineTracks = offlineBook.tracks.mapNotNull { ot ->
                        val f = File(ot.localPath)
                        if (f.exists() && f.length() > 0L) {
                            DriveItem(
                                id = ot.id,
                                name = ot.name,
                                mimeType = ot.mimeType,
                                size = f.length(),
                                isFolder = false,
                                isAudio = true,
                                ext = ot.ext,
                                localUri = Uri.fromFile(f).toString(),
                            )
                        } else null
                    }
                    if (offlineTracks.isNotEmpty()) {
                        startAudiobook(
                            key = record.key,
                            kind = record.kind,
                            folderId = record.folderId,
                            title = record.title.ifBlank { offlineBook.title },
                            tracks = offlineTracks,
                            trackIndex0 = (record.trackIndex - 1).coerceIn(0, offlineTracks.lastIndex),
                            startSeconds = record.posSeconds,
                            speed = record.speed,
                            askResume = false,
                        )
                        return@runCatching
                    }
                }
                val lan = app.currentLan
                val tracks = if (record.kind == "folder" && !record.folderId.isNullOrBlank()) {
                    if (lan != null) {
                        app.kindleLan.listFolder(lan, record.folderId).filter { it.isAudio }
                            .sortedWith { a, b -> NaturalSort.compare(a.name, b.name) }
                    } else {
                        app.driveApi.listAudioInFolder(record.folderId)
                    }
                } else if (record.trackId.isNotBlank()) {
                    listOf(DriveItem(id = record.trackId, name = record.trackName.ifBlank { record.title }, isAudio = true))
                } else {
                    emptyList()
                }
                if (tracks.isEmpty()) {
                    showBanner("No tracks found in ${app.currentCreds?.providerDisplayName() ?: "cloud"} folder.", isError = true)
                    return@runCatching
                }
                startAudiobook(
                    key = record.key,
                    kind = record.kind,
                    folderId = record.folderId,
                    title = record.title,
                    tracks = tracks,
                    trackIndex0 = (record.trackIndex - 1).coerceAtLeast(0),
                    startSeconds = record.posSeconds,
                    speed = record.speed,
                    askResume = true,
                )
            }.onFailure { e ->
                showBanner("Could not open audiobook: ${e.message}", isError = true)
            }
        }
    }

    fun openLocalAudioUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val items = uris.mapIndexed { i, uri ->
            runCatching {
                app.contentResolver.takePersistableUriPermission(
                    uri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            var displayName = uri.lastPathSegment?.substringAfterLast('/') ?: "Audio ${i + 1}"
            var sizeBytes = 0L
            runCatching {
                app.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIdx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                        val sizeIdx = cursor.getColumnIndex(android.provider.OpenableColumns.SIZE)
                        if (nameIdx >= 0) cursor.getString(nameIdx)?.takeIf { it.isNotBlank() }?.let { displayName = it }
                        if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) sizeBytes = cursor.getLong(sizeIdx)
                    }
                }
            }
            DriveItem(
                id = "local_${uri.toString().hashCode()}",
                name = displayName,
                size = sizeBytes,
                isAudio = true,
                localUri = uri.toString(),
            )
        }.sortedWith { a, b -> NaturalSort.compare(a.name, b.name) }

        startAudiobook(
            key = items.first().id,
            kind = if (items.size > 1) "folder" else "file",
            folderId = null,
            title = if (items.size > 1) "${items.first().name} (+${items.size - 1})" else items.first().name,
            tracks = items,
            trackIndex0 = 0,
            startSeconds = 0L,
            speed = 1.0,
            askResume = false,
        )
    }

    private fun resolveTrackUrl(track: DriveItem, bookKey: String = _uiState.value.activeKey.orEmpty()): String {
        if (!track.localUri.isNullOrBlank()) return track.localUri
        if (bookKey.isNotBlank()) {
            app.offlineDownloads.getOfflineTrackUri(bookKey, track.id)?.let { return it }
        }
        val lan = app.currentLan
        if (lan != null) return app.kindleLan.buildStreamUrl(lan, track.id)
        return app.driveApi.buildStreamUrl(track.id, app.currentCreds)
    }

    fun startAudiobook(
        key: String,
        kind: String,
        folderId: String?,
        title: String,
        tracks: List<DriveItem>,
        trackIndex0: Int,
        startSeconds: Long,
        speed: Double,
        askResume: Boolean,
    ) {
        if (tracks.isEmpty()) {
            showBanner("No playable tracks found.", isError = true)
            return
        }
        viewModelScope.launch {
            var idx = trackIndex0.coerceIn(0, tracks.lastIndex)
            var sec = startSeconds.coerceAtLeast(0L)
            var sp = speed.coerceIn(0.5, 2.0)

            if (askResume) {
                val rec = app.syncEngine.fetchLatestForAudiobook(
                    state = synchronized(app.syncStateLock) { app.syncState },
                    key = key,
                    lan = app.currentLan,
                    creds = app.currentCreds,
                )
                if (rec != null && rec.posSeconds > 5L) {
                    val foundIdx = if (rec.trackId.isNotBlank()) tracks.indexOfFirst { it.id == rec.trackId }
                    else rec.trackIndex - 1
                    if (foundIdx in tracks.indices) idx = foundIdx
                    sec = (rec.posSeconds - 10L).coerceAtLeast(0L)
                    sp = rec.speed.coerceIn(0.5, 2.0)
                    showBanner("Resuming from synced ${rec.device.ifBlank { "saved" }} position: ${NaturalSort.formatClock(sec)}")
                }
            }

            app.activeSessionMeta = ActiveSessionMeta(
                key = key,
                kind = kind,
                folderId = folderId,
                title = title,
                tracks = tracks,
                speed = sp,
            )
            app.currentTrackChapters = emptyList()
            _uiState.update {
                it.copy(
                    isPlayerOpen = true,
                    activeKey = key,
                    activeKind = kind,
                    activeFolderId = folderId,
                    activeTitle = title,
                    playlist = tracks,
                    currentTrackIndex = idx,
                    speed = sp,
                    chapters = emptyList(),
                )
            }
            rebuildStateLists()

            val ctrl = mediaController ?: run {
                showBanner("Audio service is initializing, please try again.", isError = true)
                return@launch
            }

            val cachedCover = withContext(Dispatchers.IO) {
                app.coverArt.getCachedCoverBytes(key) ?: app.coverArt.resolveCoverBytes(
                    key = key,
                    title = title,
                    folderId = folderId,
                    sampleTrack = tracks.firstOrNull(),
                    lan = app.currentLan,
                    creds = app.currentCreds,
                    allowExternalLookup = app.currentUserPrefs.autoFetchCovers,
                )
            }

            val mediaItems = tracks.mapIndexed { i, tr ->
                val metaBuilder = MediaMetadata.Builder()
                    .setTitle(tr.name)
                    .setSubtitle(title)
                    .setAlbumTitle(title)
                    .setArtist(app.currentCreds?.providerDisplayName()?.let { "GDriveStream · $it" } ?: "GDriveStream Audio")
                    .setTrackNumber(i + 1)
                    .setTotalTrackCount(tracks.size)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK)
                if (cachedCover != null) {
                    metaBuilder.setArtworkData(cachedCover, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
                }
                MediaItem.Builder()
                    .setMediaId(tr.id)
                    .setUri(resolveTrackUrl(tr, key))
                    .setMediaMetadata(metaBuilder.build())
                    .build()
            }
            ctrl.setMediaItems(mediaItems, idx, sec * 1000L)
            ctrl.playbackParameters = PlaybackParameters(sp.toFloat())
            ctrl.prepare()
            ctrl.play()
            PlaybackService.activeInstance?.applyAudioEffects(forceRecreate = false)
            PlayerWidgetProvider.updateAll(app)

            tracks.getOrNull(idx)?.let { loadChaptersForTrack(it) }
        }
    }

    private suspend fun loadChaptersForTrack(track: DriveItem) {
        val bookKey = _uiState.value.activeKey.orEmpty()
        app.currentTrackChapters = emptyList()
        val chs = withContext(Dispatchers.IO) {
            // 1. Offline local file embedded tags
            val localFile = if (bookKey.isNotBlank()) app.offlineDownloads.getOfflineFile(bookKey, track.id) else null
            if (localFile != null) {
                val parsed = AudioTagReader.readTags(track.ext, FileRangeFetcher(localFile))
                if (parsed.chapters.isNotEmpty()) return@withContext parsed.chapters
            }
            // 2. Direct cloud Range tag extraction across GDrive / Dropbox / OneDrive / WebDAV
            val creds = app.currentCreds
            if (creds != null && track.localUri.isNullOrBlank()) {
                val url = app.driveApi.buildStreamUrl(track.id, creds)
                val parsed = AudioTagReader.readTags(
                    ext = track.ext,
                    fetcher = HttpRangeFetcher(app.streamingHttpClient, url, track.size.takeIf { it > 0L }),
                )
                if (parsed.chapters.isNotEmpty()) return@withContext parsed.chapters
            }
            // 3. Fallback to Kindle Wi-Fi /api/chapters
            val lan = app.currentLan
            if (lan != null) {
                return@withContext runCatching { app.kindleLan.fetchChapters(lan, track.id) }.getOrDefault(emptyList())
            }
            emptyList()
        }
        app.currentTrackChapters = chs
        _uiState.update { it.copy(chapters = chs) }
    }

    fun togglePlayPause() {
        val ctrl = mediaController ?: return
        if (ctrl.isPlaying) {
            ctrl.pause()
        } else {
            val pausedFor = pausedAtMillis?.let { (System.currentTimeMillis() - it) / 1000L } ?: 0L
            pausedAtMillis = null
            val backSec = NaturalSort.smartRewindSeconds(pausedFor, _uiState.value.prefs.smartRewind)
            if (backSec > 0L && ctrl.currentPosition > backSec * 1000L) {
                ctrl.seekTo((ctrl.currentPosition - backSec * 1000L).coerceAtLeast(0L))
            }
            ctrl.play()
        }
    }

    fun seekToMs(ms: Long) {
        val ctrl = mediaController ?: return
        val maxDur = ctrl.duration.takeIf { it > 0L } ?: Long.MAX_VALUE
        val target = ms.coerceIn(0L, maxDur)
        ctrl.seekTo(target)
        if (app.sleepTimer.state.value.endOfChapter) {
            chapterIndexForMs(target)?.let { sendChapterSleepEnd(it) }
        }
        snapshotCurrentPlayback()
        syncAll(interactive = false)
    }

    fun seekRelativeSeconds(deltaSec: Int) {
        val ctrl = mediaController ?: return
        val next = ctrl.currentPosition + deltaSec * 1000L
        seekToMs(next)
    }

    fun skipTrack(delta: Int) {
        val ctrl = mediaController ?: return
        val st = _uiState.value
        val nextIdx = st.currentTrackIndex + delta
        if (nextIdx !in st.playlist.indices) {
            showBanner(if (delta > 0) "Already on last track." else "Already on first track.", isError = true)
            return
        }
        ctrl.seekToDefaultPosition(nextIdx)
        snapshotCurrentPlayback()
        syncAll(interactive = false)
    }

    fun selectTrack(index0: Int) {
        val ctrl = mediaController ?: return
        if (index0 !in _uiState.value.playlist.indices) return
        ctrl.seekToDefaultPosition(index0)
        ctrl.play()
    }

    fun moveTrack(fromIndex: Int, toIndex: Int) {
        val st = _uiState.value
        if (fromIndex !in st.playlist.indices || toIndex !in st.playlist.indices || fromIndex == toIndex) return
        val newPlaylist = PlaylistOrder.move(st.playlist, fromIndex, toIndex)
        val newCurrentIndex = PlaylistOrder.calculateNewCurrentIndex(st.currentTrackIndex, fromIndex, toIndex, st.playlist.size)
        _uiState.update { it.copy(playlist = newPlaylist, currentTrackIndex = newCurrentIndex) }
        mediaController?.moveMediaItem(fromIndex, toIndex)
        snapshotCurrentPlayback()
        syncAll(interactive = false)
    }

    fun setSpeed(speed: Double) {
        val clamped = kotlin.math.round(speed.coerceIn(0.5, 2.0) * 100.0) / 100.0
        _uiState.update { it.copy(speed = clamped) }
        mediaController?.playbackParameters = PlaybackParameters(clamped.toFloat())
        snapshotCurrentPlayback()
    }

    fun setSleepTimerMinutes(minutes: Int) {
        if (minutes <= 0) {
            clearSleepTimer()
            return
        }
        app.sleepTimer.setMinutes(minutes)
        PlayerWidgetProvider.updateAll(app)
        showBanner("Sleep timer: ${minutes}m")
    }

    fun extendSleepTimerMinutes(addMinutes: Int = 5) {
        app.sleepTimer.extendMinutes(addMinutes)
        PlayerWidgetProvider.updateAll(app)
        showBanner("Sleep timer: ${app.sleepTimer.state.value.label}")
    }

    fun setSleepEndOfTrack() {
        app.sleepTimer.setEndOfTrack()
        PlayerWidgetProvider.updateAll(app)
        showBanner("Sleep timer: End of Track")
    }

    fun setSleepEndOfChapter() {
        val idx = chapterIndexForMs(mediaController?.currentPosition ?: _uiState.value.positionMs)
        if (idx == null) {
            showBanner("No chapters in this track.", isError = true)
            return
        }
        app.sleepTimer.setEndOfChapter()
        sendChapterSleepEnd(idx)
        PlayerWidgetProvider.updateAll(app)
        showBanner("Sleep timer: End of Chapter")
    }

    fun clearSleepTimer() {
        app.sleepTimer.cancel()
        PlayerWidgetProvider.updateAll(app)
        showBanner("Sleep timer Off")
    }

    fun cycleSleepTimer() {
        val st = app.sleepTimer.cycle()
        if (st.endOfChapter) {
            val idx = chapterIndexForMs(mediaController?.currentPosition ?: _uiState.value.positionMs)
            if (idx == null) {
                app.sleepTimer.clearEndOfChapter()
                PlayerWidgetProvider.updateAll(app)
                showBanner("No chapters in this track.", isError = true)
                return
            }
            sendChapterSleepEnd(idx)
        }
        PlayerWidgetProvider.updateAll(app)
        showBanner(st.label)
    }

    /** Chapter index containing [ms], or null when no chapter list is loaded. */
    private fun chapterIndexForMs(ms: Long): Int? {
        val chapters = _uiState.value.chapters
        if (chapters.isEmpty()) return null
        val sec = ms / 1000.0
        var idx = 0
        chapters.forEachIndexed { i, c -> if (c.startSeconds <= sec) idx = i }
        return idx
    }

    /** Tell the playback service where the active chapter ends. */
    private fun sendChapterSleepEnd(chapterIndex: Int) {
        val st = _uiState.value
        val start = st.chapters.getOrNull(chapterIndex)?.startSeconds ?: return
        val endSec = st.chapters.getOrNull(chapterIndex + 1)?.startSeconds
            ?: (st.durationMs / 1000.0).takeIf { it > start }
            ?: return
        val args = Bundle().apply { putLong("end_ms", (endSec * 1000).toLong()) }
        mediaController?.sendCustomCommand(
            SessionCommand(PlaybackService.CMD_SET_CHAPTER_END, Bundle.EMPTY),
            args,
        )
    }

    fun addBookmark(label: String) {
        val st = _uiState.value
        val key = st.activeKey ?: return
        val tr = st.playlist.getOrNull(st.currentTrackIndex) ?: return
        val posSec = ((mediaController?.currentPosition ?: st.positionMs) / 1000L).coerceAtLeast(0L)
        val bm = AudioBookmark(
            trackIndex = st.currentTrackIndex + 1,
            trackName = tr.name,
            posSeconds = posSec,
            name = label.trim(),
            createdAt = System.currentTimeMillis() / 1000L,
        )
        synchronized(app.syncStateLock) {
            val list = app.syncState.bookmarks.getOrPut(key) { mutableListOf() }
            list.add(bm)
            while (list.size > 50) list.removeAt(0)
        }
        app.persistSyncState()
        rebuildStateLists()
        selectSubTab(PlayerSubTab.BOOKMARKS)
        syncAll(interactive = false)
        showBanner("Bookmarked at ${NaturalSort.formatClock(posSec)}")
    }

    fun jumpBookmark(bm: AudioBookmark) {
        val ctrl = mediaController ?: return
        val ti = (bm.trackIndex - 1).coerceIn(0, maxOf(0, _uiState.value.playlist.lastIndex))
        if (ti == ctrl.currentMediaItemIndex) {
            ctrl.seekTo(bm.posSeconds * 1000L)
        } else {
            ctrl.seekTo(ti, bm.posSeconds * 1000L)
        }
        ctrl.play()
    }

    fun deleteBookmark(bm: AudioBookmark) {
        val key = _uiState.value.activeKey ?: return
        synchronized(app.syncStateLock) {
            val list = app.syncState.bookmarks[key] ?: return@synchronized
            list.removeAll { it.signature() == bm.signature() && it.createdAt == bm.createdAt }
        }
        app.persistSyncState()
        rebuildStateLists()
        syncAll(interactive = false)
    }

    fun toggleMarkFinished() {
        val key = _uiState.value.activeKey ?: return
        var markedDone = false
        synchronized(app.syncStateLock) {
            if (app.syncState.finishedAudio.containsKey(key)) {
                app.syncState.finishedAudio.remove(key)
            } else {
                app.syncState.finishedAudio[key] = System.currentTimeMillis() / 1000L
                markedDone = true
            }
        }
        if (markedDone) {
            val freed = app.offlineDownloads.onBookMarkedFinished(key)
            if (freed > 0L) {
                showBanner("Marked Done ✓ · Auto-cleaned ${NaturalSort.formatBytes(freed)} of offline files.")
            }
        }
        app.persistSyncState()
        rebuildStateLists()
        syncAll(interactive = false)
    }

    private fun markIdFinished(id: String, sync: Boolean) {
        synchronized(app.syncStateLock) {
            app.syncState.finishedAudio[id] = System.currentTimeMillis() / 1000L
        }
        app.offlineDownloads.onBookMarkedFinished(id)
        app.persistSyncState()
        rebuildStateLists()
        if (sync) syncAll(interactive = false)
    }

    fun buildBookmarksMarkdownForShare(): String? {
        val (md, count) = synchronized(app.syncStateLock) {
            SyncEngine.buildBookmarksMarkdown(app.syncState)
        }
        if (count == 0) {
            showBanner("No bookmarks saved yet.", isError = true)
            return null
        }
        return md
    }

    override fun onCleared() {
        runCatching { oauthServerSocket?.close() }
        mediaController?.removeListener(playerListener)
        mediaController?.release()
        mediaController = null
        super.onCleared()
    }
}
