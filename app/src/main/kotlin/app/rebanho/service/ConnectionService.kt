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
            app.repo.herd.collect { herd ->
                if (app.inForeground) {
                    stopSelf()
                    return@collect
                }
                val links = herd.machines.map { it.link }
                // Every computer gave up (or waits on a question): nothing to keep alive until the app opens.
                if (links.isNotEmpty() && links.none { it is LinkState.Connected || it is LinkState.Connecting || it is LinkState.Failed }) {
                    stopSelf()
                    return@collect
                }
                val connected = herd.connected
                val text = when {
                    connected.isNotEmpty() -> {
                        val terminals = connected.flatMap { it.fleet.terminals }
                        val waiting = connected.sumOf { it.fleet.attention.size }
                        val working = terminals.count { it.statusWord == "working" }
                        buildString {
                            if (herd.machines.size > 1) append(L10n.str(R.string.core_notif_computers, connected.size, herd.machines.size)).append(" · ")
                            append(L10n.plural(R.plurals.core_notif_terminals, terminals.size))
                            if (working > 0) append(" · ").append(L10n.plural(R.plurals.core_notif_working, working))
                            if (waiting > 0) append(" · ").append(L10n.plural(R.plurals.core_notif_waiting, waiting))
                        }
                    }
                    links.any { it is LinkState.Connecting } -> L10n.str(R.string.core_notif_connecting)
                    else -> (links.firstOrNull { it is LinkState.Failed } as? LinkState.Failed)?.let { L10n.str(R.string.core_notif_failed, it.message) }
                        ?: L10n.str(R.string.core_notif_disconnected)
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
    /** [where]: the computer's name, when there is more than one. [key]: the terminal to open. */
    fun onStatusChange(change: FleetState.Change.StatusChanged, key: String, where: String?) {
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
            .apply { if (where != null) setSubText(where) }
            .setContentIntent(openApp(context, key))
            .setGroup("agents")
            .build()
        NotificationManagerCompat.from(context).notify(key.hashCode(), n)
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
