package app.rebanho.service

import android.app.BroadcastOptions
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import app.rebanho.L10n
import app.rebanho.R
import app.rebanho.RebanhoApp
import app.rebanho.data.keyServer
import app.rebanho.ssh.SshLink
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

/**
 * Notifications with the app closed, through UnifiedPush: a distributor app the person chose
 * (ntfy, NextPush…) holds the phone's one push connection and gives Rebanho an address. Each
 * computer gets a small watcher that follows herdr's events and posts to that address when an agent
 * blocks, errors or finishes. The message says only which terminal and its state, nothing it
 * printed; the notification fills in the name the phone last saw. No Google services, no server of
 * ours: the distributor's server is the person's choice (ntfy.sh, or their own).
 */
object Push {
    private const val TAG = "Rebanho"
    const val REGISTER = "org.unifiedpush.android.distributor.REGISTER"
    const val UNREGISTER = "org.unifiedpush.android.distributor.UNREGISTER"
    const val MESSAGE_ACK = "org.unifiedpush.android.distributor.MESSAGE_ACK"

    private fun prefs(c: Context) = c.getSharedPreferences("push", Context.MODE_PRIVATE)

    sealed interface State {
        data object Off : State
        /** Asked the distributor; waiting for its address. */
        data class Waiting(val distributor: String) : State
        data class On(val distributor: String, val endpoint: String) : State
        data class Failed(val reason: String) : State
    }

    private val _state = MutableStateFlow<State>(State.Off)
    val state: StateFlow<State> = _state.asStateFlow()

    fun init(c: Context) {
        val p = prefs(c)
        val d = p.getString("distributor", null)
        val e = p.getString("endpoint", null)
        _state.value = when {
            d == null -> State.Off
            e == null -> State.Waiting(d)
            else -> State.On(d, e)
        }
    }

    val endpoint get() = (state.value as? State.On)?.endpoint

    /** Installed distributors: package name and the name it goes by. */
    fun distributors(c: Context): List<Pair<String, String>> {
        val pm = c.packageManager
        @Suppress("DEPRECATION")
        return pm.queryBroadcastReceivers(Intent(REGISTER), 0)
            .mapNotNull { it.activityInfo?.packageName }
            .filter { it != c.packageName }
            .distinct()
            .map { pkg -> pkg to runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg) }
    }

    /** Asks [distributor] for an address (a new token each time, as the spec wants after a failure). */
    fun register(c: Context, distributor: String) {
        val token = java.util.UUID.randomUUID().toString()
        prefs(c).edit().putString("distributor", distributor).putString("token", token).remove("endpoint").apply()
        _state.value = State.Waiting(distributor)
        send(c, distributor, Intent(REGISTER).putExtra("token", token).putExtra("message", "Rebanho: agents that need you"))
    }

    fun unregister(c: Context) {
        val p = prefs(c)
        val d = p.getString("distributor", null)
        val t = p.getString("token", null)
        if (d != null && t != null) send(c, d, Intent(UNREGISTER).putExtra("token", t))
        p.edit().clear().apply()
        _state.value = State.Off
        // The watchers on the connected computers stop (their address file emptied).
        if (t != null) {
            val app = c.applicationContext as RebanhoApp
            val links = app.repo.herd.value.connected.mapNotNull { m -> m.connection?.ssh?.let { it to m.id } }
            Thread { links.forEach { (ssh, id) -> install(ssh, id, t, "") } }.start()
        }
    }

    /** To the distributor, saying who we are: Android 14 shares it on the broadcast, older ones by a PendingIntent. */
    private fun send(c: Context, distributor: String, intent: Intent) {
        intent.setPackage(distributor)
        if (Build.VERSION.SDK_INT >= 34) {
            c.sendBroadcast(intent, null, BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle())
        } else {
            val pi = PendingIntent.getBroadcast(c, 0, Intent("org.unifiedpush.dummy_app"), PendingIntent.FLAG_IMMUTABLE)
            c.sendBroadcast(intent.putExtra("pi", pi))
        }
    }

    internal fun onEndpoint(c: Context, token: String?, endpoint: String?) {
        val p = prefs(c)
        if (token == null || token != p.getString("token", null) || endpoint.isNullOrBlank()) return
        p.edit().putString("endpoint", endpoint).apply()
        _state.value = State.On(p.getString("distributor", "") ?: "", endpoint)
        // Every connected computer gets the new address now.
        (c.applicationContext as RebanhoApp).repo.refreshMods()
    }

    internal fun onFailed(c: Context, token: String?, reason: String?) {
        if (token != prefs(c).getString("token", null)) return
        prefs(c).edit().clear().apply()
        _state.value = State.Failed(reason ?: "")
    }

    internal fun ack(c: Context, token: String, id: String?) {
        id ?: return
        val d = prefs(c).getString("distributor", null) ?: return
        send(c, d, Intent(MESSAGE_ACK).putExtra("token", token).putExtra("id", id))
    }

    internal fun token(c: Context) = prefs(c).getString("token", null)

    // ---- On the computer ----

    /** The watcher's folder there: one per phone (its token), so two phones don't share one. */
    private fun dir(token: String) = "\$HOME/.config/rebanho/push-" + token.take(8)

    /**
     * Puts the watcher on a computer and starts it if it isn't running; with no address, tells the
     * one there to stop. [server] goes into each message, so the phone knows which computer it was.
     */
    fun install(ssh: SshLink, server: String, token: String, url: String) {
        val dir = dir(token)
        val script = WATCHER.trim().replace("@SERVER@", server)
        // Written through stdin: the script, then the address on its own line after a separator.
        val setup = "d=\"$dir\"; mkdir -p \"\$d\" && umask 077 && " +
            "awk -v d=\"\$d\" 'BEGIN{f=d \"/watch.sh\"} /^#--URL--\$/ {f=d \"/url\"; next} { print > f }' && chmod 700 \"\$d/watch.sh\" && " +
            "if [ -s \"\$d/url\" ]; then pid=\$(cat \"\$d/pid\" 2>/dev/null); " +
            "if [ -z \"\$pid\" ] || ! kill -0 \"\$pid\" 2>/dev/null; then nohup sh \"\$d/watch.sh\" >/dev/null 2>&1 </dev/null & echo \$! > \"\$d/pid\"; fi; " +
            // Turned off: stop it now (its pipe would only end at the next event).
            "else pid=\$(cat \"\$d/pid\" 2>/dev/null); if [ -n \"\$pid\" ]; then pkill -P \"\$pid\" 2>/dev/null; kill \"\$pid\" 2>/dev/null; fi; rm -f \"\$d/pid\"; fi"
        val input = (script.trimEnd() + "\n#--URL--\n" + (if (url.isEmpty()) "" else url + "\n")).toByteArray()
        runCatching { ssh.exec(ssh.loginShell(setup), stdin = input, timeoutMs = 20_000) }
            .onFailure { Log.w(TAG, "push install", it) }
    }

    /**
     * Follows herdr's events and posts `{"k":"<server>/<terminal>","s":"<state>"}` when an agent
     * blocks, errors, or finishes after working. Ends when its `url` file is emptied (push turned
     * off on the phone); starts over if `hc events` ends (the core restarted).
     */
    private val WATCHER = """
#!/bin/sh
# Rebanho (the Android app): tells the phone, through its UnifiedPush address in ./url,
# when an agent here needs you. Only the terminal's address and its state are sent.
dir=${'$'}(cd "${'$'}(dirname "${'$'}0")" && pwd)
hc=${'$'}(command -v hc 2>/dev/null || echo "${'$'}HOME/.local/bin/hc")
while [ -s "${'$'}dir/url" ]; do
  "${'$'}hc" events --json 2>/dev/null | awk -v dir="${'$'}dir" -v server='@SERVER@' -v q="'" '
    /"type":"status"/ {
      t = ""; s = ""
      if (match(${'$'}0, /"terminal":"[^"]*"/)) t = substr(${'$'}0, RSTART + 12, RLENGTH - 13)
      if (match(${'$'}0, /"state":"[^"]*"/)) s = substr(${'$'}0, RSTART + 9, RLENGTH - 10)
      if (t == "" || s == last[t]) next
      prev = last[t]; last[t] = s
      if (s == "blocked" || s == "error" || (s == "done" && prev == "working")) {
        url = ""; getline url < (dir "/url"); close(dir "/url")
        if (url == "") exit
        body = "{\"k\":\"" server "/" t "\",\"s\":\"" s "\"}"
        system("curl -fsS -m 15 -X POST -H " q "Content-Type: application/json" q " -H " q "Priority: high" q " --data-binary " q body q " " q url q " >/dev/null 2>&1 &")
      }
    }'
  sleep 5
done
rm -f "${'$'}dir/pid"
"""
}

/** What the distributor sends: the address, messages, and its goodbyes. */
class PushReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val token = intent.getStringExtra("token")
        when (intent.action) {
            "org.unifiedpush.android.connector.NEW_ENDPOINT" -> {
                Push.onEndpoint(context, token, intent.getStringExtra("endpoint"))
                if (token != null) Push.ack(context, token, intent.getStringExtra("id"))
            }
            "org.unifiedpush.android.connector.REGISTRATION_FAILED" -> Push.onFailed(context, token, intent.getStringExtra("reason"))
            "org.unifiedpush.android.connector.UNREGISTERED" -> Push.onFailed(context, token, "UNREGISTERED")
            "org.unifiedpush.android.connector.MESSAGE" -> {
                if (token == null || token != Push.token(context)) return
                Push.ack(context, token, intent.getStringExtra("id"))
                val bytes = intent.getByteArrayExtra("bytesMessage") ?: intent.getStringExtra("message")?.toByteArray() ?: return
                runCatching { onMessage(context, String(bytes)) }.onFailure { Log.w("Rebanho", "push message", it) }
            }
        }
    }

    private fun onMessage(context: Context, text: String) {
        val o = JSONObject(text)
        val key = o.optString("k").ifBlank { return }
        val state = o.optString("s")
        val app = context.applicationContext as RebanhoApp
        // Connected (the app is open, or kept in the background): its own notification already went out.
        if (app.repo.herd.value.machine(keyServer(key))?.connection != null) return
        if (!Notifier.canPost(context)) return
        val name = AgentNames.name(context, key) ?: L10n.str(R.string.more_push_an_agent)
        val (title, body) = when (state) {
            "blocked" -> L10n.str(R.string.core_notif_blocked_title, name) to L10n.str(R.string.core_notif_blocked_waiting)
            "error" -> L10n.str(R.string.core_notif_error_title, name) to L10n.str(R.string.core_notif_error_text)
            "done" -> L10n.str(R.string.core_notif_done_title, name) to L10n.str(R.string.core_notif_done_text)
            else -> return
        }
        val where = app.settings.servers.firstOrNull { it.id == keyServer(key) }?.label?.takeIf { app.settings.servers.size > 1 }
        val b = NotificationCompat.Builder(context, Notifier.CHANNEL_ATTENTION)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(title)
            .setContentText(body)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(if (state == "done") NotificationCompat.PRIORITY_DEFAULT else NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(Notifier.openApp(context, key))
            .setGroup("agents")
            .apply { if (where != null) setSubText(where) }
        AgentNames.terminal(context, key)?.let { NotificationActions.addTo(b, context, key, it, state) }
        @Suppress("MissingPermission")
        NotificationManagerCompat.from(context).notify(key.hashCode(), b.build())
    }
}

/** The distributor may bind here for a few seconds so a message can be handled with the app closed. */
class PushRaiseService : Service() {
    private val binder = Binder()
    override fun onBind(intent: Intent?): IBinder = binder
}

/**
 * The agents' names (and what program they are), as last seen, for notifications that come with
 * the app closed: the push message carries only the terminal's address.
 */
object AgentNames {
    private fun prefs(c: Context) = c.getSharedPreferences("agent_names", Context.MODE_PRIVATE)
    private var last: Map<String, String> = emptyMap()

    fun save(c: Context, h: app.rebanho.data.Herd) {
        val now = h.agents.associate { (m, t) -> m.key(t) to (t.displayName + "\u0000" + (t.status?.app ?: t.argv.firstOrNull()?.substringAfterLast('/') ?: "")) }
        if (now == last) return
        last = now
        val e = prefs(c).edit()
        now.forEach { (k, v) -> e.putString(k, v) }
        e.apply()
    }

    fun name(c: Context, key: String) = prefs(c).getString(key, null)?.substringBefore('\u0000')

    /** A stand-in terminal, enough for the notification's answer buttons. */
    fun terminal(c: Context, key: String): app.rebanho.protocol.Terminal? {
        val v = prefs(c).getString(key, null) ?: return null
        val program = v.substringAfter('\u0000', "")
        return app.rebanho.protocol.Terminal(
            address = app.rebanho.data.keyAddress(key), name = v.substringBefore('\u0000'),
            argv = listOf(program), status = app.rebanho.protocol.Status(state = "blocked", app = program.ifBlank { null }),
        )
    }
}
