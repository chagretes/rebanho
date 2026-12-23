package app.rebanho.service

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import app.rebanho.L10n
import app.rebanho.R
import app.rebanho.RebanhoApp
import app.rebanho.data.Connection
import app.rebanho.data.describeSshMessage
import app.rebanho.data.keyAddress
import app.rebanho.data.keyServer
import app.rebanho.protocol.Terminal
import app.rebanho.term.Profile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The buttons on an agent's notification: the permission answers (yes, always, no) and a reply
 * typed in the notification itself. They go to the agent with herdr's own `keys` and `send`, the
 * same as the terminal's shortcut bar and the compose box, without opening the app.
 */
class NotificationActions : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val key = intent.getStringExtra(EXTRA_KEY) ?: return
        val keys = intent.getStringArrayExtra(EXTRA_KEYS)
        val reply = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(REPLY)?.toString()?.trim()
        if (keys == null && reply.isNullOrEmpty()) return
        val app = context.applicationContext as RebanhoApp
        val pending = goAsync()
        app.scope.launch {
            val result = runCatching {
                val conn = connectionFor(app, keyServer(key)) ?: throw java.io.IOException(L10n.str(R.string.core_not_connected))
                withContext(Dispatchers.IO) {
                    if (keys != null) conn.api.keys(keyAddress(key), keys.toList())
                    else conn.api.send(keyAddress(key), reply!!)
                }
            }
            val nm = NotificationManagerCompat.from(context)
            result.onSuccess { nm.cancel(key.hashCode()) }
                .onFailure { e ->
                    // Says why on the same notification, which still opens the terminal.
                    if (Notifier.canPost(context)) {
                        @Suppress("MissingPermission")
                        nm.notify(
                            key.hashCode(),
                            NotificationCompat.Builder(context, Notifier.CHANNEL_ATTENTION)
                                .setSmallIcon(R.drawable.ic_launcher_foreground)
                                .setContentTitle(L10n.str(R.string.more_notif_not_sent))
                                .setContentText(e.message?.let(::describeSshMessage) ?: e.javaClass.simpleName)
                                .setContentIntent(Notifier.openApp(context, key))
                                .setAutoCancel(true)
                                .setOnlyAlertOnce(true)
                                .build(),
                        )
                    }
                }
            pending.finish()
        }
    }

    companion object {
        private const val EXTRA_KEY = "key"
        private const val EXTRA_KEYS = "keys"
        const val REPLY = "reply"

        /** The computer's live connection; when the app was asleep, wakes the link and waits for it a while. */
        suspend fun connectionFor(app: RebanhoApp, server: String, waitMs: Long = 20_000): Connection? {
            app.repo.herd.value.machine(server)?.connection?.let { return it }
            app.repo.start()
            return withTimeoutOrNull(waitMs) {
                app.repo.herd.first { it.machine(server)?.connection != null }.machine(server)?.connection
            }
        }

        private fun intent(context: Context, key: String, code: Int, fill: Intent.() -> Unit): Intent =
            Intent(context, NotificationActions::class.java).setAction("app.rebanho.ACTION.$code.$key").putExtra(EXTRA_KEY, key).apply(fill)

        /** With the app lock on, answering from the lock screen asks to unlock the phone first (Android 12+). */
        private fun locked(context: Context) = (context.applicationContext as RebanhoApp).settings.appLock

        /** The answers a blocked agent takes, as (label, keys): what the shortcut bar offers. */
        fun answers(t: Terminal): List<Pair<String, List<String>>> = when (Profile.of(t)) {
            Profile.CODEX -> listOf(
                L10n.str(R.string.core_answer_yes) to listOf("y"),
                L10n.str(R.string.core_answer_always) to listOf("a"),
                L10n.str(R.string.core_answer_no) to listOf("n"),
            )
            Profile.CLAUDE, Profile.AGENT -> listOf(
                L10n.str(R.string.core_answer_yes) to listOf("1"),
                L10n.str(R.string.core_answer_always) to listOf("2"),
                L10n.str(R.string.core_answer_no) to listOf("3"),
            )
            else -> emptyList()
        }

        /** Adds the buttons that fit this notification: answers for a permission, a reply for the rest. */
        fun addTo(builder: NotificationCompat.Builder, context: Context, key: String, t: Terminal, state: String) {
            var code = 0
            if (state == "blocked" && t.status?.kind != "question" && t.status?.kind != "auth") {
                for ((label, keys) in answers(t)) {
                    val i = intent(context, key, code) { putExtra(EXTRA_KEYS, keys.toTypedArray()) }
                    val pi = PendingIntent.getBroadcast(context, (key + code).hashCode(), i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                    builder.addAction(NotificationCompat.Action.Builder(0, label, pi).setAuthenticationRequired(locked(context)).build())
                    code++
                }
            }
            if (state == "blocked" && t.status?.kind == "auth") return
            // A reply needs a mutable intent: the system fills in what was typed.
            val i = intent(context, key, 9) {}
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (android.os.Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val pi = PendingIntent.getBroadcast(context, (key + "reply").hashCode(), i, flags)
            val input = RemoteInput.Builder(REPLY).setLabel(L10n.str(R.string.more_notif_reply_hint)).build()
            builder.addAction(
                NotificationCompat.Action.Builder(0, L10n.str(R.string.more_notif_reply), pi)
                    .addRemoteInput(input)
                    .setAllowGeneratedReplies(false)
                    .setAuthenticationRequired(locked(context))
                    .build(),
            )
        }
    }
}
