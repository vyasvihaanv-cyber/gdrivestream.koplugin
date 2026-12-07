package com.gdrivestream.audio.player

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Bundle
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
                if (isPlaying) {
                    startStatsTracking(app)
                } else {
                    flushAndStopStatsTracking(app)
                }
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                    chapterEndMs = 0L
                    app.sleepTimer.clearEndOfChapter()
                    if (app.sleepTimer.clearEndOfTrack()) {
                        exoPlayer.pause()
                    }
                }
            }
        })

        app.sleepTimer.setOnExpired {
            exoPlayer.pause()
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

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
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
        const val CMD_SKIP_BACK = "com.gdrivestream.audio.CMD_SKIP_BACK"
        const val CMD_SKIP_FWD = "com.gdrivestream.audio.CMD_SKIP_FWD"
        const val CMD_BOOKMARK = "com.gdrivestream.audio.CMD_BOOKMARK"
        const val CMD_REFRESH_LAYOUT = "com.gdrivestream.audio.CMD_REFRESH_LAYOUT"
        const val CMD_SET_CHAPTER_END = "com.gdrivestream.audio.CMD_SET_CHAPTER_END"

        private const val ID_ROOT = "gds_root"
        private const val ID_CONTINUE = "gds_continue"
        private const val ID_LIBRARY = "gds_library"
        private const val PREFIX_FOLDER = "folder:"
        private const val PREFIX_BOOK = "book:"
        private const val PREFIX_FILE = "file:"
    }
}
