package app.rebanho.service

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import app.rebanho.L10n
import app.rebanho.R
import app.rebanho.RebanhoApp
import app.rebanho.data.LinkState
import app.rebanho.protocol.FleetState
import app.rebanho.ui.MainActivity
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Keeps the SSH link and the event stream alive while the app is in the background, so a blocked
 * agent raises a notification. Stops itself when the app comes back to the front.
 */
class ConnectionService : Service() {
    private var watch: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as RebanhoApp
        val first = build(app, L10n.str(R.string.core_notif_connecting))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(ID, first, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(ID, first)
        }
        app.repo.start()
        watch?.cancel()
        watch = app.scope.launch {
            combine(app.repo.link, app.repo.fleet) { link, fleet -> link to fleet }.collect { (link, fleet) ->
                if (app.inForeground) {
                    stopSelf()
                    return@collect
                }
                val text = when (link) {
                    is LinkState.Connected -> {
                        val waiting = fleet.attention.size
                        val working = fleet.terminals.count { it.statusWord == "working" }
                        buildString {
                            append(L10n.plural(R.plurals.core_notif_terminals, fleet.terminals.size))
                            if (working > 0) append(" · ").append(L10n.plural(R.plurals.core_notif_working, working))
                            if (waiting > 0) append(" · ").append(L10n.plural(R.plurals.core_notif_waiting, waiting))
                        }
                    }
                    is LinkState.Connecting -> L10n.str(R.string.core_notif_connecting)
                    is LinkState.Failed -> L10n.str(R.string.core_notif_failed, link.message)
                    else -> L10n.str(R.string.core_notif_disconnected)
                }
                getSystemService(NotificationManager::class.java).notify(ID, build(app, text))
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        watch?.cancel()
        super.onDestroy()
    }

    private fun build(context: Context, text: String): Notification =
        NotificationCompat.Builder(context, Notifier.CHANNEL_LINK)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Rebanho")
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(Notifier.openApp(context, null))
            .build()

    companion object {
        const val ID = 1
    }
}

/** Raises a notification when an agent blocks, errors, or finishes while you are away. */
class Notifier(private val context: Context) {
    fun onStatusChange(change: FleetState.Change.StatusChanged) {
        val t = change.terminal
        val (title, text) = when (change.to) {
            "blocked" -> L10n.str(R.string.core_notif_blocked_title, t.displayName) to (t.status?.msg?.takeIf { it.isNotBlank() } ?: when (t.status?.kind) {
                "permission" -> L10n.str(R.string.core_notif_blocked_permission)
                "question" -> L10n.str(R.string.core_notif_blocked_question)
                "auth" -> L10n.str(R.string.core_notif_blocked_auth)
                else -> L10n.str(R.string.core_notif_blocked_waiting)
            })
            "error" -> L10n.str(R.string.core_notif_error_title, t.displayName) to (t.status?.msg ?: L10n.str(R.string.core_notif_error_text))
            "done" -> if (change.from == "working") L10n.str(R.string.core_notif_done_title, t.displayName) to (t.status?.msg ?: L10n.str(R.string.core_notif_done_text)) else return
            else -> return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val n = NotificationCompat.Builder(context, CHANNEL_ATTENTION)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(if (change.to == "done") NotificationCompat.PRIORITY_DEFAULT else NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(openApp(context, t.address))
            .setGroup("agents")
            .build()
        NotificationManagerCompat.from(context).notify(t.address.hashCode(), n)
    }

    fun clearAll() {
        NotificationManagerCompat.from(context).cancelAll()
    }

    companion object {
        const val CHANNEL_ATTENTION = "attention"
        const val CHANNEL_LINK = "link"
        const val EXTRA_TERMINAL = "terminal"

        fun openApp(context: Context, terminal: String?): PendingIntent {
            val intent = Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .apply { if (terminal != null) putExtra(EXTRA_TERMINAL, terminal) }
            return PendingIntent.getActivity(
                context, terminal?.hashCode() ?: 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
    }
}
