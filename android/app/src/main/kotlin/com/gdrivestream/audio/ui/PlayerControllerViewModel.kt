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
import com.gdrivestream.audio.data.DriveApiClient
import com.gdrivestream.audio.data.ListeningStatsManager
import com.gdrivestream.audio.data.ListeningStatsSummary
import com.gdrivestream.audio.data.NaturalSort
import com.gdrivestream.audio.data.PairingParser
import com.gdrivestream.audio.data.ParsedQrOrUrl
import com.gdrivestream.audio.data.SyncEngine
import com.gdrivestream.audio.model.ActiveKindleSession
import com.gdrivestream.audio.model.AudioBookmark
import com.gdrivestream.audio.model.AudiobookRecord
import com.gdrivestream.audio.model.ChapterInfo
import com.gdrivestream.audio.model.DriveCreds
import com.gdrivestream.audio.model.DriveItem
import com.gdrivestream.audio.model.LanConfig
import com.gdrivestream.audio.model.UserPrefs
import com.gdrivestream.audio.player.PlaybackService
import com.gdrivestream.audio.player.SleepTimerState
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
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets

enum class MainTab { CONTINUE, LIBRARY, PLAYER }
enum class PlayerSubTab { TRACKS, CHAPTERS, BOOKMARKS }

data class FolderStackEntry(val id: String, val name: String)

data class BannerMessage(val text: String, val isError: Boolean = false)

data class MainUiState(
    val activeTab: MainTab = MainTab.CONTINUE,
    val isSettingsOpen: Boolean = false,
    val subTab: PlayerSubTab = PlayerSubTab.TRACKS,
    val banner: BannerMessage? = null,
    val creds: DriveCreds? = null,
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
    // Continue tab
    val kindleLive: ActiveKindleSession? = null,
    val recentBooks: List<AudiobookRecord> = emptyList(),
    // Library tab
    val libLoading: Boolean = false,
    val libError: String? = null,
    val libStack: List<FolderStackEntry> = emptyList(),
    val libSearchQuery: String = "",
    val libItems: List<DriveItem> = emptyList(),
    // Settings / OAuth / Phone-First Linking fields
    val authModeTab: String = "native_google", // "native_google", "oauth" (browser), or "api_key"
    val hasBuiltInPublisherClient: Boolean = false,
    val webClientIdInput: String = "",
    val webClientSecretInput: String = "",
    val tokenProxyUrlInput: String = "",
    val apkSha1: String = "",
    val clientIdInput: String = "",
    val clientSecretInput: String = "",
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
    private var oauthServerSocket: ServerSocket? = null
    private var pendingOAuthVerifier: String = ""
    private var pendingOAuthRedirectUri: String = ""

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
        val initialAuthTab = when (app.currentCreds?.authMode) {
            "api_key" -> "api_key"
            else -> if (oauthCfg.webClientId.isNotBlank() || oauthCfg.desktopClientId.isBlank()) "native_google" else "oauth"
        }
        val startTab = if (hasConn && !hasHistory) MainTab.LIBRARY else MainTab.CONTINUE
        _uiState.update {
            it.copy(
                creds = app.currentCreds,
                lan = app.currentLan,
                prefs = app.currentUserPrefs,
                activeTab = startTab,
                isSettingsOpen = false,
                authModeTab = initialAuthTab,
                hasBuiltInPublisherClient = builtInPublisher,
                webClientIdInput = oauthCfg.webClientId,
                webClientSecretInput = oauthCfg.webClientSecret,
                tokenProxyUrlInput = oauthCfg.tokenProxyUrl,
                apkSha1 = sha1,
                clientIdInput = app.currentCreds?.clientId?.ifBlank { oauthCfg.desktopClientId } ?: oauthCfg.desktopClientId,
                clientSecretInput = app.currentCreds?.clientSecret?.ifBlank { oauthCfg.desktopClientSecret } ?: oauthCfg.desktopClientSecret,
                apiKeyInput = app.currentCreds?.apiKey.orEmpty(),
                folderUrlInput = app.currentCreds?.rootFolderId ?: "root",
            )
        }
        rebuildStateLists()
        if (startTab == MainTab.LIBRARY) {
            openQuickFolder(if (!app.currentCreds?.audioFolderId.isNullOrBlank()) "audio" else "root")
        }
        connectController()
        startTicker()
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
        _uiState.update { it.copy(isSettingsOpen = true) }
    }

    fun closeSettings() {
        _uiState.update { it.copy(isSettingsOpen = false) }
    }

    fun selectTab(tab: MainTab) {
        _uiState.update { it.copy(activeTab = tab, isSettingsOpen = false) }
        if (tab == MainTab.LIBRARY && _uiState.value.libStack.isEmpty() && (app.currentCreds != null || app.currentLan != null)) {
            openQuickFolder(if (!app.currentCreds?.audioFolderId.isNullOrBlank()) "audio" else "root")
        }
        if (tab == MainTab.CONTINUE) {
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
            Triple(Triple(s.activeKindle, recent, bms), fin, Unit)
        }
        val (triple, fin, _) = stSnapshot
        val (kl, recent, bms) = triple
        val lastMs = _uiState.value.lastSyncAtMillis
        val age = if (lastMs > 0L) "${((System.currentTimeMillis() - lastMs) / 1000L)}s ago" else "not yet this session"
        val modeDesc = if (app.currentCreds != null || app.currentLan != null) {
            "Mode: " + (if (app.currentLan != null) "Kindle Wi-Fi + " else "") +
                (app.currentCreds?.authMode ?: "LAN") + " · Last sync: $age"
        } else {
            "Not paired yet."
        }
        val statsSummary = computeCurrentStatsSummary()
        _uiState.update {
            it.copy(
                creds = app.currentCreds,
                lan = app.currentLan,
                kindleLive = kl,
                recentBooks = recent,
                bookmarks = bms,
                finishedIds = fin,
                syncStatusText = modeDesc,
                listeningStats = statsSummary,
            )
        }
    }

    // ---------------- Pairing & Auth ----------------

    fun handleQrOrLink(raw: String) {
        when (val parsed = PairingParser.parseQrOrLink(raw)) {
            is ParsedQrOrUrl.KindleLan -> {
                _uiState.update { it.copy(lanUrlInput = raw) }
                handleKindleLanQr(parsed.baseUrl, parsed.pin)
            }
            is ParsedQrOrUrl.DirectCreds -> {
                app.setCreds(parsed.creds)
                _uiState.update {
                    it.copy(
                        creds = parsed.creds,
                        authModeTab = parsed.creds.authMode,
                        clientIdInput = parsed.creds.clientId,
                        clientSecretInput = parsed.creds.clientSecret,
                        apiKeyInput = parsed.creds.apiKey,
                        folderUrlInput = parsed.creds.rootFolderId,
                    )
                }
                enterWorkspaceAfterSignIn(parsed.creds)
                viewModelScope.launch {
                    pushPendingKindleIfAny(parsed.creds, "Drive access configured on phone!")
                    syncAll(interactive = true)
                }
            }
            is ParsedQrOrUrl.ClientSecretOnly -> {
                if (parsed.clientType == "web") {
                    _uiState.update {
                        it.copy(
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
            showBanner("Kindle & phone linked! Your Google Drive is opening on your Kindle now.")
        }.onFailure { e ->
            showBanner("Signed in on phone, but couldn't reach Kindle (${e.message}). Scan Kindle QR again to finish linking.", isError = true)
        }
    }

    private fun handleKindleLanQr(baseUrl: String, pin: String) {
        viewModelScope.launch {
            val lan = LanConfig(baseUrl, pin)
            // First check if this QR belongs to Kindle's Drive Link / Setup Portal (8765-8775)
            val setupInfo = app.kindleLan.probeSetupInfo(lan)
            if (setupInfo != null) {
                val creds = app.currentCreds
                if (creds == null || !creds.hasValidAuth()) {
                    val hasWebClient = _uiState.value.webClientIdInput.isNotBlank()
                    _uiState.update { st ->
                        st.copy(
                            pendingKindleSetupLan = lan,
                            pendingGoogleSignInTrigger = if (hasWebClient) st.pendingGoogleSignInTrigger + 1 else st.pendingGoogleSignInTrigger,
                        )
                    }
                    showBanner(
                        if (hasWebClient) {
                            "Kindle found! Choose your Google account to link your Kindle automatically."
                        } else {
                            "Kindle found and queued! Sign in to Google Drive below and Kindle will link automatically."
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
                    showBanner("Kindle linked! Your Google Drive is opening on your Kindle now.")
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
                }
                app.persistSyncState()
                rebuildStateLists()
                _uiState.update { it.copy(activeTab = MainTab.CONTINUE, isSettingsOpen = false, lan = lan, creds = app.currentCreds) }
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
        apiKey: String? = null,
        folderUrl: String? = null,
        lanUrl: String? = null,
        callbackUrl: String? = null,
    ) {
        _uiState.update { st ->
            st.copy(
                authModeTab = authModeTab ?: st.authModeTab,
                webClientIdInput = webClientId ?: st.webClientIdInput,
                webClientSecretInput = webClientSecret ?: st.webClientSecretInput,
                tokenProxyUrlInput = tokenProxyUrl ?: st.tokenProxyUrlInput,
                clientIdInput = clientId ?: st.clientIdInput,
                clientSecretInput = clientSecret ?: st.clientSecretInput,
                apiKeyInput = apiKey ?: st.apiKeyInput,
                folderUrlInput = folderUrl ?: st.folderUrlInput,
                lanUrlInput = lanUrl ?: st.lanUrlInput,
                callbackUrlInput = callbackUrl ?: st.callbackUrlInput,
            )
        }
        if (webClientId != null || webClientSecret != null || tokenProxyUrl != null || clientId != null || clientSecret != null) {
            persistCurrentOAuthAppConfig()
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
                        rootFolderId = folderId,
                        rootFolderName = if (folderId == "root") "My Drive" else "Linked Folder",
                    )
                    app.setCreds(creds)
                    persistCurrentOAuthAppConfig()
                    _uiState.update { it.copy(creds = creds, folderUrlInput = folderId) }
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
                _uiState.update { it.copy(creds = creds, folderUrlInput = folderId) }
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
            authMode = "api_key",
            apiKey = key,
            rootFolderId = folderId,
            rootFolderName = "Shared Folder",
            syncProgressToDrive = false,
        )
        app.setCreds(creds)
        _uiState.update { it.copy(creds = creds, folderUrlInput = folderId) }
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
        val folderId = PairingParser.parseDriveFolderId(_uiState.value.folderUrlInput)
        if (folderId == null) {
            showBanner("Invalid Google Drive folder URL or ID.", isError = true)
            return
        }
        if (creds.authMode == "api_key" && folderId == "root") {
            showBanner("Shared Folder mode requires a specific folder URL or ID.", isError = true)
            return
        }
        val updated = creds.copy(
            rootFolderId = folderId,
            rootFolderName = if (folderId == "root") "My Drive" else "Linked Folder",
        )
        app.setCreds(updated)
        _uiState.update { it.copy(creds = updated, folderUrlInput = folderId, libStack = emptyList()) }
        showBanner("Root folder updated to: ${updated.rootFolderName}")
    }

    /** Starts a local 127.0.0.1 loopback server to capture Google OAuth redirect cleanly, and returns Consent URL. */
    fun prepareOAuthConsentUrl(): String? {
        val cid = _uiState.value.clientIdInput.trim()
        if (cid.isBlank()) {
            showBanner("Import client_secret_*.json or enter your OAuth Client ID first.", isError = true)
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
        pendingOAuthVerifier = DriveApiClient.generatePkceVerifier()
        pendingOAuthRedirectUri = redirectUri
        val challenge = DriveApiClient.pkceChallengeS256(pendingOAuthVerifier)
        showBanner("Approve Google access, then return here.")
        return DriveApiClient.buildOAuthConsentUrl(cid, redirectUri, challenge)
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
        val cid = _uiState.value.clientIdInput.trim()
        val csec = _uiState.value.clientSecretInput.trim()
        val folderId = PairingParser.parseDriveFolderId(_uiState.value.folderUrlInput) ?: "root"
        val redirect = pendingOAuthRedirectUri.ifBlank { "http://127.0.0.1:1/callback" }
        viewModelScope.launch {
            runCatching {
                val baseCreds = app.driveApi.exchangeOAuthCode(
                    clientId = cid,
                    clientSecret = csec,
                    code = code,
                    codeVerifier = pendingOAuthVerifier,
                    redirectUri = redirect,
                )
                val creds = baseCreds.copy(
                    rootFolderId = folderId,
                    rootFolderName = if (folderId == "root") "My Drive" else "Linked Folder",
                )
                app.setCreds(creds)
                _uiState.update {
                    it.copy(
                        creds = creds,
                        folderUrlInput = folderId,
                        callbackUrlInput = "",
                    )
                }
                enterWorkspaceAfterSignIn(creds)
                pushPendingKindleIfAny(
                    creds,
                    "Signed in to Google Drive!",
                )
                syncAll(interactive = false)
            }.onFailure { e ->
                showBanner("Sign-in failed: ${e.message}", isError = true)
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
                lan = null,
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
                )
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
        _uiState.update { it.copy(libStack = emptyList(), libSearchQuery = "") }
        if (which == "audio" && !creds?.audioFolderId.isNullOrBlank()) {
            loadFolder(creds!!.audioFolderId!!, creds.audioFolderName ?: "Audiobooks", pushStack = true, searchQuery = "")
        } else {
            loadFolder(creds?.rootFolderId ?: "root", creds?.rootFolderName ?: "My Drive", pushStack = true, searchQuery = "")
        }
    }

    fun loadFolder(folderId: String, folderName: String, pushStack: Boolean, searchQuery: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(libLoading = true, libError = null) }
            runCatching {
                val lan = app.currentLan
                val items = if (lan != null) {
                    app.kindleLan.listFolder(lan, folderId, searchQuery)
                } else {
                    app.driveApi.listFolder(folderId, searchQuery)
                }
                _uiState.update { st ->
                    val stack = if (pushStack) st.libStack + FolderStackEntry(folderId, folderName.ifBlank { "Folder" }) else st.libStack
                    st.copy(
                        libLoading = false,
                        libStack = stack,
                        libSearchQuery = searchQuery,
                        libItems = items.filter { it.isFolder || it.isAudio },
                    )
                }
            }.onFailure { e ->
                _uiState.update { it.copy(libLoading = false, libError = e.message ?: "Failed to load folder") }
            }
        }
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
                    showBanner("No tracks found in Drive folder.", isError = true)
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

    private fun resolveTrackUrl(track: DriveItem): String {
        if (!track.localUri.isNullOrBlank()) return track.localUri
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
            _uiState.update {
                it.copy(
                    activeTab = MainTab.PLAYER,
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

            val mediaItems = tracks.mapIndexed { i, tr ->
                MediaItem.Builder()
                    .setMediaId(tr.id)
                    .setUri(resolveTrackUrl(tr))
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setTitle(tr.name)
                            .setSubtitle(title)
                            .setAlbumTitle(title)
                            .setArtist("GDriveStream Audio")
                            .setTrackNumber(i + 1)
                            .setTotalTrackCount(tracks.size)
                            .setMediaType(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK)
                            .build()
                    )
                    .build()
            }
            ctrl.setMediaItems(mediaItems, idx, sec * 1000L)
            ctrl.playbackParameters = PlaybackParameters(sp.toFloat())
            ctrl.prepare()
            ctrl.play()

            tracks.getOrNull(idx)?.let { loadChaptersForTrack(it) }
        }
    }

    private suspend fun loadChaptersForTrack(track: DriveItem) {
        val lan = app.currentLan ?: run {
            _uiState.update { it.copy(chapters = emptyList()) }
            return
        }
        val chs = runCatching { app.kindleLan.fetchChapters(lan, track.id) }.getOrDefault(emptyList())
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
        ctrl.seekTo(ms.coerceIn(0L, maxDur))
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

    fun setSpeed(speed: Double) {
        val clamped = kotlin.math.round(speed.coerceIn(0.5, 2.0) * 100.0) / 100.0
        _uiState.update { it.copy(speed = clamped) }
        mediaController?.playbackParameters = PlaybackParameters(clamped.toFloat())
        snapshotCurrentPlayback()
    }

    fun cycleSleepTimer() {
        val st = app.sleepTimer.cycle()
        showBanner(st.label)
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
        synchronized(app.syncStateLock) {
            if (app.syncState.finishedAudio.containsKey(key)) {
                app.syncState.finishedAudio.remove(key)
            } else {
                app.syncState.finishedAudio[key] = System.currentTimeMillis() / 1000L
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
