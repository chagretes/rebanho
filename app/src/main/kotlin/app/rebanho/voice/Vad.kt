package app.rebanho.voice

/**
 * Energy voice activity detection, one frame at a time: when speech starts, and when the person has
 * stopped talking (endpointing). The noise floor follows the room while nobody speaks.
 *
 * [strict] is for barge-in while the answer plays: louder and longer speech is needed, so what the
 * echo canceller lets through of our own voice doesn't count as the person talking (and that leftover
 * echo doesn't move the noise floor).
 */
class Vad(
    /** The pause that ends a turn; changeable while listening (the person's setting). */
    @Volatile var endSilenceMs: Int = 2_000,
    private val minVoicedMs: Int = 300,
    private val startMs: Int = 90,
    /** The quietest frame that counts as speech; a call raises it so only someone near the phone counts. */
    private val minLevel: Float = MIN_LEVEL,
    /** How far above the room's noise floor speech must be. */
    private val overFloor: Float = OVER_FLOOR,
) {
    enum class Event { NONE, START, END, DISCARD }

    private var floor = 0.004f
    private var inSpeech = false
    private var aboveMs = 0
    private var voicedMs = 0
    private var quietMs = 0

    val speaking get() = inSpeech

    fun reset() {
        inSpeech = false
        aboveMs = 0
        voicedMs = 0
        quietMs = 0
    }

    /** Ends the speech now (mute, hang-up): END when it was long enough to send, else DISCARD. */
    fun flush(): Event {
        if (!inSpeech) return Event.NONE
        val enough = voicedMs >= minVoicedMs
        reset()
        return if (enough) Event.END else Event.DISCARD
    }

    /** The bar a frame must clear to count as speech now (logged to tune barge-in). */
    fun level(strict: Boolean): Float = threshold(strict)

    fun feed(rms: Float, ms: Int, strict: Boolean = false): Event {
        val loud = rms > threshold(strict)
        if (!inSpeech) {
            // Noise that creeps up (a fan, traffic) becomes the floor; speech jumps faster than it follows.
            if (!strict) floor += (rms - floor) * (if (rms < floor) FLOOR_FALL else FLOOR_RISE)
            aboveMs = if (loud) aboveMs + ms else 0
            if (aboveMs >= if (strict) STRICT_START_MS else startMs) {
                inSpeech = true
                voicedMs = aboveMs
                quietMs = 0
                return Event.START
            }
            return Event.NONE
        }
        if (loud) { voicedMs += ms; quietMs = 0 } else quietMs += ms
        if (quietMs < endSilence() && voicedMs + quietMs < MAX_SPEECH_MS) return Event.NONE
        val enough = voicedMs >= minVoicedMs
        reset()
        return if (enough) Event.END else Event.DISCARD
    }

    /** A pause after only a few words is usually the person thinking, not the end: wait a bit longer. */
    private fun endSilence() = if (voicedMs < SHORT_SPEECH_MS) endSilenceMs + SHORT_SPEECH_EXTRA_MS else endSilenceMs

    private fun threshold(strict: Boolean): Float {
        val base = maxOf(minLevel, floor * overFloor)
        // Barge-in never needs more than STRICT_CAP: a noisy room raises the floor, not the speaker's level.
        return if (strict) minOf(maxOf(base * STRICT_OVER, STRICT_MIN), STRICT_CAP) else base
    }

    companion object {
        /** For calls: about -36 dBFS, well under speech into the phone and over talk across the room. */
        const val NEAR_LEVEL = 0.015f
        const val NEAR_OVER_FLOOR = 4f
        private const val MIN_LEVEL = 0.012f
        /**
         * Barge-in: about -29 dBFS for 300 ms. The echo canceller ducks the person's voice while the answer
         * plays, and the echo it leaves comes in bursts well under this level and shorter than this time.
         */
        private const val STRICT_MIN = 0.035f
        private const val STRICT_OVER = 1.8f
        private const val STRICT_START_MS = 300 // echo leaks in bursts shorter than this; speech lasts longer
        private const val STRICT_CAP = 0.05f // about -26 dBFS: speech into the phone peaks around -11 to -15
        private const val OVER_FLOOR = 3f
        private const val FLOOR_RISE = 0.02f
        private const val FLOOR_FALL = 0.3f
        private const val SHORT_SPEECH_MS = 1_500
        private const val SHORT_SPEECH_EXTRA_MS = 600
        /** A turn is cut here even if the room never goes quiet. */
        private const val MAX_SPEECH_MS = 30_000
    }
}
