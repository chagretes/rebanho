package app.rebanho.voice

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator

/** Where a call's audio goes. All of them are a phone call (echo canceller, barge-in). */
enum class AudioMode {
    /** Phone mic and speaker, never Bluetooth: the car's Bluetooth stays on whatever it's playing. Default. */
    INTERNAL,
    /** A voice headset (car, earbuds) for the call. */
    BLUETOOTH,
    /** A voice headset if one is there when the call starts, else the phone's speaker. */
    AUTO;

    companion object {
        fun of(name: String?): AudioMode = entries.firstOrNull { it.name == name } ?: INTERNAL
    }
}

/**
 * The audio around a call: communication mode (so the echo canceller has the answer as reference),
 * routed once by [mode] when the call starts; and a short vibration when a turn is sent (a tone would
 * be heard by the open mic at the start of the next turn).
 */
class CallAudio(context: Context, val mode: AudioMode) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val vibrator = context.getSystemService(Vibrator::class.java)
    private var previousMode: Int? = null

    fun begin() {
        if (previousMode != null) return
        // A previous call that didn't restore (it shouldn't happen) must not become what we restore to.
        previousMode = audio.mode.takeIf { it != AudioManager.MODE_IN_COMMUNICATION } ?: AudioManager.MODE_NORMAL
        audio.mode = AudioManager.MODE_IN_COMMUNICATION
        route()
    }

    /** Safe to call more than once: hang-up calls it at once, the call's own cleanup again later. */
    fun end() {
        val mode = previousMode ?: return
        previousMode = null
        unroute()
        audio.mode = mode
    }

    /** The turn went to the Mac. */
    fun sent() {
        runCatching { vibrator?.vibrate(VibrationEffect.createOneShot(30, VibrationEffect.DEFAULT_AMPLITUDE)) }
    }

    @Suppress("DEPRECATION") // setSpeakerphoneOn is the only way below Android 12
    private fun route() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            pick(audio.availableCommunicationDevices)?.let { audio.setCommunicationDevice(it) }
        } else {
            val wired = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in WIRED_TYPES }
            audio.isSpeakerphoneOn = mode == AudioMode.INTERNAL || !wired
        }
    }

    /** The chosen kind of device if it's there, else what AUTO picks: a headset, else the loudspeaker. */
    private fun pick(available: List<AudioDeviceInfo>): AudioDeviceInfo? {
        fun first(types: List<Int>) = types.firstNotNullOfOrNull { type -> available.firstOrNull { it.type == type } }
        val chosen = when (mode) {
            AudioMode.INTERNAL -> return first(listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)) // never a headset
            AudioMode.BLUETOOTH -> first(BLUETOOTH_TYPES)
            else -> null
        }
        return chosen ?: first(BLUETOOTH_TYPES + WIRED_TYPES) ?: first(listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
    }

    @Suppress("DEPRECATION")
    private fun unroute() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) audio.clearCommunicationDevice() else audio.isSpeakerphoneOn = false
    }

    companion object {
        /** Voice-capable headsets. A2DP-only Bluetooth can't carry a call, so it isn't here. */
        private val BLUETOOTH_TYPES = listOf(AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_SCO)
        private val WIRED_TYPES = listOf(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET)

        /** The modes that make sense now: Bluetooth and wired only when such a device is there. */
        fun available(context: Context): List<AudioMode> {
            val audio = context.getSystemService(AudioManager::class.java)
            val types = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type }.toSet()
            val bluetooth = types.any { it in BLUETOOTH_TYPES || it == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }
            return AudioMode.entries.filter {
                when (it) {
                    AudioMode.BLUETOOTH -> bluetooth
                    else -> true
                }
            }
        }
    }
}
