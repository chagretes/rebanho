package app.rebanho.voice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import app.rebanho.R
import app.rebanho.service.Notifier

/**
 * Keeps a voice call going with the screen off or the app in the background: a microphone foreground
 * service with an ongoing notification (Mute/Unmute, Hang up). It holds no audio itself; the call is
 * [VoiceEngine.current]. Every command goes through [onStartCommand], which calls startForeground
 * first, so even a call that ends at once stops cleanly.
 */
class VoiceCallService : Service() {
    private var wake: PowerManager.WakeLock? = null
    private var terminal = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        intent?.getStringExtra(EXTRA_TERMINAL)?.let { terminal = it }
        foreground()
        when (intent?.action) {
            ACTION_HANG_UP -> { VoiceEngine.current?.hangUp(); finish(startId) }
            ACTION_STOP -> finish(startId)
            ACTION_MUTE -> VoiceEngine.current?.toggleMute()
            else -> holdWakeLock()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        wake?.let { if (it.isHeld) it.release() }
        wake = null
        hangUpTappedAt.takeIf { it > 0 }?.let {
            Log.i(TAG, "hang-up: tap to service stop ${SystemClock.elapsedRealtime() - it} ms")
            hangUpTappedAt = 0
        }
        super.onDestroy()
    }

    /** Stops only if no newer start arrived after this command (a quick redial keeps its service). */
    private fun finish(startId: Int) {
        if (stopSelfResult(startId)) stopForeground(STOP_FOREGROUND_REMOVE)
    }

    private fun holdWakeLock() {
        if (wake != null) return
        wake = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "rebanho:voice-call")
            .apply { acquire(MAX_CALL_MS) }
    }

    private fun foreground() {
        val n = build(VoiceEngine.current?.muted == true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        else startForeground(ID, n)
    }

    private fun build(muted: Boolean): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, getString(R.string.voice_channel), NotificationManager.IMPORTANCE_LOW).apply { setSound(null, null) },
            )
        }
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(getString(if (muted) R.string.voice_call_muted else R.string.voice_call_title))
            .setContentText(terminal)
            .setOngoing(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setContentIntent(Notifier.openApp(this, null))
            .addAction(0, getString(if (muted) R.string.voice_unmute else R.string.voice_mute), command(ACTION_MUTE, 1))
            .addAction(0, getString(R.string.voice_hang_up), command(ACTION_HANG_UP, 2))
            .build()
    }

    private fun command(action: String, code: Int) = PendingIntent.getService(
        this, code, Intent(this, VoiceCallService::class.java).setAction(action),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    companion object {
        private const val TAG = "RebanhoVoice"
        private const val ID = 7301
        private const val CHANNEL = "voice_call"
        private const val ACTION_HANG_UP = "app.rebanho.voice.HANG_UP"
        private const val ACTION_STOP = "app.rebanho.voice.STOP"
        private const val ACTION_MUTE = "app.rebanho.voice.MUTE"
        private const val ACTION_REFRESH = "app.rebanho.voice.REFRESH"
        private const val EXTRA_TERMINAL = "terminal"
        private const val MAX_CALL_MS = 4 * 60 * 60_000L

        /** When the person tapped hang-up: logged against the service's end (target: under 300 ms). */
        @Volatile var hangUpTappedAt = 0L

        fun start(context: Context, terminal: String) {
            ContextCompat.startForegroundService(context, Intent(context, VoiceCallService::class.java).putExtra(EXTRA_TERMINAL, terminal))
        }

        fun stop(context: Context) = send(context, ACTION_STOP)

        /** The notification follows mute. */
        fun refresh(context: Context) = send(context, ACTION_REFRESH)

        /** A running foreground service may be sent commands from anywhere (the app counts as foreground). */
        private fun send(context: Context, action: String) {
            runCatching { context.startService(Intent(context, VoiceCallService::class.java).setAction(action)) }
                .onFailure { context.stopService(Intent(context, VoiceCallService::class.java)) }
        }
    }
}
