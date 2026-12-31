package com.gdrivestream.audio.ui

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gdrivestream.audio.GdsApp
import com.gdrivestream.audio.data.NaturalSort
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

private enum class PlayerDrawerTab { TRACKS, CHAPTERS, BOOKMARKS }

/**
 * Full-screen Now Playing sheet with Mochy-inspired physics:
 * - Soft ambient radial backdrop behind borderless artwork
 * - Interactive bending grabber handle driven by sheet drag progress
 * - Breathing cover scale & squircle-morph Play/Pause control
 * - Smooth directional track transitions & tabular numeric scrubber
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PlayerScreen(
    ui: MainUiState,
    vm: PlayerControllerViewModel,
    onCollapse: () -> Unit = { vm.closePlayer() },
    grabberBend: () -> Float = { 0f },
    onSheetDragDelta: (Float) -> Unit = {},
    onSheetDragEnd: (Float) -> Unit = {},
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scroll = rememberScrollState()
    var showBookmarkDialog by remember { mutableStateOf(false) }
    var bookmarkLabel by remember { mutableStateOf("") }
    var showSpeedPanel by remember { mutableStateOf(false) }
    var showSleepSheet by remember { mutableStateOf(false) }
    var activeDrawerTab by remember { mutableStateOf<PlayerDrawerTab?>(null) }
    var trackMenuIndex by remember { mutableStateOf<Int?>(null) }

    var flashSkipDelta by remember { mutableIntStateOf(0) }
    var flashSkipNonce by remember { mutableIntStateOf(0) }
    LaunchedEffect(flashSkipNonce) {
        if (flashSkipNonce > 0) {
            delay(850L)
            flashSkipDelta = 0
        }
    }

    val isSleepActive = ui.sleepTimer.minutesRemaining > 0 ||
        ui.sleepTimer.endOfTrack ||
        ui.sleepTimer.endOfChapter

    DisposableEffect(ui.prefs.shakeToExtendSleep, isSleepActive) {
        if (!ui.prefs.shakeToExtendSleep || !isSleepActive) {
            onDispose { }
        } else {
            val sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
            val accel = sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            if (sm == null || accel == null) {
                onDispose { }
            } else {
                var lastShakeAt = 0L
                val listener = object : SensorEventListener {
                    override fun onSensorChanged(event: SensorEvent) {
                        val x = event.values[0]
                        val y = event.values[1]
                        val z = event.values[2]
                        val net = abs(sqrt((x * x + y * y + z * z).toDouble()).toFloat() - SensorManager.GRAVITY_EARTH)
                        if (net > 12.0f) {
                            val now = System.currentTimeMillis()
                            if (now - lastShakeAt > 3000L) {
                                lastShakeAt = now
                                vm.extendSleepTimerMinutes(5)
                            }
                        }
                    }

                    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
                }
                sm.registerListener(listener, accel, SensorManager.SENSOR_DELAY_UI)
                onDispose {
                    sm.unregisterListener(listener)
                }
            }
        }
    }

    if (ui.playlist.isEmpty()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(GdsColors.Bg)
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 8.dp),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp, bottom = 2.dp),
                contentAlignment = Alignment.Center,
            ) {
                SheetGrabber(bend = grabberBend, color = GdsColors.TextMuted.copy(alpha = 0.5f))
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                IconButton(onClick = onCollapse, modifier = Modifier.size(48.dp)) {
                    Icon(
                        imageVector = Icons.Default.KeyboardArrowDown,
                        contentDescription = "Close player",
                        tint = GdsColors.TextPrimary,
                        modifier = Modifier.size(28.dp),
                    )
                }
                Text(
                    text = "Player",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp,
                    color = GdsColors.TextPrimary,
                )
                Spacer(Modifier.size(48.dp))
            }
            Spacer(Modifier.height(36.dp))
            Text(
                text = "Nothing in your queue",
                fontWeight = FontWeight.Bold,
                fontSize = 22.sp,
                color = GdsColors.TextPrimary,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Open an audiobook from Home or browse folders in your Library to start listening.",
                color = GdsColors.TextMuted,
                fontSize = 14.sp,
                lineHeight = 20.sp,
            )
            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = { vm.selectTab(MainTab.LIBRARY) },
                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(7.dp))
                    Text("Library", fontWeight = FontWeight.SemiBold)
                }
                Surface(
                    onClick = { vm.selectTab(MainTab.CONTINUE) },
                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp),
                    shape = RoundedCornerShape(14.dp),
                    color = GdsColors.CardAlt,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Default.Home, contentDescription = null, modifier = Modifier.size(17.dp), tint = GdsColors.TextPrimary)
                        Spacer(Modifier.width(7.dp))
                        Text("Home", fontWeight = FontWeight.SemiBold, color = GdsColors.TextPrimary)
                    }
                }
            }
        }
        return
    }

    val currentTrack = ui.playlist.getOrNull(ui.currentTrackIndex) ?: ui.playlist.first()
    val bookTitle = ui.activeTitle.ifBlank { currentTrack.name }
    val curSec = (ui.positionMs / 1000L).coerceAtLeast(0L)
    val totSec = (ui.durationMs / 1000L).coerceAtLeast(0L)
    val remSec = (totSec - curSec).coerceAtLeast(0L)

    val activeChapterIdx = remember(ui.chapters, curSec) {
        if (ui.chapters.isEmpty()) -1
        else {
            var idx = -1
            for (i in ui.chapters.indices) {
                if (ui.chapters[i].startSeconds <= curSec + 0.5) idx = i else break
            }
            idx
        }
    }
    val activeChapter = ui.chapters.getOrNull(activeChapterIdx)

    val coverKey = ui.activeKey ?: ui.activeFolderId ?: bookTitle
    val app = remember { runCatching { GdsApp.instance }.getOrNull() }
    val coverRevs by (app?.coverArt?.revisions ?: remember { kotlinx.coroutines.flow.MutableStateFlow(emptyMap()) }).collectAsState()
    val coverBytes = remember(coverKey, coverRevs[coverKey]) {
        app?.coverArt?.getCachedCoverBytes(coverKey)
    }
    val rawAmbient = remember(coverBytes, bookTitle) {
        extractAmbientColor(coverBytes, bookTitle)
    }
    val ambientColor by animateColorAsState(
        targetValue = rawAmbient,
        animationSpec = GdsMotion.ColorCrossfadeTween,
        label = "playerAmbient",
    )

    val isBookDone = ui.activeKey != null && ui.finishedIds.contains(ui.activeKey)
    val bookKey = ui.activeKey
    val isDl = bookKey != null && ui.offlineState.activeDownload?.key == bookKey
    val isOffline = bookKey != null && ui.offlineState.books.containsKey(bookKey)

    var draggingSlider by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    val sliderPos = if (draggingSlider) {
        dragFraction
    } else if (totSec > 0L) {
        (ui.positionMs.toFloat() / ui.durationMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }

    val skipSeconds = ui.prefs.skipSeconds
    val speedLabel = String.format(Locale.US, "%.2f", ui.speed).trimEnd('0').trimEnd('.') + "x"

    // Breathing cover scale & elevation (shrinks calmly when paused, swells back when playing)
    val coverBreathScale by animateFloatAsState(
        targetValue = if (ui.isPlaying) 1f else 0.89f,
        animationSpec = GdsMotion.CoverBreathSpring,
        label = "coverBreath",
    )
    val coverShadow by animateDpAsState(
        targetValue = if (ui.isPlaying) 20.dp else 6.dp,
        animationSpec = GdsMotion.SquircleMorphSpring,
        label = "coverShadow",
    )
    val playCornerRadius by animateDpAsState(
        targetValue = if (ui.isPlaying) 22.dp else 36.dp,
        animationSpec = GdsMotion.SquircleMorphSpring,
        label = "squircleMorph",
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(GdsColors.Bg),
    ) {
        AmbientBackdropWash(
            accentColor = ambientColor,
            baseColor = GdsColors.Bg,
            isLight = GdsColors.isLight,
            isPlaying = ui.isPlaying,
            modifier = Modifier.fillMaxSize(),
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .verticalScroll(scroll)
                .padding(horizontal = 20.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Grabber & Minimal Header supporting 1:1 vertical drag dismissal
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .pointerInput(Unit) {
                        val tracker = VelocityTracker()
                        detectVerticalDragGestures(
                            onDragStart = { tracker.resetTracking() },
                            onVerticalDrag = { change, dragAmount ->
                                change.consume()
                                tracker.addPosition(change.uptimeMillis, change.position)
                                onSheetDragDelta(dragAmount)
                            },
                            onDragEnd = {
                                val vy = tracker.calculateVelocity().y
                                onSheetDragEnd(vy)
                            },
                            onDragCancel = { onSheetDragEnd(0f) },
                        )
                    },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier.padding(top = 4.dp, bottom = 2.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    SheetGrabber(
                        bend = grabberBend,
                        color = GdsColors.TextMuted.copy(alpha = 0.55f),
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    IconButton(onClick = onCollapse, modifier = Modifier.size(48.dp)) {
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowDown,
                            contentDescription = "Minimize player",
                            tint = GdsColors.TextPrimary,
                            modifier = Modifier.size(28.dp),
                        )
                    }
                    Text(
                        text = if (ui.playlist.size > 1) {
                            "Track ${ui.currentTrackIndex + 1} of ${ui.playlist.size}"
                        } else {
                            ui.creds?.providerDisplayName() ?: "Local Audio"
                        },
                        fontSize = 12.sp,
                        color = GdsColors.TextMuted,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                    )
                    if (bookKey != null) {
                        IconButton(
                            onClick = {
                                if (isDl) vm.cancelOfflineDownload(bookKey)
                                else vm.downloadActiveAudiobook()
                            },
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                imageVector = when {
                                    isDl -> Icons.Default.Close
                                    isOffline -> Icons.Default.DownloadDone
                                    else -> Icons.Default.Download
                                },
                                contentDescription = when {
                                    isDl -> "Cancel offline download"
                                    isOffline -> "Downloaded offline"
                                    else -> "Download audiobook for offline playback"
                                },
                                tint = when {
                                    isDl -> GdsColors.DangerText
                                    isOffline -> GdsColors.Green
                                    else -> GdsColors.TextPrimary
                                },
                            )
                        }
                    } else {
                        Spacer(Modifier.size(48.dp))
                    }
                }
            }

            val activeDl = if (isDl) ui.offlineState.activeDownload else null
            if (activeDl != null) {
                Spacer(Modifier.height(4.dp))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = GdsColors.DownloadBg,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "Saving offline: Track ${activeDl.completedTracks + 1}/${activeDl.totalTracks}",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                color = GdsColors.BlueBadgeText,
                            )
                            Text(
                                text = NaturalSort.formatBytes(activeDl.bytesDownloaded),
                                fontSize = 11.sp,
                                color = GdsColors.TextMuted,
                                style = TextStyle(fontFeatureSettings = "tnum"),
                            )
                        }
                        Spacer(Modifier.height(5.dp))
                        LinearProgressIndicator(
                            progress = {
                                ((activeDl.completedTracks + activeDl.currentTrackFraction) / activeDl.totalTracks.coerceAtLeast(1))
                                    .coerceIn(0f, 1f)
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(3.5.dp)
                                .clip(RoundedCornerShape(4.dp)),
                            color = GdsColors.Accent,
                            trackColor = GdsColors.CardAlt,
                        )
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            // Cover Art Stage with breathing motion & directional track slide
            Box(
                modifier = Modifier
                    .size(248.dp)
                    .pointerInput(skipSeconds) {
                        detectTapGestures(
                            onDoubleTap = { offset ->
                                val delta = if (offset.x < size.width / 2f) -skipSeconds else skipSeconds
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                vm.seekRelativeSeconds(delta)
                                flashSkipDelta = delta
                                flashSkipNonce++
                            },
                        )
                    },
                contentAlignment = Alignment.Center,
            ) {
                AnimatedContent(
                    targetState = ui.currentTrackIndex,
                    transitionSpec = {
                        val forward = targetState >= initialState
                        val inOffset: (Int) -> Int = { w -> if (forward) (w * 0.22f).roundToInt() else -(w * 0.22f).roundToInt() }
                        val outOffset: (Int) -> Int = { w -> if (forward) -(w * 0.14f).roundToInt() else (w * 0.14f).roundToInt() }
                        (slideInHorizontally(animationSpec = GdsMotion.CalmSlideTween, initialOffsetX = inOffset) +
                            fadeIn(animationSpec = GdsMotion.CalmFadeTween)) togetherWith
                            (slideOutHorizontally(animationSpec = GdsMotion.CalmSlideTween, targetOffsetX = outOffset) +
                                fadeOut(animationSpec = GdsMotion.CalmFadeTween))
                    },
                    label = "trackArtwork",
                ) { idx ->
                    val displayTrack = ui.playlist.getOrNull(idx) ?: currentTrack
                    Surface(
                        shape = RoundedCornerShape(22.dp),
                        shadowElevation = coverShadow,
                        color = Color.Transparent,
                        modifier = Modifier.graphicsLayer {
                            scaleX = coverBreathScale
                            scaleY = coverBreathScale
                        },
                    ) {
                        BookCoverArt(
                            title = bookTitle,
                            size = 248.dp,
                            cornerRadius = 22.dp,
                            fontSize = 46.sp,
                            isActive = false,
                            coverKey = ui.activeKey,
                            coverFolderId = ui.activeFolderId,
                            coverSampleTrack = displayTrack,
                        )
                    }
                }

                // Double-tap skip feedback pill
                androidx.compose.animation.AnimatedVisibility(
                    visible = flashSkipDelta != 0,
                    enter = fadeIn(GdsMotion.CalmFadeTween),
                    exit = fadeOut(GdsMotion.CalmFadeTween),
                    modifier = Modifier
                        .align(if (flashSkipDelta < 0) Alignment.CenterStart else Alignment.CenterEnd)
                        .padding(horizontal = 12.dp),
                ) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = Color.Black.copy(alpha = 0.72f),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = if (flashSkipDelta < 0) Icons.Default.FastRewind else Icons.Default.FastForward,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = if (flashSkipDelta > 0) "+${flashSkipDelta}s" else "${flashSkipDelta}s",
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                style = TextStyle(fontFeatureSettings = "tnum"),
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(22.dp))

            // Title & Track / Chapter Line
            Text(
                text = bookTitle,
                color = GdsColors.TextPrimary,
                fontWeight = FontWeight.Bold,
                fontSize = 20.sp,
                lineHeight = 25.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = currentTrack.name,
                color = GdsColors.TextMuted,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )

            if (activeChapter != null) {
                Spacer(Modifier.height(8.dp))
                val chapInteract = remember { MutableInteractionSource() }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = GdsColors.CardAlt,
                    onClick = { activeDrawerTab = PlayerDrawerTab.CHAPTERS },
                    interactionSource = chapInteract,
                    modifier = Modifier.pressDetent(chapInteract, pressedScale = 0.95f),
                ) {
                    Text(
                        text = "Ch ${activeChapterIdx + 1}/${ui.chapters.size} · ${activeChapter.title}",
                        color = GdsColors.Accent,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                    )
                }
            }

            Spacer(Modifier.height(14.dp))

            // Scrubber Slider
            Slider(
                value = sliderPos,
                onValueChange = { frac ->
                    draggingSlider = true
                    dragFraction = frac.coerceIn(0f, 1f)
                },
                onValueChangeFinished = {
                    if (totSec > 0L) {
                        vm.seekToMs((dragFraction * ui.durationMs.toFloat()).toLong())
                    }
                    draggingSlider = false
                },
                enabled = totSec > 0L,
                colors = SliderDefaults.colors(
                    thumbColor = ambientColor,
                    activeTrackColor = ambientColor,
                    inactiveTrackColor = GdsColors.CardAlt,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                val previewSec = if (draggingSlider && totSec > 0L) (dragFraction * totSec).toLong() else curSec
                Text(
                    text = NaturalSort.formatClock(previewSec),
                    color = GdsColors.TextMuted,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                )
                Text(
                    text = if (totSec > 0L) "-${NaturalSort.formatClock(remSec)} · ${NaturalSort.formatClock(totSec)}" else "--:--",
                    color = GdsColors.TextMuted,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                )
            }

            Spacer(Modifier.height(16.dp))

            // Transport Controls (borderless open controls + Mochy squircle Play/Pause morph)
            val prevInteract = remember { MutableInteractionSource() }
            val rewInteract = remember { MutableInteractionSource() }
            val playInteract = remember { MutableInteractionSource() }
            val fwdInteract = remember { MutableInteractionSource() }
            val nextInteract = remember { MutableInteractionSource() }
            val playFg = if (ambientColor.luminance() > 0.58f) Color(0xFF12151C) else Color.White

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        vm.skipTrack(-1)
                    },
                    enabled = ui.playlist.size > 1,
                    interactionSource = prevInteract,
                    modifier = Modifier
                        .size(48.dp)
                        .pressDetent(prevInteract, pressedScale = 0.88f),
                ) {
                    Icon(
                        imageVector = Icons.Default.SkipPrevious,
                        contentDescription = "Previous track",
                        tint = if (ui.playlist.size > 1) GdsColors.TextPrimary else GdsColors.TextMuted.copy(alpha = 0.35f),
                        modifier = Modifier.size(30.dp),
                    )
                }

                Box(
                    modifier = Modifier
                        .size(54.dp)
                        .pressDetent(rewInteract, pressedScale = 0.88f)
                        .clip(RoundedCornerShape(16.dp))
                        .clickable(
                            interactionSource = rewInteract,
                            indication = null,
                        ) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            vm.seekRelativeSeconds(-skipSeconds)
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            imageVector = Icons.Default.FastRewind,
                            contentDescription = "Rewind $skipSeconds seconds",
                            tint = GdsColors.TextPrimary,
                            modifier = Modifier.size(24.dp),
                        )
                        Text(
                            text = "${skipSeconds}s",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Medium,
                            color = GdsColors.TextMuted,
                            style = TextStyle(fontFeatureSettings = "tnum"),
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(playCornerRadius),
                    color = ambientColor,
                    shadowElevation = if (ui.isPlaying) 10.dp else 4.dp,
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        vm.togglePlayPause()
                    },
                    interactionSource = playInteract,
                    modifier = Modifier
                        .size(72.dp)
                        .pressDetent(playInteract, pressedScale = 0.91f),
                ) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (ui.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = if (ui.isPlaying) "Pause" else "Play",
                            tint = playFg,
                            modifier = Modifier.size(36.dp),
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .size(54.dp)
                        .pressDetent(fwdInteract, pressedScale = 0.88f)
                        .clip(RoundedCornerShape(16.dp))
                        .clickable(
                            interactionSource = fwdInteract,
                            indication = null,
                        ) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            vm.seekRelativeSeconds(skipSeconds)
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            imageVector = Icons.Default.FastForward,
                            contentDescription = "Forward $skipSeconds seconds",
                            tint = GdsColors.TextPrimary,
                            modifier = Modifier.size(24.dp),
                        )
                        Text(
                            text = "${skipSeconds}s",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Medium,
                            color = GdsColors.TextMuted,
                            style = TextStyle(fontFeatureSettings = "tnum"),
                        )
                    }
                }

                IconButton(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        vm.skipTrack(1)
                    },
                    enabled = ui.playlist.size > 1,
                    interactionSource = nextInteract,
                    modifier = Modifier
                        .size(48.dp)
                        .pressDetent(nextInteract, pressedScale = 0.88f),
                ) {
                    Icon(
                        imageVector = Icons.Default.SkipNext,
                        contentDescription = "Next track",
                        tint = if (ui.playlist.size > 1) GdsColors.TextPrimary else GdsColors.TextMuted.copy(alpha = 0.35f),
                        modifier = Modifier.size(30.dp),
                    )
                }
            }

            Spacer(Modifier.height(20.dp))

            // Quiet borderless utility actions strip
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val speedHighlighted = abs(ui.speed - 1.0) > 0.02 || ui.prefs.boostDb > 0 || ui.prefs.skipSilence
                PlayerUtilityButton(
                    modifier = Modifier.weight(1f),
                    icon = Icons.Default.Speed,
                    label = speedLabel,
                    isHighlighted = speedHighlighted,
                    highlightBg = GdsColors.AccentSoft,
                    highlightText = GdsColors.Accent,
                    onClick = { showSpeedPanel = !showSpeedPanel },
                )

                val sleepPillText = when {
                    ui.sleepTimer.endOfChapter -> "Ch End"
                    ui.sleepTimer.endOfTrack -> "Trk End"
                    ui.sleepTimer.minutesRemaining > 0 -> "${ui.sleepTimer.minutesRemaining}m"
                    else -> "Sleep"
                }
                PlayerUtilityButton(
                    modifier = Modifier.weight(1f),
                    icon = Icons.Default.Bedtime,
                    label = sleepPillText,
                    isHighlighted = isSleepActive,
                    highlightBg = GdsColors.BlueBadgeBg,
                    highlightText = GdsColors.BlueBadgeText,
                    onClick = { showSleepSheet = true },
                )

                PlayerUtilityButton(
                    modifier = Modifier.weight(1f),
                    icon = Icons.Default.BookmarkAdd,
                    label = "Mark",
                    onClick = {
                        bookmarkLabel = ""
                        showBookmarkDialog = true
                    },
                )

                PlayerUtilityButton(
                    modifier = Modifier.weight(1f),
                    icon = Icons.Default.CheckCircle,
                    label = if (isBookDone) "Done ✓" else "Done",
                    isHighlighted = isBookDone,
                    highlightBg = GdsColors.GreenBg,
                    highlightText = GdsColors.GreenText,
                    onClick = { vm.toggleMarkFinished() },
                )
            }

            // Expandable Speed + Audio Enhancement Panel
            AnimatedVisibility(
                visible = showSpeedPanel,
                enter = fadeIn(GdsMotion.CalmFadeTween) + expandVertically(GdsMotion.CalmSizeSpring),
                exit = fadeOut(GdsMotion.CalmFadeTween) + shrinkVertically(GdsMotion.CalmSizeSpring),
            ) {
                Column(modifier = Modifier.padding(top = 12.dp)) {
                    GdsCard(containerColor = GdsColors.CardAlt, contentPadding = 14.dp) {
                        Text(
                            text = "Speed & Audio",
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp,
                            color = GdsColors.TextPrimary,
                        )
                        Spacer(Modifier.height(10.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            listOf(0.8, 1.0, 1.15, 1.25, 1.5, 1.75, 2.0).forEach { spVal ->
                                val selected = abs(ui.speed - spVal) < 0.03
                                val label = String.format(Locale.US, "%.2f", spVal).trimEnd('0').trimEnd('.') + "x"
                                val chipInteract = remember { MutableInteractionSource() }
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (selected) GdsColors.Accent else GdsColors.Card,
                                    onClick = { vm.setSpeed(spVal) },
                                    interactionSource = chipInteract,
                                    modifier = Modifier.pressDetent(chipInteract, pressedScale = 0.94f),
                                ) {
                                    Text(
                                        text = label,
                                        color = if (selected) Color.White else GdsColors.TextPrimary,
                                        fontSize = 12.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        style = TextStyle(fontFeatureSettings = "tnum"),
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(Icons.AutoMirrored.Filled.VolumeUp, contentDescription = null, tint = GdsColors.TextMuted, modifier = Modifier.size(16.dp))
                            Text("Loudness Boost", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = GdsColors.TextMuted)
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(0, 3, 6, 9, 12).forEach { db ->
                                val selected = ui.prefs.boostDb == db
                                Surface(
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (selected) GdsColors.Accent else GdsColors.Card,
                                    onClick = { vm.setBoostDb(db) },
                                ) {
                                    Text(
                                        text = if (db == 0) "Off" else "+${db}dB",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (selected) Color.White else GdsColors.TextPrimary,
                                        style = TextStyle(fontFeatureSettings = "tnum"),
                                        modifier = Modifier.padding(vertical = 8.dp).fillMaxWidth(),
                                        textAlign = TextAlign.Center,
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Trim long pauses", fontSize = 13.sp, color = GdsColors.TextPrimary)
                            Switch(
                                checked = ui.prefs.skipSilence,
                                onCheckedChange = { vm.setSkipSilence(it) },
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            // Unified Segmented Bar for Tracks / Chapters / Notes
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = GdsColors.CardAlt,
                border = if (GdsColors.isAmoled) BorderStroke(0.75.dp, GdsColors.Border) else null,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PlayerSegmentTrigger(
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                        icon = Icons.AutoMirrored.Filled.QueueMusic,
                        label = "Tracks (${ui.playlist.size})",
                        onClick = { activeDrawerTab = PlayerDrawerTab.TRACKS },
                    )
                    Box(Modifier.width(0.5.dp).height(20.dp).background(GdsColors.Border))
                    PlayerSegmentTrigger(
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                        icon = Icons.AutoMirrored.Filled.List,
                        label = "Chapters (${ui.chapters.size})",
                        onClick = { activeDrawerTab = PlayerDrawerTab.CHAPTERS },
                    )
                    Box(Modifier.width(0.5.dp).height(20.dp).background(GdsColors.Border))
                    PlayerSegmentTrigger(
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                        icon = Icons.Default.Bookmarks,
                        label = "Notes (${ui.bookmarks.size})",
                        onClick = { activeDrawerTab = PlayerDrawerTab.BOOKMARKS },
                    )
                }
            }

            Spacer(Modifier.height(18.dp))
        }
    }

    // Sleep Timer Modal Bottom Sheet
    if (showSleepSheet) {
        val sleepSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showSleepSheet = false },
            sheetState = sleepSheetState,
            containerColor = GdsColors.SurfaceElevated,
            contentColor = GdsColors.TextPrimary,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text("Sleep Timer", fontWeight = FontWeight.Bold, fontSize = 18.sp, color = GdsColors.TextPrimary)
                        Text(ui.sleepTimer.label, fontSize = 12.sp, color = if (isSleepActive) GdsColors.Accent else GdsColors.TextMuted)
                    }
                    Surface(
                        onClick = { vm.extendSleepTimerMinutes(5) },
                        shape = RoundedCornerShape(10.dp),
                        color = GdsColors.AccentSoft,
                        modifier = Modifier.defaultMinSize(minHeight = 42.dp),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp), tint = GdsColors.Accent)
                            Text("+5 min", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = GdsColors.Accent)
                        }
                    }
                }

                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SleepPresetChip(
                        label = "Off",
                        selected = !isSleepActive,
                        onClick = {
                            vm.clearSleepTimer()
                            showSleepSheet = false
                        },
                    )
                    listOf(15, 30, 45, 60, 90).forEach { mins ->
                        SleepPresetChip(
                            label = "$mins min",
                            selected = !ui.sleepTimer.endOfTrack && !ui.sleepTimer.endOfChapter && ui.sleepTimer.minutesRemaining == mins,
                            onClick = {
                                vm.setSleepTimerMinutes(mins)
                                showSleepSheet = false
                            },
                        )
                    }
                    SleepPresetChip(
                        label = "End of Track",
                        selected = ui.sleepTimer.endOfTrack,
                        onClick = {
                            vm.setSleepEndOfTrack()
                            showSleepSheet = false
                        },
                    )
                    SleepPresetChip(
                        label = "End of Chapter",
                        selected = ui.sleepTimer.endOfChapter,
                        onClick = {
                            vm.setSleepEndOfChapter()
                            showSleepSheet = false
                        },
                    )
                }

                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = GdsColors.CardAlt,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Shake to extend +5 min", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = GdsColors.TextPrimary)
                            Text("Gently shake phone while sleep timer runs", fontSize = 11.sp, color = GdsColors.TextMuted)
                        }
                        Switch(
                            checked = ui.prefs.shakeToExtendSleep,
                            onCheckedChange = { vm.setShakeToExtendSleep(it) },
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
            }
        }
    }

    // Tracks / Chapters / Bookmarks Modal Bottom Sheet
    activeDrawerTab?.let { sheetTab ->
        val drawerState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { activeDrawerTab = null },
            sheetState = drawerState,
            containerColor = GdsColors.SurfaceElevated,
            contentColor = GdsColors.TextPrimary,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp)
                    .height(440.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = GdsColors.CardAlt,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        listOf(
                            PlayerDrawerTab.TRACKS to "Tracks (${ui.playlist.size})",
                            PlayerDrawerTab.CHAPTERS to "Chapters (${ui.chapters.size})",
                            PlayerDrawerTab.BOOKMARKS to "Notes (${ui.bookmarks.size})",
                        ).forEach { (tab, title) ->
                            val selected = sheetTab == tab
                            Surface(
                                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 40.dp),
                                shape = RoundedCornerShape(9.dp),
                                color = if (selected) GdsColors.Accent else Color.Transparent,
                                onClick = { activeDrawerTab = tab },
                            ) {
                                Box(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp, horizontal = 6.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = title,
                                        fontSize = 12.sp,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                        color = if (selected) Color.White else GdsColors.TextMuted,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))

                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    when (sheetTab) {
                        PlayerDrawerTab.TRACKS -> {
                            itemsIndexed(ui.playlist, key = { idx, t -> "${idx}_${t.id}" }) { idx, track ->
                                val isCur = idx == ui.currentTrackIndex
                                val isDone = ui.finishedIds.contains(track.id)
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = if (isCur) GdsColors.ActiveCardBg else Color.Transparent,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            vm.selectTrack(idx)
                                            activeDrawerTab = null
                                        },
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        if (isCur) {
                                            Box(modifier = Modifier.width(24.dp), contentAlignment = Alignment.Center) {
                                                MiniEqualizerBars(isPlaying = ui.isPlaying, color = GdsColors.Accent, maxHeight = 12.dp)
                                            }
                                        } else {
                                            Text(
                                                text = "${idx + 1}",
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Medium,
                                                color = GdsColors.TextMuted,
                                                style = TextStyle(fontFeatureSettings = "tnum"),
                                                modifier = Modifier.width(24.dp),
                                            )
                                        }
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = track.name,
                                                fontSize = 13.sp,
                                                fontWeight = if (isCur) FontWeight.SemiBold else FontWeight.Normal,
                                                color = if (isCur) GdsColors.Accent else GdsColors.TextPrimary,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            if (track.size > 0L || isDone) {
                                                Text(
                                                    text = buildString {
                                                        if (track.size > 0L) append(NaturalSort.formatBytes(track.size))
                                                        if (isDone) {
                                                            if (isNotEmpty()) append(" · ")
                                                            append("Finished")
                                                        }
                                                    },
                                                    fontSize = 11.sp,
                                                    color = if (isDone) GdsColors.GreenText else GdsColors.TextMuted,
                                                    style = TextStyle(fontFeatureSettings = "tnum"),
                                                )
                                            }
                                        }
                                        if (ui.playlist.size > 1) {
                                            IconButton(
                                                onClick = { trackMenuIndex = idx },
                                                modifier = Modifier.size(48.dp),
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Default.MoreVert,
                                                    contentDescription = "Reorder or play ${track.name}",
                                                    tint = GdsColors.TextMuted,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        PlayerDrawerTab.CHAPTERS -> {
                            if (ui.chapters.isEmpty()) {
                                item {
                                    Text(
                                        text = "No chapters found inside this audio file.",
                                        color = GdsColors.TextMuted,
                                        fontSize = 13.sp,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 20.dp),
                                    )
                                }
                            } else {
                                itemsIndexed(ui.chapters) { idx, ch ->
                                    val isCur = idx == activeChapterIdx
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = if (isCur) GdsColors.ActiveCardBg else Color.Transparent,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                vm.seekToMs((ch.startSeconds * 1000.0).toLong())
                                                activeDrawerTab = null
                                            },
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 12.dp, vertical = 12.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                        ) {
                                            Text(
                                                text = ch.title.ifBlank { "Chapter ${idx + 1}" },
                                                fontSize = 13.sp,
                                                fontWeight = if (isCur) FontWeight.SemiBold else FontWeight.Normal,
                                                color = if (isCur) GdsColors.Accent else GdsColors.TextPrimary,
                                                modifier = Modifier.weight(1f),
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Spacer(Modifier.width(12.dp))
                                            Text(
                                                text = NaturalSort.formatClock(ch.startSeconds.toLong()),
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Medium,
                                                color = if (isCur) GdsColors.Accent else GdsColors.TextMuted,
                                                style = TextStyle(fontFeatureSettings = "tnum"),
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        PlayerDrawerTab.BOOKMARKS -> {
                            if (ui.bookmarks.isEmpty()) {
                                item {
                                    Text(
                                        text = "No bookmarks yet. Tap Mark while listening to save a position.",
                                        color = GdsColors.TextMuted,
                                        fontSize = 13.sp,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 20.dp),
                                    )
                                }
                            } else {
                                itemsIndexed(ui.bookmarks) { _, bm ->
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = GdsColors.CardAlt,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                vm.jumpBookmark(bm)
                                                activeDrawerTab = null
                                            },
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(start = 14.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = bm.name.ifBlank { "Bookmark" },
                                                    fontSize = 13.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = GdsColors.TextPrimary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                Text(
                                                    text = "Track ${bm.trackIndex} · ${NaturalSort.formatClock(bm.posSeconds)}",
                                                    fontSize = 11.sp,
                                                    color = GdsColors.Accent,
                                                    style = TextStyle(fontFeatureSettings = "tnum"),
                                                )
                                            }
                                            IconButton(
                                                onClick = { vm.deleteBookmark(bm) },
                                                modifier = Modifier.size(48.dp),
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Default.DeleteOutline,
                                                    contentDescription = "Delete bookmark",
                                                    tint = GdsColors.DangerText,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Track Context Menu Dialog
    trackMenuIndex?.let { menuIdx ->
        val track = ui.playlist.getOrNull(menuIdx)
        if (track != null) {
            AlertDialog(
                onDismissRequest = { trackMenuIndex = null },
                containerColor = GdsColors.Card,
                titleContentColor = GdsColors.TextPrimary,
                title = { Text("Track ${menuIdx + 1}: ${track.name}") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                trackMenuIndex = null
                                vm.selectTrack(menuIdx)
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Play")
                        }
                        if (menuIdx > 0) {
                            OutlinedButton(
                                onClick = {
                                    trackMenuIndex = null
                                    vm.moveTrack(menuIdx, menuIdx - 1)
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Move Up")
                            }
                        }
                        if (menuIdx < ui.playlist.lastIndex) {
                            OutlinedButton(
                                onClick = {
                                    trackMenuIndex = null
                                    vm.moveTrack(menuIdx, menuIdx + 1)
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Move Down")
                            }
                        }
                    }
                },
                confirmButton = {},
                dismissButton = {
                    TextButton(onClick = { trackMenuIndex = null }) {
                        Text("Cancel", color = GdsColors.TextMuted)
                    }
                },
            )
        } else {
            trackMenuIndex = null
        }
    }

    if (showBookmarkDialog) {
        AlertDialog(
            onDismissRequest = { showBookmarkDialog = false },
            containerColor = GdsColors.Card,
            titleContentColor = GdsColors.TextPrimary,
            title = { Text("Bookmark at ${NaturalSort.formatClock(curSec)}") },
            text = {
                OutlinedTextField(
                    value = bookmarkLabel,
                    onValueChange = { bookmarkLabel = it },
                    placeholder = { Text("Optional note") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(onClick = {
                    showBookmarkDialog = false
                    vm.addBookmark(bookmarkLabel)
                }) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { showBookmarkDialog = false }) {
                    Text("Cancel", color = GdsColors.TextMuted)
                }
            },
        )
    }
}

@Composable
private fun SleepPresetChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val interact = remember { MutableInteractionSource() }
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (selected) GdsColors.Accent else GdsColors.CardAlt,
        onClick = onClick,
        interactionSource = interact,
        modifier = Modifier
            .defaultMinSize(minHeight = 44.dp)
            .pressDetent(interact, pressedScale = 0.94f),
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                fontSize = 13.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (selected) Color.White else GdsColors.TextPrimary,
            )
        }
    }
}

@Composable
private fun PlayerUtilityButton(
    modifier: Modifier = Modifier,
    icon: ImageVector,
    label: String,
    isHighlighted: Boolean = false,
    highlightBg: Color? = null,
    highlightText: Color? = null,
    onClick: () -> Unit,
) {
    val bg = if (isHighlighted) (highlightBg ?: GdsColors.CardAlt) else GdsColors.CardAlt
    val fg = if (isHighlighted) (highlightText ?: GdsColors.TextPrimary) else GdsColors.TextPrimary
    val interact = remember { MutableInteractionSource() }
    Surface(
        modifier = modifier
            .defaultMinSize(minHeight = 48.dp)
            .pressDetent(interact, pressedScale = 0.94f),
        shape = RoundedCornerShape(12.dp),
        color = bg,
        border = if (GdsColors.isAmoled) BorderStroke(0.75.dp, GdsColors.Border) else null,
        onClick = onClick,
        interactionSource = interact,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = fg,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = label,
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium,
                color = fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun PlayerSegmentTrigger(
    modifier: Modifier = Modifier,
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    val interact = remember { MutableInteractionSource() }
    Row(
        modifier = modifier
            .pressDetent(interact, pressedScale = 0.96f)
            .clickable(interactionSource = interact, indication = null, onClick = onClick)
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Icon(icon, contentDescription = null, tint = GdsColors.Accent, modifier = Modifier.size(15.dp))
        Spacer(Modifier.width(5.dp))
        Text(
            text = label,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            color = GdsColors.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
