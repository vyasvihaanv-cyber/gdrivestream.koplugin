package com.gdrivestream.audio.player

import android.app.PendingIntent
import android.content.Intent
import android.media.audiofx.LoudnessEnhancer
import android.net.Uri
import android.os.Bundle
import com.gdrivestream.audio.widget.PlayerWidgetProvider
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.CommandButton
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionCommands
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.gdrivestream.audio.ActiveSessionMeta
import com.gdrivestream.audio.BuildConfig
import com.gdrivestream.audio.GdsApp
import com.gdrivestream.audio.R
import com.gdrivestream.audio.ServicePlaybackEvent
import com.gdrivestream.audio.data.NaturalSort
import com.gdrivestream.audio.model.AudioBookmark
import com.gdrivestream.audio.model.DriveItem
import com.gdrivestream.audio.ui.MainActivity
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@OptIn(UnstableApi::class)
class PlaybackService : MediaLibraryService() {
    private var mediaSession: MediaLibrarySession? = null
    private var player: ExoPlayer? = null
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var chapterEndMs: Long = 0L
    private var statsTrackerJob: Job? = null
    private var lastTickMillis: Long = 0L
    private var unrecordedMillis: Long = 0L

    private fun currentSkipSeconds(): Int =
        (application as GdsApp).currentUserPrefs.skipSeconds.coerceIn(10, 60)

    private fun buildCustomButtons(skipSec: Int): ImmutableList<CommandButton> = ImmutableList.of(
        CommandButton.Builder()
            .setSessionCommand(SessionCommand(CMD_SKIP_BACK, Bundle.EMPTY))
            .setDisplayName("Rewind ${skipSec}s")
            .setIconResId(R.drawable.ic_media_rewind)
            .setEnabled(true)
            .build(),
        CommandButton.Builder()
            .setSessionCommand(SessionCommand(CMD_SKIP_FWD, Bundle.EMPTY))
            .setDisplayName("Forward ${skipSec}s")
            .setIconResId(R.drawable.ic_media_forward)
            .setEnabled(true)
            .build(),
        CommandButton.Builder()
            .setSessionCommand(SessionCommand(CMD_BOOKMARK, Bundle.EMPTY))
            .setDisplayName("Add Bookmark")
            .setIconResId(R.drawable.ic_media_bookmark)
            .setEnabled(true)
            .build(),
    )

    override fun onCreate() {
        super.onCreate()
        val app = application as GdsApp
        val skipSec = currentSkipSeconds()
        val skipMs = skipSec * 1000L

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 15_000,
                /* maxBufferMs = */ 120_000,
                /* bufferForPlaybackMs = */ 1_500,
                /* bufferForPlaybackAfterRebufferMs = */ 3_000,
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        val httpFactory = OkHttpDataSource.Factory(app.streamingHttpClient)
            .setUserAgent("GDriveStreamAudio/${BuildConfig.VERSION_NAME} (Android)")
        val dataSourceFactory = DefaultDataSource.Factory(this, httpFactory)

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
            .build()

        val exoPlayer = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .setLoadControl(loadControl)
            .setAudioAttributes(audioAttributes, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setSeekBackIncrementMs(skipMs)
            .setSeekForwardIncrementMs(skipMs)
            .build()

        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        exoPlayer.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                activeInstance = this@PlaybackService
                applyAudioEffects(forceRecreate = false)
                if (isPlaying) {
                    startStatsTracking(app)
                } else {
                    flushAndStopStatsTracking(app)
                }
                PlayerWidgetProvider.updateAll(this@PlaybackService)
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                activeInstance = this@PlaybackService
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                    chapterEndMs = 0L
                    app.sleepTimer.clearEndOfChapter()
                    if (app.sleepTimer.clearEndOfTrack()) {
                        exoPlayer.pause()
                    }
                }
                PlayerWidgetProvider.updateAll(this@PlaybackService)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) {
                    applyAudioEffects(forceRecreate = false)
                } else if (playbackState == Player.STATE_ENDED) {
                    app.sleepTimer.clearEndOfTrack()
                    app.sleepTimer.clearEndOfChapter()
                    PlayerWidgetProvider.updateAll(this@PlaybackService)
                }
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                PlayerWidgetProvider.updateAll(this@PlaybackService)
            }

            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                applyAudioEffects(forceRecreate = true)
            }
        })

        activeInstance = this
        applyAudioEffects(forceRecreate = false)

        app.sleepTimer.setOnExpired {
            exoPlayer.pause()
            PlayerWidgetProvider.updateAll(this@PlaybackService)
        }

        val callback = object : MediaLibrarySession.Callback {
            override fun onConnect(
                session: MediaSession,
                controller: MediaSession.ControllerInfo,
            ): MediaSession.ConnectionResult {
                val base = super.onConnect(session, controller)
                val sessionCmds = base.availableSessionCommands.buildUpon()
                    .add(SessionCommand(CMD_SKIP_BACK, Bundle.EMPTY))
                    .add(SessionCommand(CMD_SKIP_FWD, Bundle.EMPTY))
                    .add(SessionCommand(CMD_BOOKMARK, Bundle.EMPTY))
                    .add(SessionCommand(CMD_REFRESH_LAYOUT, Bundle.EMPTY))
                    .add(SessionCommand(CMD_SET_CHAPTER_END, Bundle.EMPTY))
                    .build()
                return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                    .setAvailableSessionCommands(sessionCmds)
                    .setAvailablePlayerCommands(base.availablePlayerCommands)
                    .setCustomLayout(buildCustomButtons(currentSkipSeconds()))
                    .build()
            }

            override fun onPostConnect(session: MediaSession, controller: MediaSession.ControllerInfo) {
                session.setCustomLayout(controller, buildCustomButtons(currentSkipSeconds()))
            }

            override fun onCustomCommand(
                session: MediaSession,
                controller: MediaSession.ControllerInfo,
                customCommand: SessionCommand,
                args: Bundle,
            ): ListenableFuture<SessionResult> {
                val p = player ?: return Futures.immediateFuture(SessionResult(SessionError.ERROR_INVALID_STATE))
                val curSkipMs = currentSkipSeconds() * 1000L
                when (customCommand.customAction) {
                    CMD_SKIP_BACK -> {
                        p.seekTo((p.currentPosition - curSkipMs).coerceAtLeast(0L))
                    }
                    CMD_SKIP_FWD -> {
                        val maxDur = p.duration.takeIf { it > 0L } ?: Long.MAX_VALUE
                        p.seekTo((p.currentPosition + curSkipMs).coerceIn(0L, maxDur))
                    }
                    CMD_BOOKMARK -> {
                        saveQuickBookmark(app, p)
                    }
                    CMD_REFRESH_LAYOUT -> {
                        val buttons = buildCustomButtons(currentSkipSeconds())
                        mediaSession?.setCustomLayout(buttons)
                    }
                    CMD_SET_CHAPTER_END -> {
                        chapterEndMs = args.getLong("end_ms", 0L)
                    }
                }
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }

            override fun onGetLibraryRoot(
                session: MediaLibrarySession,
                browser: MediaSession.ControllerInfo,
                params: LibraryParams?,
            ): ListenableFuture<LibraryResult<MediaItem>> {
                val rootItem = MediaItem.Builder()
                    .setMediaId(ID_ROOT)
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setTitle("GDriveStream Audio")
                            .setIsBrowsable(true)
                            .setIsPlayable(false)
                            .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                            .build()
                    )
                    .build()
                return Futures.immediateFuture(LibraryResult.ofItem(rootItem, params))
            }

            override fun onGetChildren(
                session: MediaLibrarySession,
                browser: MediaSession.ControllerInfo,
                parentId: String,
                page: Int,
                pageSize: Int,
                params: LibraryParams?,
            ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = serviceScope.future(Dispatchers.IO) {
                val items = buildAutoChildren(app, parentId)
                LibraryResult.ofItemList(ImmutableList.copyOf(items), params)
            }

            override fun onGetItem(
                session: MediaLibrarySession,
                browser: MediaSession.ControllerInfo,
                mediaId: String,
            ): ListenableFuture<LibraryResult<MediaItem>> = serviceScope.future(Dispatchers.IO) {
                val item = MediaItem.Builder()
                    .setMediaId(mediaId)
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setTitle(mediaId)
                            .setIsBrowsable(false)
                            .setIsPlayable(true)
                            .setMediaType(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK)
                            .build()
                    )
                    .build()
                LibraryResult.ofItem(item, null)
            }

            override fun onSetMediaItems(
                mediaSession: MediaSession,
                controller: MediaSession.ControllerInfo,
                mediaItems: MutableList<MediaItem>,
                startIndex: Int,
                startPositionMs: Long,
            ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
                val first = mediaItems.firstOrNull()
                if (first != null && first.localConfiguration == null) {
                    return serviceScope.future(Dispatchers.IO) {
                        resolveMediaItemsForAuto(app, first.mediaId, exoPlayer)
                    }
                }
                return super.onSetMediaItems(mediaSession, controller, mediaItems, startIndex, startPositionMs)
            }

            override fun onAddMediaItems(
                mediaSession: MediaSession,
                controller: MediaSession.ControllerInfo,
                mediaItems: MutableList<MediaItem>,
            ): ListenableFuture<MutableList<MediaItem>> {
                val needsResolve = mediaItems.any { it.localConfiguration == null }
                if (!needsResolve) return Futures.immediateFuture(mediaItems)
                return serviceScope.future(Dispatchers.IO) {
                    val out = mutableListOf<MediaItem>()
                    for (mi in mediaItems) {
                        if (mi.localConfiguration != null) {
                            out.add(mi)
                        } else {
                            out.addAll(resolveMediaItemsForAuto(app, mi.mediaId, exoPlayer).mediaItems)
                        }
                    }
                    out
                }
            }
        }

        player = exoPlayer
        mediaSession = MediaLibrarySession.Builder(this, exoPlayer, callback)
            .setSessionActivity(contentIntent)
            .setCustomLayout(buildCustomButtons(skipSec))
            .build()
    }

    private fun startStatsTracking(app: GdsApp) {
        if (statsTrackerJob?.isActive == true) return
        lastTickMillis = System.currentTimeMillis()
        statsTrackerJob = serviceScope.launch {
            while (isActive) {
                delay(2_000L)
                val p = player
                if (p != null && chapterEndMs > 0L && app.sleepTimer.state.value.endOfChapter
                    && p.currentPosition >= chapterEndMs
                ) {
                    p.pause()
                    chapterEndMs = 0L
                    app.sleepTimer.cancel()
                }
                val now = System.currentTimeMillis()
                val elapsed = (now - lastTickMillis).coerceAtLeast(0L)
                lastTickMillis = now
                unrecordedMillis += elapsed
                val wholeSec = unrecordedMillis / 1000L
                if (wholeSec > 0L) {
                    unrecordedMillis -= wholeSec * 1000L
                    app.recordListeningSeconds(wholeSec)
                }
            }
        }
    }

    private fun flushAndStopStatsTracking(app: GdsApp) {
        val now = System.currentTimeMillis()
        if (lastTickMillis > 0L) {
            unrecordedMillis += (now - lastTickMillis).coerceAtLeast(0L)
        }
        val wholeSec = unrecordedMillis / 1000L
        if (wholeSec > 0L) {
            unrecordedMillis -= wholeSec * 1000L
            app.recordListeningSeconds(wholeSec)
        }
        lastTickMillis = 0L
        statsTrackerJob?.cancel()
        statsTrackerJob = null
    }

    private fun saveQuickBookmark(app: GdsApp, p: ExoPlayer) {
        val meta = app.activeSessionMeta ?: return
        val idx0 = p.currentMediaItemIndex.coerceIn(0, maxOf(0, meta.tracks.lastIndex))
        val tr = meta.tracks.getOrNull(idx0) ?: return
        val posSec = (p.currentPosition / 1000L).coerceAtLeast(0L)
        val bm = AudioBookmark(
            trackIndex = idx0 + 1,
            trackName = tr.name,
            posSeconds = posSec,
            name = "Quick Bookmark",
            createdAt = System.currentTimeMillis() / 1000L,
        )
        synchronized(app.syncStateLock) {
            val list = app.syncState.bookmarks.getOrPut(meta.key) { mutableListOf() }
            list.add(bm)
            while (list.size > 50) list.removeAt(0)
        }
        app.persistSyncState()
        app.serviceEvents.tryEmit(ServicePlaybackEvent.BookmarkAdded(NaturalSort.formatClock(posSec)))
    }

    private suspend fun buildAutoChildren(app: GdsApp, parentId: String): List<MediaItem> {
        return when {
            parentId == ID_ROOT -> listOf(
                MediaItem.Builder()
                    .setMediaId(ID_CONTINUE)
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setTitle("Continue Listening")
                            .setSubtitle("Resume synced audiobooks")
                            .setIsBrowsable(true)
                            .setIsPlayable(false)
                            .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_AUDIO_BOOKS)
                            .build()
                    )
                    .build(),
                MediaItem.Builder()
                    .setMediaId(ID_LIBRARY)
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setTitle("${app.currentCreds?.providerDisplayName() ?: "Cloud"} Library")
                            .setSubtitle(app.currentCreds?.rootFolderName ?: "Audiobook Folders")
                            .setIsBrowsable(true)
                            .setIsPlayable(false)
                            .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                            .build()
                    )
                    .build(),
            )

            parentId == ID_CONTINUE -> {
                val records = synchronized(app.syncStateLock) {
                    app.syncState.items.entries
                        .map { it.value.copy(key = it.key) }
                        .sortedByDescending { it.updatedAt }
                }
                records.map { rec ->
                    MediaItem.Builder()
                        .setMediaId("$PREFIX_BOOK${rec.key}")
                        .setMediaMetadata(
                            MediaMetadata.Builder()
                                .setTitle(rec.title.ifBlank { rec.trackName })
                                .setSubtitle("Track ${rec.trackIndex}/${rec.trackCount} · ${NaturalSort.formatClock(rec.posSeconds)}")
                                .setArtist(app.currentCreds?.providerDisplayName()?.let { "GDriveStream · $it" } ?: "GDriveStream Audio")
                                .setIsBrowsable(false)
                                .setIsPlayable(true)
                                .setMediaType(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK)
                                .build()
                        )
                        .build()
                }
            }

            parentId == ID_LIBRARY || parentId.startsWith(PREFIX_FOLDER) -> {
                val creds = app.currentCreds
                val lan = app.currentLan
                val folderId = if (parentId == ID_LIBRARY) {
                    creds?.audioFolderId ?: creds?.rootFolderId ?: (creds?.cloudProvider()?.defaultRootId ?: "root")
                } else {
                    parentId.removePrefix(PREFIX_FOLDER)
                }
                val rawItems = runCatching {
                    if (lan != null) app.kindleLan.listFolder(lan, folderId)
                    else app.driveApi.listFolder(folderId)
                }.getOrDefault(emptyList()).filter { it.isFolder || it.isAudio }

                rawItems.map { item ->
                    if (item.isFolder) {
                        MediaItem.Builder()
                            .setMediaId("$PREFIX_FOLDER${item.id}")
                            .setMediaMetadata(
                                MediaMetadata.Builder()
                                    .setTitle(item.name)
                                    .setSubtitle("Folder")
                                    .setIsBrowsable(true)
                                    .setIsPlayable(false)
                                    .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_AUDIO_BOOKS)
                                    .build()
                            )
                            .build()
                    } else {
                        MediaItem.Builder()
                            .setMediaId("$PREFIX_FILE${item.id}|$folderId")
                            .setMediaMetadata(
                                MediaMetadata.Builder()
                                    .setTitle(item.name)
                                    .setSubtitle(item.ext.uppercase().ifBlank { "Audio" })
                                    .setIsBrowsable(false)
                                    .setIsPlayable(true)
                                    .setMediaType(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK)
                                    .build()
                            )
                            .build()
                    }
                }
            }

            else -> emptyList()
        }
    }

    private suspend fun resolveMediaItemsForAuto(
        app: GdsApp,
        mediaId: String,
        exoPlayer: ExoPlayer,
    ): MediaSession.MediaItemsWithStartPosition {
        val lan = app.currentLan
        val creds = app.currentCreds

        var bookKey = mediaId
        var kind = "file"
        var folderId: String? = null
        var title = "Audiobook"
        var tracks: List<DriveItem> = emptyList()
        var startIdx = 0
        var startMs = 0L
        var speed = 1.0

        when {
            mediaId.startsWith(PREFIX_BOOK) -> {
                bookKey = mediaId.removePrefix(PREFIX_BOOK)
                val rec = synchronized(app.syncStateLock) { app.syncState.items[bookKey] }
                if (rec != null) {
                    kind = rec.kind
                    folderId = rec.folderId
                    title = rec.title.ifBlank { rec.trackName }
                    speed = rec.speed.coerceIn(0.5, 2.0)
                    tracks = runCatching {
                        if (rec.kind == "folder" && !rec.folderId.isNullOrBlank()) {
                            if (lan != null) {
                                app.kindleLan.listFolder(lan, rec.folderId).filter { it.isAudio }
                                    .sortedWith { a, b -> NaturalSort.compare(a.name, b.name) }
                            } else {
                                app.driveApi.listAudioInFolder(rec.folderId)
                            }
                        } else if (rec.trackId.isNotBlank()) {
                            listOf(DriveItem(id = rec.trackId, name = rec.trackName.ifBlank { title }, isAudio = true))
                        } else emptyList()
                    }.getOrDefault(emptyList())

                    val foundIdx = if (rec.trackId.isNotBlank()) tracks.indexOfFirst { it.id == rec.trackId } else rec.trackIndex - 1
                    startIdx = foundIdx.coerceIn(0, maxOf(0, tracks.lastIndex))
                    startMs = (rec.posSeconds - 10L).coerceAtLeast(0L) * 1000L
                }
            }

            mediaId.startsWith(PREFIX_FILE) -> {
                val payload = mediaId.removePrefix(PREFIX_FILE)
                val fileId = payload.substringBefore('|')
                val parentFolderId = payload.substringAfter('|', "").ifBlank { null }
                if (parentFolderId != null) {
                    val siblingTracks = runCatching {
                        if (lan != null) app.kindleLan.listFolder(lan, parentFolderId).filter { it.isAudio }
                        else app.driveApi.listAudioInFolder(parentFolderId)
                    }.getOrDefault(emptyList()).sortedWith { a, b -> NaturalSort.compare(a.name, b.name) }
                    if (siblingTracks.size > 1) {
                        bookKey = parentFolderId
                        kind = "folder"
                        folderId = parentFolderId
                        tracks = siblingTracks
                        startIdx = siblingTracks.indexOfFirst { it.id == fileId }.coerceAtLeast(0)
                        title = siblingTracks.getOrNull(startIdx)?.name ?: "Audiobook"
                    } else {
                        val tr = siblingTracks.firstOrNull() ?: DriveItem(id = fileId, name = "Audiobook", isAudio = true)
                        bookKey = fileId
                        tracks = listOf(tr)
                        title = tr.name
                    }
                } else {
                    val tr = DriveItem(id = fileId, name = "Audiobook", isAudio = true)
                    bookKey = fileId
                    tracks = listOf(tr)
                    title = tr.name
                }
            }
        }

        val resolvedMediaItems = tracks.mapIndexed { i, tr ->
            val streamUrl = if (lan != null) app.kindleLan.buildStreamUrl(lan, tr.id)
            else app.driveApi.buildStreamUrl(tr.id, creds)
            MediaItem.Builder()
                .setMediaId(tr.id)
                .setUri(Uri.parse(streamUrl))
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(tr.name)
                        .setAlbumTitle(title)
                        .setArtist("GDriveStream Audio")
                        .setTrackNumber(i + 1)
                        .setTotalTrackCount(tracks.size)
                        .setMediaType(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK)
                        .build()
                )
                .build()
        }

        val meta = ActiveSessionMeta(
            key = bookKey,
            kind = kind,
            folderId = folderId,
            title = title,
            tracks = tracks,
            speed = speed,
        )
        app.activeSessionMeta = meta
        app.serviceEvents.tryEmit(ServicePlaybackEvent.SessionLoadedFromAuto(meta))
        serviceScope.launch {
            exoPlayer.playbackParameters = PlaybackParameters(speed.toFloat())
        }
        return MediaSession.MediaItemsWithStartPosition(resolvedMediaItems, startIdx, startMs)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? {
        activeInstance = this
        return mediaSession
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        activeInstance = this
        val res = super.onStartCommand(intent, flags, startId)
        val act = intent?.action
        if (act == PlayerWidgetProvider.ACTION_PLAY_PAUSE ||
            act == PlayerWidgetProvider.ACTION_REWIND ||
            act == PlayerWidgetProvider.ACTION_FORWARD
        ) {
            handleWidgetAction(act)
        }
        return res
    }

    private var loudnessEnhancer: LoudnessEnhancer? = null

    fun isCurrentlyPlaying(): Boolean = player?.isPlaying == true

    fun currentTrackIndex(): Int = player?.currentMediaItemIndex ?: 0

    fun currentPositionSeconds(): Long = ((player?.currentPosition ?: 0L) / 1000L).coerceAtLeast(0L)

    fun currentDurationSeconds(): Long {
        val d = player?.duration ?: C.TIME_UNSET
        return if (d != C.TIME_UNSET && d > 0L) d / 1000L else 0L
    }

    fun applyAudioEffects(forceRecreate: Boolean = false) {
        val exo = player ?: return
        val app = application as GdsApp
        val prefs = app.currentUserPrefs
        runCatching { exo.skipSilenceEnabled = prefs.skipSilence }
        val gainMb = prefs.boostDb.coerceIn(0, 12) * 100
        if (forceRecreate) {
            releaseAudioEffects()
        }
        val sessionId = exo.audioSessionId
        if (sessionId == C.AUDIO_SESSION_ID_UNSET || sessionId <= 0) return
        if (gainMb > 0) {
            runCatching {
                val fx = loudnessEnhancer ?: LoudnessEnhancer(sessionId).also { loudnessEnhancer = it }
                fx.setTargetGain(gainMb)
                fx.enabled = true
            }
        } else {
            runCatching { loudnessEnhancer?.enabled = false }
        }
    }

    private fun releaseAudioEffects() {
        runCatching { loudnessEnhancer?.release() }
        loudnessEnhancer = null
    }

    fun handleWidgetAction(action: String) {
        val exo = player ?: return
        val app = application as GdsApp
        val skipMs = app.currentUserPrefs.skipSeconds.coerceAtLeast(5) * 1000L
        when (action) {
            PlayerWidgetProvider.ACTION_REWIND -> {
                if (exo.mediaItemCount > 0) {
                    exo.seekTo(maxOf(0L, exo.currentPosition - skipMs))
                    PlayerWidgetProvider.updateAll(this)
                }
            }
            PlayerWidgetProvider.ACTION_FORWARD -> {
                if (exo.mediaItemCount > 0) {
                    val dur = exo.duration.takeIf { it != C.TIME_UNSET && it > 0L }
                    val target = exo.currentPosition + skipMs
                    exo.seekTo(if (dur != null) minOf(dur - 500L, target).coerceAtLeast(0L) else target)
                    PlayerWidgetProvider.updateAll(this)
                }
            }
            PlayerWidgetProvider.ACTION_PLAY_PAUSE -> {
                if (exo.mediaItemCount > 0) {
                    if (exo.isPlaying) exo.pause() else exo.play()
                    PlayerWidgetProvider.updateAll(this)
                } else {
                    resumeMostRecentForWidget()
                }
            }
        }
    }

    private fun resumeMostRecentForWidget() {
        val app = application as GdsApp
        val recent = synchronized(app.syncStateLock) {
            app.syncState.items.values.maxByOrNull { it.updatedAt }
        } ?: return
        serviceScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val offlineBook = app.offlineDownloads.state.value.books[recent.key]
            val tracks = when {
                offlineBook != null && offlineBook.tracks.isNotEmpty() -> offlineBook.tracks.map { ot ->
                    com.gdrivestream.audio.model.DriveItem(
                        id = ot.id,
                        name = ot.name,
                        mimeType = ot.mimeType,
                        size = ot.sizeBytes,
                        isFolder = false,
                        isAudio = true,
                        ext = ot.ext,
                    )
                }
                recent.kind == "folder" && !recent.folderId.isNullOrBlank() && app.currentCreds != null ->
                    runCatching { app.driveApi.listAudioInFolder(recent.folderId) }.getOrDefault(emptyList())
                recent.trackId != null -> listOf(
                    com.gdrivestream.audio.model.DriveItem(
                        id = recent.trackId,
                        name = recent.trackName.ifBlank { recent.title },
                        mimeType = "audio/mpeg",
                        size = 0L,
                        isFolder = false,
                        isAudio = true,
                        ext = recent.trackName.substringAfterLast('.', ""),
                    )
                )
                else -> emptyList()
            }
            if (tracks.isEmpty()) return@launch
            val coverBytes = app.coverArt.getCachedCoverBytes(recent.key)
            val title = recent.title.ifBlank { tracks.first().name }
            val startIdx = (recent.trackIndex - 1).coerceIn(0, tracks.lastIndex)
            val startMs = maxOf(0L, recent.posSeconds) * 1000L
            val creds = app.currentCreds
            val lan = app.currentLan
            val mediaItems = tracks.mapIndexed { idx, t ->
                val uri = app.offlineDownloads.getOfflineTrackUri(recent.key, t.id)
                    ?: if (creds != null) {
                        app.driveApi.buildStreamUrl(t.id, creds)
                    } else if (lan != null) {
                        "${lan.baseUrl}/stream?id=${com.gdrivestream.audio.data.DriveApiClient.urlEncode(t.id)}&pin=${com.gdrivestream.audio.data.DriveApiClient.urlEncode(lan.pin)}"
                    } else {
                        ""
                    }
                val metaBuilder = MediaMetadata.Builder()
                    .setTitle(t.name)
                    .setAlbumTitle(title)
                    .setArtist("GDriveStream")
                    .setTrackNumber(idx + 1)
                if (coverBytes != null) {
                    metaBuilder.setArtworkData(coverBytes, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
                }
                MediaItem.Builder()
                    .setMediaId(t.id)
                    .setUri(Uri.parse(uri))
                    .setMediaMetadata(metaBuilder.build())
                    .build()
            }.filter { it.localConfiguration?.uri?.toString()?.isNotBlank() == true }
            if (mediaItems.isEmpty()) return@launch
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                val exo = player ?: return@withContext
                val meta = com.gdrivestream.audio.ActiveSessionMeta(
                    key = recent.key,
                    kind = recent.kind,
                    folderId = recent.folderId,
                    title = title,
                    tracks = tracks,
                    speed = recent.speed,
                )
                app.activeSessionMeta = meta
                app.currentTrackChapters = emptyList()
                app.serviceEvents.tryEmit(com.gdrivestream.audio.ServicePlaybackEvent.SessionLoadedFromAuto(meta))
                exo.setMediaItems(mediaItems, minOf(startIdx, mediaItems.lastIndex), startMs)
                exo.playbackParameters = PlaybackParameters(recent.speed.toFloat().coerceIn(0.5f, 2.0f))
                exo.prepare()
                exo.play()
                applyAudioEffects(forceRecreate = false)
                PlayerWidgetProvider.updateAll(this@PlaybackService)
            }
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        if (activeInstance === this) activeInstance = null
        releaseAudioEffects()
        flushAndStopStatsTracking(application as GdsApp)
        serviceScope.cancel()
        mediaSession?.run {
            player.release()
            release()
            mediaSession = null
        }
        player = null
        super.onDestroy()
    }

    companion object {
        @Volatile
        var activeInstance: PlaybackService? = null
            private set

        const val CMD_SKIP_BACK = "com.gdrivestream.audio.CMD_SKIP_BACK"
        const val CMD_SKIP_FWD = "com.gdrivestream.audio.CMD_SKIP_FWD"
        const val CMD_BOOKMARK = "com.gdrivestream.audio.CMD_BOOKMARK"
        const val CMD_REFRESH_LAYOUT = "com.gdrivestream.audio.CMD_REFRESH_LAYOUT"
        const val CMD_SET_CHAPTER_END = "com.gdrivestream.audio.CMD_SET_CHAPTER_END"
        const val CMD_REFRESH_AUDIO_FX = "com.gdrivestream.audio.CMD_REFRESH_AUDIO_FX"

        private const val ID_ROOT = "gds_root"
        private const val ID_CONTINUE = "gds_continue"
        private const val ID_LIBRARY = "gds_library"
        private const val PREFIX_FOLDER = "folder:"
        private const val PREFIX_BOOK = "book:"
        private const val PREFIX_FILE = "file:"
    }
}
