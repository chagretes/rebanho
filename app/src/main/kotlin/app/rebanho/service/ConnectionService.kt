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
import app.rebanho.Diagnostics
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
    /** What the notifications show now: reposting the same thing still costs the system work. */
    private var shownText: String? = null
    private var shownWorking: List<Any?>? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as RebanhoApp
        val first = build(app, L10n.str(R.string.core_notif_connecting))
        // The system can refuse: a sticky restart in the background, or the daily allowance used up.
        // Throwing here would crash the app out of sight; staying away until it opens is enough.
        val started = runCatching {
            when {
                // An SSH link held open for as long as the person wants: no type fits better, and
                // dataSync gets cut after 6 hours a day on Android 15.
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE ->
                    startForeground(ID, first, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ->
                    startForeground(ID, first, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                else -> startForeground(ID, first)
            }
        }
        if (started.isFailure) {
            Diagnostics.record("foreground refused", started.exceptionOrNull()!!)
            stopSelf()
            return START_NOT_STICKY
        }
        app.repo.start()
        shownText = null
        shownWorking = null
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
                if (text != shownText) {
                    shownText = text
                    getSystemService(NotificationManager::class.java).notify(ID, build(app, text))
                }
                showWorking(app, herd)
            }
        }
        return START_STICKY
    }

    /** Time's up for this type (Android 15): stop now, or the system calls it a crash. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        Diagnostics.record("foreground timeout", IllegalStateException("type $fgsType"))
        stopSelf()
    }

    override fun onDestroy() {
        watch?.cancel()
        NotificationManagerCompat.from(this).cancel(ID_WORKING)
        super.onDestroy()
    }

    /**
     * While agents work: an ongoing notification with the time since the first one started and
     * what it says it's doing. Android 16 shows it as a Live Update (a chip in the status bar);
     * older versions as a quiet notification at the top of the list.
     */
    private fun showWorking(context: Context, herd: app.rebanho.data.Herd) {
        val nm = NotificationManagerCompat.from(context)
        val working = herd.agents.filter { (_, t) -> t.statusWord == "working" }
        if (working.isEmpty() || !Notifier.canPost(context)) {
            if (shownWorking != null) nm.cancel(ID_WORKING)
            shownWorking = null
            return
        }
        val (m, first) = working.minBy { (_, t) -> t.statusMs ?: Long.MAX_VALUE }
        val title = if (working.size == 1) L10n.str(R.string.more_working_one, first.displayName)
        else L10n.plural(R.plurals.more_working_many, working.size)
        val text = if (working.size == 1) first.status?.msg?.takeIf { it.isNotBlank() } ?: ""
        else working.joinToString(" · ") { (_, t) -> t.displayName }
        val progress = first.status?.progress?.takeIf { working.size == 1 && it in 0..100 }
        val shown = listOf(title, text, first.statusMs, progress, m.key(first))
        if (shown == shownWorking) return
        shownWorking = shown
        val b = NotificationCompat.Builder(context, Notifier.CHANNEL_WORKING)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentIntent(Notifier.openApp(context, if (working.size == 1) m.key(first) else null))
            .addExtras(android.os.Bundle().apply {
                // Android 16's Live Update request and its chip text (NotificationCompat 1.17 names).
                putBoolean("android.requestPromotedOngoing", true)
                putCharSequence("android.shortCriticalText", if (working.size == 1) first.displayName.take(12) else "${working.size}")
            })
        first.statusMs?.let { b.setWhen(it).setShowWhen(true).setUsesChronometer(true) }
        progress?.let { b.setProgress(100, it, false) }
        @Suppress("MissingPermission")
        nm.notify(ID_WORKING, b.build())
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
        const val ID_WORKING = 2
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
        if (!canPost(context)) return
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
            .also { NotificationActions.addTo(it, context, key, t, change.to ?: "") }
            .build()
        NotificationManagerCompat.from(context).notify(key.hashCode(), n)
    }

    fun clearAll() {
        NotificationManagerCompat.from(context).cancelAll()
    }

    companion object {
        const val CHANNEL_ATTENTION = "attention"
        const val CHANNEL_LINK = "link"
        const val CHANNEL_WORKING = "working"
        const val EXTRA_TERMINAL = "terminal"

        fun canPost(context: Context) = Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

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
