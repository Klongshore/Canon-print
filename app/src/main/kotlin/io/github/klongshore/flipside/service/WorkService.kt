package io.github.klongshore.flipside.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import io.github.klongshore.flipside.MainActivity
import io.github.klongshore.flipside.R
import io.github.klongshore.flipside.core.status.PrinterMessages
import io.github.klongshore.flipside.flipside
import io.github.klongshore.flipside.print.PrintState
import io.github.klongshore.flipside.scan.ScanState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** Keeps the app alive while something is printing or scanning, and shows how far it is. */
class WorkService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watching = false
    private var lastStart = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStart = startId
        try {
            ServiceCompat.startForeground(this, WORKING, notification(this, WORK_CHANNEL, "Getting ready", null), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } catch (_: RuntimeException) {
            // Android refuses this when the app isn't in front; the work itself carries on.
            stopSelf(); return START_NOT_STICKY
        }
        if (!watching) { watching = true; watch() }
        return START_NOT_STICKY
    }

    private fun watch() {
        val app = flipside
        val manager = getSystemService(NotificationManager::class.java)
        scope.launch {
            combine(app.printing.state, app.scanning.state, app.copying.state) { p, s, c -> Triple(p, s, c) }.collectLatest { (print, scan, copy) ->
                val scanning = listOf(scan, copy).filterIsInstance<ScanState.Scanning>().firstOrNull()
                when {
                    print is PrintState.Working -> manager.notify(WORKING, printing(this@WorkService, print))
                    scanning != null -> manager.notify(WORKING, notification(this@WorkService, WORK_CHANNEL, "Scanning page ${scanning.page + 1}", null, scanning.part))
                    print is PrintState.TurnStack || print is PrintState.Stopped -> manager.notify(WORKING, notification(this@WorkService, WORK_CHANNEL, "Waiting for you", null))
                    else -> { delay(1_000); ServiceCompat.stopForeground(this@WorkService, ServiceCompat.STOP_FOREGROUND_REMOVE); stopSelf(lastStart) }
                }
                delay(400) // Android drops notifications that change too often.
            }
        }
        scope.launch { app.printing.state.collectLatest { attention(this@WorkService, it) } }
    }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    companion object {
        private const val WORKING = 1
        private const val ATTENTION = 2
        private const val WORK_CHANNEL = "work"
        private const val ATTENTION_CHANNEL = "attention"

        fun start(context: Context) {
            channels(context)
            runCatching { ContextCompat.startForegroundService(context, Intent(context, WorkService::class.java)) }
        }

        private fun channels(context: Context) = context.getSystemService(NotificationManager::class.java).createNotificationChannels(listOf(
            NotificationChannel(WORK_CHANNEL, "Printing and scanning", NotificationManager.IMPORTANCE_LOW),
            NotificationChannel(ATTENTION_CHANNEL, "Printer needs you", NotificationManager.IMPORTANCE_HIGH),
        ))

        /** Tells the user when a print can't go on without them. */
        fun attention(context: Context, state: PrintState) {
            channels(context)
            val manager = context.getSystemService(NotificationManager::class.java)
            when (state) {
                is PrintState.TurnStack -> manager.notify(ATTENTION, notification(context, ATTENTION_CHANNEL, "Fronts are done. Load the stack again", state.title))
                is PrintState.Stopped -> manager.notify(ATTENTION, notification(context, ATTENTION_CHANNEL, "Printing stopped", state.message))
                else -> manager.cancel(ATTENTION)
            }
        }

        private fun printing(context: Context, s: PrintState.Working): Notification {
            val p = s.progress
            val problem = p.problems.firstOrNull()?.let { PrinterMessages.describe(it) }
            val title = if (p.sheetsTotal > 0) "Printing sheet ${(p.sheetsSent + 1).coerceAtMost(p.sheetsTotal)} of ${p.sheetsTotal}" else "Printing"
            return notification(context, WORK_CHANNEL, title, problem ?: s.title, if (p.sheetsTotal > 0) p.sheetsSent.toFloat() / p.sheetsTotal else null)
        }

        private fun notification(context: Context, channel: String, title: String, text: String?, part: Float? = null): Notification =
            NotificationCompat.Builder(context, channel)
                .setSmallIcon(R.drawable.ic_status)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setOngoing(channel == WORK_CHANNEL)
                .setAutoCancel(channel == ATTENTION_CHANNEL)
                .setOnlyAlertOnce(true)
                .setContentIntent(PendingIntent.getActivity(context, 0,
                    Intent(context, MainActivity::class.java).setAction(MainActivity.SHOW_PROGRESS).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
                .apply { if (part != null) setProgress(100, (part * 100).toInt(), false) }
                .build()
    }
}
