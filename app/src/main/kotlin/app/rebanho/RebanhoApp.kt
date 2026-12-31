package app.rebanho

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import app.rebanho.data.HerdrRepository
import app.rebanho.data.Settings
import app.rebanho.service.ConnectionService
import app.rebanho.service.Notifier
import app.rebanho.ssh.SshLink
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.security.Security

class RebanhoApp : Application() {
    /**
     * Work that outlives a screen. A failure in one job is logged and stays there: in the
     * background, an uncaught one would take the whole app down out of sight.
     */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate +
        CoroutineExceptionHandler { _, e -> Diagnostics.record("background job", e) })
    lateinit var settings: Settings
        private set
    lateinit var repo: HerdrRepository
        private set
    /** Messages waiting for an agent to finish (see [app.rebanho.data.SendQueue]). */
    lateinit var queue: app.rebanho.data.SendQueue
        private set

    @Volatile var inForeground = false
        private set

    override fun onCreate() {
        super.onCreate()
        Diagnostics.install(this)
        L10n.init(this)
        instance = this
        // Android ships a stripped "BC" provider; put the full one in its place for JSch.
        Security.removeProvider("BC")
        Security.insertProviderAt(BouncyCastleProvider(), 1)
        SshLink.preferBouncyCastle()

        app.rebanho.ui.Looks.init(this)
        settings = Settings(this)
        repo = HerdrRepository(settings, scope)
        queue = app.rebanho.data.SendQueue(this, repo, scope)
        createChannels()
        app.rebanho.service.Push.init(this)

        val notifier = Notifier(this)
        scope.launch {
            repo.statusChanges.collect { c ->
                if (!inForeground) notifier.onStatusChange(c.change, c.machine.key(c.change.terminal), c.machine.label.takeIf { settings.servers.size > 1 })
            }
        }

        // The widget and the quick settings tile follow the agents while a computer is connected.
        scope.launch {
            repo.herd.collect { h ->
                if (h.connected.isNotEmpty()) runCatching {
                    app.rebanho.service.Glance.publish(this@RebanhoApp, app.rebanho.service.Glance.of(h))
                    app.rebanho.service.AgentNames.save(this@RebanhoApp, h)
                }
            }
        }

        // The network came back (Wi-Fi joined, VPN up): don't wait out the backoff. A different
        // network (Wi-Fi to mobile data) leaves the old connections dead without them knowing it
        // for up to 45 s: reconnect at once, and the terminal on screen attaches again by itself.
        runCatching {
            getSystemService(android.net.ConnectivityManager::class.java).registerDefaultNetworkCallback(object : android.net.ConnectivityManager.NetworkCallback() {
                private var current: android.net.Network? = null
                override fun onAvailable(network: android.net.Network) {
                    val switched = current != null && current != network
                    current = network
                    scope.launch {
                        if (switched && repo.isRunning) repo.reconnect()
                        else if (inForeground || repo.isRunning) repo.retryNow()
                    }
                }
            })
        }

        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                inForeground = true
                repo.background = false
                // Back on screen: every computer tries again now, the ones that gave up too.
                repo.retryNow()
                notifier.clearAll()
            }

            override fun onStop(owner: LifecycleOwner) {
                inForeground = false
                repo.background = true
                if (settings.keepConnected && settings.servers.any { it.isComplete }) {
                    runCatching { startForegroundService(Intent(this@RebanhoApp, ConnectionService::class.java)) }
                        .onFailure { Diagnostics.record("start background service", it) }
                } else {
                    repo.stop()
                }
            }
        })
    }

    /**
     * Creates the notification channels, or renames them in the current language (Android keeps
     * the person's settings for an existing channel and only updates its name and description).
     */
    fun createChannels() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(Notifier.CHANNEL_ATTENTION, L10n.str(R.string.core_channel_attention_name), NotificationManager.IMPORTANCE_HIGH).apply {
                description = L10n.str(R.string.core_channel_attention_description)
                enableVibration(true)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(Notifier.CHANNEL_WORKING, L10n.str(R.string.more_channel_working_name), NotificationManager.IMPORTANCE_LOW).apply {
                description = L10n.str(R.string.more_channel_working_description)
                setShowBadge(false)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(Notifier.CHANNEL_LINK, L10n.str(R.string.core_channel_link_name), NotificationManager.IMPORTANCE_MIN).apply {
                description = L10n.str(R.string.core_channel_link_description)
                setShowBadge(false)
            }
        )
    }

    companion object {
        lateinit var instance: RebanhoApp
            private set
    }
}
