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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.security.Security

class RebanhoApp : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    lateinit var settings: Settings
        private set
    lateinit var repo: HerdrRepository
        private set

    @Volatile var inForeground = false
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        // Android ships a stripped "BC" provider; put the full one in its place for JSch.
        Security.removeProvider("BC")
        Security.insertProviderAt(BouncyCastleProvider(), 1)
        SshLink.preferBouncyCastle()

        app.rebanho.ui.Looks.init(this)
        settings = Settings(this)
        repo = HerdrRepository(settings, scope)
        createChannels()

        val notifier = Notifier(this)
        scope.launch { repo.statusChanges.collect { if (!inForeground) notifier.onStatusChange(it) } }

        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                inForeground = true
                repo.start()
                notifier.clearAll()
            }

            override fun onStop(owner: LifecycleOwner) {
                inForeground = false
                if (settings.keepConnected && settings.host.isComplete) {
                    runCatching { startForegroundService(Intent(this@RebanhoApp, ConnectionService::class.java)) }
                } else {
                    repo.stop()
                }
            }
        })
    }

    private fun createChannels() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(Notifier.CHANNEL_ATTENTION, "Agentes precisando de você", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Um agente parou esperando resposta ou terminou."
                enableVibration(true)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(Notifier.CHANNEL_LINK, "Conexão com o Mac", NotificationManager.IMPORTANCE_MIN).apply {
                description = "Mantém o painel ao vivo com o app em segundo plano."
                setShowBadge(false)
            }
        )
    }

    companion object {
        lateinit var instance: RebanhoApp
            private set
    }
}
