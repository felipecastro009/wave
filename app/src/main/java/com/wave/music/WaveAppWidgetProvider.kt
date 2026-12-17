package com.wave.music

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.widget.RemoteViews

class WaveWidgetActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            WaveAppWidgetProvider.ACTION_TOGGLE -> {
                val cb = PlaybackServiceBridge.onSetPlaying
                if (cb != null) cb(!WaveAppWidgetProvider.lastPlaying)
                else openApp(context)
            }
            WaveAppWidgetProvider.ACTION_NEXT -> PlaybackServiceBridge.onSkipNext?.invoke() ?: openApp(context)
            WaveAppWidgetProvider.ACTION_PREV -> PlaybackServiceBridge.onSkipPrevious?.invoke() ?: openApp(context)
        }
    }

    private fun openApp(context: Context) {
        val launch = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        runCatching { context.startActivity(launch) }
    }
}

class WaveAppWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        updateWidgets(context, appWidgetManager, appWidgetIds, lastTitle, lastArtist, lastPlaying)
    }

    companion object {
        internal const val ACTION_TOGGLE = "com.wave.music.widget.ACTION_TOGGLE"
        internal const val ACTION_NEXT = "com.wave.music.widget.ACTION_NEXT"
        internal const val ACTION_PREV = "com.wave.music.widget.ACTION_PREV"

        @Volatile private var lastTitle: String? = null
        @Volatile private var lastArtist: String? = null
        @Volatile internal var lastPlaying: Boolean = false

        fun updateAll(context: Context, title: String?, artist: String?, playing: Boolean) {
            lastTitle = title
            lastArtist = artist
            lastPlaying = playing
            runCatching {
                val appCtx = context.applicationContext
                val mgr = AppWidgetManager.getInstance(appCtx)
                val ids = mgr.getAppWidgetIds(ComponentName(appCtx, WaveAppWidgetProvider::class.java))
                if (ids.isNotEmpty()) {
                    updateWidgets(appCtx, mgr, ids, title, artist, playing)
                }
            }
        }

        private fun updateWidgets(
            context: Context,
            mgr: AppWidgetManager,
            ids: IntArray,
            title: String?,
            artist: String?,
            playing: Boolean
        ) {
            val isNight = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
            val titleColor = if (isNight) Color.WHITE else Color.parseColor("#1A1715")
            val subColor = if (isNight) Color.parseColor("#B4B1BC") else Color.parseColor("#6B655D")

            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val openPending = PendingIntent.getActivity(
                context, 10, openIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            fun actionPending(action: String, code: Int): PendingIntent {
                val i = Intent(context, WaveWidgetActionReceiver::class.java).apply { this.action = action }
                return PendingIntent.getBroadcast(
                    context, code, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            }

            ids.forEach { id ->
                val views = RemoteViews(context.packageName, R.layout.widget_wave_player).apply {
                    setTextViewText(R.id.widget_title, title?.takeIf(String::isNotBlank) ?: "Wave")
                    setTextViewText(
                        R.id.widget_subtitle,
                        artist?.takeIf(String::isNotBlank) ?: context.getString(R.string.widget_idle_subtitle)
                    )
                    setTextColor(R.id.widget_title, titleColor)
                    setTextColor(R.id.widget_subtitle, subColor)
                    setImageViewResource(R.id.widget_play, if (playing) R.drawable.ic_widget_pause else R.drawable.ic_widget_play)
                    setOnClickPendingIntent(R.id.widget_root, openPending)
                    setOnClickPendingIntent(R.id.widget_play, actionPending(ACTION_TOGGLE, 11))
                    setOnClickPendingIntent(R.id.widget_next, actionPending(ACTION_NEXT, 12))
                    setOnClickPendingIntent(R.id.widget_prev, actionPending(ACTION_PREV, 13))
                }
                mgr.updateAppWidget(id, views)
            }
        }
    }
}
