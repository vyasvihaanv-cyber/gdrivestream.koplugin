package com.gdrivestream.audio.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.view.View
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import com.gdrivestream.audio.GdsApp
import com.gdrivestream.audio.R
import com.gdrivestream.audio.data.NaturalSort
import com.gdrivestream.audio.player.PlaybackService
import com.gdrivestream.audio.ui.MainActivity

class PlayerWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        for (id in appWidgetIds) {
            appWidgetManager.updateAppWidget(id, buildRemoteViews(context))
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val action = intent.action ?: return
        if (action == ACTION_PLAY_PAUSE || action == ACTION_REWIND || action == ACTION_FORWARD) {
            val activeService = PlaybackService.activeInstance
            if (activeService != null) {
                activeService.handleWidgetAction(action)
            } else {
                val svcIntent = Intent(context, PlaybackService::class.java).apply {
                    this.action = action
                }
                runCatching {
                    ContextCompat.startForegroundService(context, svcIntent)
                }
            }
            updateAll(context)
        }
    }

    companion object {
        const val ACTION_PLAY_PAUSE = "com.gdrivestream.audio.WIDGET_PLAY_PAUSE"
        const val ACTION_REWIND = "com.gdrivestream.audio.WIDGET_REWIND"
        const val ACTION_FORWARD = "com.gdrivestream.audio.WIDGET_FORWARD"

        fun updateAll(context: Context) {
            runCatching {
                val mgr = AppWidgetManager.getInstance(context)
                val ids = mgr.getAppWidgetIds(ComponentName(context, PlayerWidgetProvider::class.java))
                if (ids.isEmpty()) return
                val views = buildRemoteViews(context)
                for (id in ids) {
                    mgr.updateAppWidget(id, views)
                }
            }
        }

        private fun buildRemoteViews(context: Context): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_player)
            val app = context.applicationContext as? GdsApp
            val service = PlaybackService.activeInstance
            val meta = app?.activeSessionMeta

            val recentTop = if (meta == null && app != null) {
                synchronized(app.syncStateLock) {
                    app.syncState.items.values.maxByOrNull { it.updatedAt }
                }
            } else null

            val title = meta?.title?.takeIf { it.isNotBlank() }
                ?: recentTop?.title?.takeIf { it.isNotBlank() }
                ?: recentTop?.trackName
                ?: "GDriveStream Audio"

            val trackName = if (meta != null && service != null) {
                val idx = service.currentTrackIndex().coerceAtLeast(0)
                val tr = meta.tracks.getOrNull(idx)
                "Track ${idx + 1}/${meta.tracks.size}: ${tr?.name ?: ""}"
            } else if (recentTop != null) {
                "Track ${recentTop.trackIndex}/${recentTop.trackCount} · Tap Play to resume"
            } else {
                "Tap to pick an audiobook"
            }

            val isPlaying = service?.isCurrentlyPlaying() == true
            val posSec = service?.currentPositionSeconds() ?: recentTop?.posSeconds ?: 0L
            val durSec = service?.currentDurationSeconds()?.takeIf { it > 0L } ?: recentTop?.durationSeconds ?: 0L
            val timeText = buildString {
                if (posSec > 0L || durSec > 0L) {
                    append(NaturalSort.formatClock(posSec))
                    if (durSec > 0L) append(" / ${NaturalSort.formatClock(durSec)}")
                }
                val speed = meta?.speed ?: recentTop?.speed ?: 1.0
                if (kotlin.math.abs(speed - 1.0) >= 0.01) {
                    if (isNotEmpty()) append(" · ")
                    append(String.format(java.util.Locale.US, "%.2fx", speed))
                }
            }

            val key = meta?.key ?: recentTop?.key.orEmpty()
            val coverBmp = if (key.isNotBlank() && app != null) {
                app.coverArt.getCachedCoverBytes(key)?.let { decodeWidgetBitmap(it) }
            } else null

            views.setTextViewText(R.id.widget_title, title)
            views.setTextViewText(R.id.widget_subtitle, trackName)
            views.setTextViewText(R.id.widget_time, timeText)
            views.setViewVisibility(R.id.widget_time, if (timeText.isBlank()) View.GONE else View.VISIBLE)

            if (coverBmp != null) {
                views.setImageViewBitmap(R.id.widget_cover, coverBmp)
                views.setViewVisibility(R.id.widget_cover, View.VISIBLE)
                views.setViewVisibility(R.id.widget_monogram, View.GONE)
            } else {
                views.setTextViewText(
                    R.id.widget_monogram,
                    title.trim().take(2).uppercase().ifBlank { "AB" },
                )
                views.setViewVisibility(R.id.widget_cover, View.GONE)
                views.setViewVisibility(R.id.widget_monogram, View.VISIBLE)
            }

            views.setImageViewResource(
                R.id.widget_btn_play,
                if (isPlaying) R.drawable.ic_media_pause else R.drawable.ic_media_play,
            )

            val launchIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            views.setOnClickPendingIntent(
                R.id.widget_root,
                PendingIntent.getActivity(
                    context,
                    10,
                    launchIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            views.setOnClickPendingIntent(R.id.widget_btn_rew, broadcastPi(context, ACTION_REWIND, 11))
            views.setOnClickPendingIntent(R.id.widget_btn_play, broadcastPi(context, ACTION_PLAY_PAUSE, 12))
            views.setOnClickPendingIntent(R.id.widget_btn_fwd, broadcastPi(context, ACTION_FORWARD, 13))
            return views
        }

        private fun broadcastPi(context: Context, action: String, reqCode: Int): PendingIntent {
            val intent = Intent(context, PlayerWidgetProvider::class.java).setAction(action)
            return PendingIntent.getBroadcast(
                context,
                reqCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        private fun decodeWidgetBitmap(bytes: ByteArray): Bitmap? = runCatching {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            var sample = 1
            while (opts.outWidth / sample > 256 || opts.outHeight / sample > 256) {
                sample *= 2
            }
            val decOpts = BitmapFactory.Options().apply { inSampleSize = sample }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decOpts)
        }.getOrNull()
    }
}
