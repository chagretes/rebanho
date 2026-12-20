package app.rebanho.voice

import android.content.Context
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.rebanho.RebanhoApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/**
 * Voice for one terminal: a single turn, or a full-duplex call. In a call the mic never closes: every
 * time the person stops talking, that speech goes to the agent at once as its own turn, even while
 * earlier turns are still being answered. Answers play in the order spoken, never over the person; talking over
 * one stops it. One engine runs at a time, and a new run starts only after the previous one ended.
 */
class VoiceEngine private constructor(
    private val context: Context,
    private val scope: CoroutineScope,
    val serverId: String,
    val terminal: String,
) {
    enum class Phase { IDLE, LISTENING, THINKING, SPEAKING }

    var inCall by mutableStateOf(false)
        private set
    var last by mutableStateOf<VoiceReply?>(null)
        private set

    /** The last replies and news, newest first: what was missed can be read and heard again. */
    val history = mutableStateListOf<VoiceReply>()
    var error by mutableStateOf<String?>(null)
        private set

    /** A short note on the status line (a turn merged with the next one); cleared by the UI. */
    var notice by mutableStateOf<String?>(null)
        private set

    /** Muted: the mic stays open (the call goes on, answers still play) but nothing is sent. */
    var muted by mutableStateOf(false)
        private set
    private var listening by mutableStateOf(false)
    private var speaking by mutableStateOf(false)
    private var pending by mutableIntStateOf(0)

    /** What the strip shows: speaking wins, then turns waiting for an answer, then listening. */
    val phase: Phase
        get() = when {
            speaking -> Phase.SPEAKING
            pending > 0 -> Phase.THINKING
            listening -> Phase.LISTENING
            else -> Phase.IDLE
        }

    private val player = VoicePlayer()
    private var job: Job? = null
    @Volatile private var callAudio: CallAudio? = null
    @Volatile private var liveVad: Vad? = null
    @Volatile private var callAnswers: Channel<Deferred<VoiceReply?>>? = null

    /** The pause setting changed: a call in progress uses it from its next turn. */
    fun pauseChanged() { liveVad?.endSilenceMs = pauseMs }
    @Volatile private var userTalking = false
    @Volatile private var playbackPeak = 0f
    @Volatile private var playbackFrames = 0
    @Volatile private var bargedIn = false
    @Volatile private var liveBar = 0.025f

    /** Until then barge-in needs strict speech: the echo canceller's tail after an answer. */
    @Volatile private var strictUntil = 0L

    /** This terminal's computer's voice mod, else another connected computer's, relaying. */
    private fun client(): VoiceTurns? = VoiceClient.forServer(RebanhoApp.instance.repo.herd.value, serverId)

    private val lang get() = RebanhoApp.instance.settings.voiceLang
    private val pauseMs get() = RebanhoApp.instance.settings.voicePauseMs
    val audioMode get() = AudioMode.of(RebanhoApp.instance.settings.voiceAudio)

    /** A new audio choice. A call in progress starts again with it (the mic and route change with it). */
    fun chooseAudio(mode: AudioMode) {
        RebanhoApp.instance.settings.voiceAudio = mode.name
        if (inCall) startCall()
    }

    /** Loads the models on the Mac ahead of the first turn. */
    fun warm() {
        val c = client() ?: return
        scope.launch { c.warm(terminal) }
    }

    fun startCall() = start(call = true)

    /** One turn: listen until the person stops talking, answer, done. */
    fun once() = start(call = false)

    /**
     * Instant: mic and playback stop, the screen and notification update and the service ends now. The
     * cancelled run (an SSH turn in flight, the mic's last frame) finishes on its own, in the background.
     */
    fun hangUp() {
        val wasCall = inCall
        if (wasCall) VoiceCallService.hangUpTappedAt = android.os.SystemClock.elapsedRealtime()
        job?.cancel()
        player.stop()
        listening = false
        speaking = false
        pending = 0
        inCall = false
        muted = false
        callAudio?.end()
        if (wasCall) VoiceCallService.stop(context)
    }

    fun toggleMute() {
        if (!inCall) return
        muted = !muted
        VoiceCallService.refresh(context)
    }

    fun clearError() { error = null }

    fun clearNotice() { notice = null }

    /** Stops what is being said now (the answer counts as heard: it is in [history]). */
    fun skip() = player.stop()

    /** Says [reply] again: in a call it waits in the answers' queue, so it never plays over anyone. */
    fun replay(reply: VoiceReply) {
        if (reply.audio.isEmpty()) return
        callAnswers?.let { it.trySend(CompletableDeferred(reply)); return }
        if (job?.isActive == true) return
        job = scope.launch { speak(reply.audio, call = false) }
    }

    private fun heard(reply: VoiceReply) {
        last = reply
        history.add(0, reply)
        while (history.size > HISTORY) history.removeAt(history.lastIndex)
    }

    private fun start(call: Boolean) {
        val previous = active
        current?.takeIf { it !== this }?.hangUp()
        current = this
        hangUp()
        // Lazy: job and active point at this run before its body runs, so its cleanup always recognises it.
        val run = scope.launch(start = CoroutineStart.LAZY) {
            // The previous run's cleanup (audio mode, service, state) must be over before this one begins.
            previous?.cancelAndJoin()
            error = null
            inCall = call
            if (call) VoiceCallService.start(context, terminal)
            try {
                if (call) converse() else single()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failUnlessCancelled(e)
            } finally {
                // Only if no newer run took over (hang-up already did this at once).
                if (active === coroutineContext[Job]) {
                    listening = false
                    speaking = false
                    pending = 0
                    inCall = false
                    muted = false
                    if (call) VoiceCallService.stop(context) // a call that ended by itself (the mic failed)
                }
            }
        }
        job = run
        active = run
        run.start()
    }

    private suspend fun single() {
        listening = true
        val wav = withContext(Dispatchers.IO) { listenOnce() }
        listening = false
        if (wav == null) { error = NOT_HEARD; return }
        val c = client() ?: throw java.io.IOException(NO_VOICE)
        pending = 1
        val reply = try { c.turn(terminal, wav, lang) } finally { pending = 0 }
        heard(reply)
        speak(reply.audio, call = false)
    }

    /** The first utterance, or null when nobody spoke within [NO_SPEECH_MS]. */
    private suspend fun listenOnce(): ByteArray? {
        val vad = Vad(endSilenceMs = pauseMs)
        val cut = Utterance()
        var waited = 0
        var wav: ByteArray? = null
        Mic(call = false).read { frame ->
            waited += Mic.FRAME_MS
            when (vad.feed(frame.rms, Mic.FRAME_MS)) {
                Vad.Event.START -> cut.begin()
                Vad.Event.END -> wav = cut.finish(frame)
                Vad.Event.DISCARD -> cut.drop()
                Vad.Event.NONE -> {}
            }
            cut.add(frame)
            wav == null && (vad.speaking || waited < NO_SPEECH_MS)
        }
        return wav
    }

    /** The call: the mic, the turns in flight and the answers' playback all run at the same time. */
    private suspend fun converse() {
        val audio = CallAudio(context, audioMode)
        callAudio = audio
        audio.begin()
        // One entry per utterance, in the order spoken: answers play in that order, whichever comes back first.
        val answers = Channel<Deferred<VoiceReply?>>(Channel.UNLIMITED)
        callAnswers = answers
        try {
            coroutineScope {
                val call = this // Main: all engine state is written here; only the SSH read runs on IO
                launch { for (reply in answers) reply.await()?.let { playWhenQuiet(it) } }
                launch { watchNews(answers) }
                listening = true
                withContext(Dispatchers.IO) {
                    listenAll { wav ->
                        audio.sent()
                        answers.trySend(call.async { ask(wav) })
                    }
                }
            }
        } finally {
            audio.end()
            if (callAudio === audio) callAudio = null
            liveVad = null
            if (callAnswers === answers) callAnswers = null
        }
    }

    /** One turn of the call. A failure shows on the strip and the call goes on. */
    private suspend fun ask(wav: ByteArray): VoiceReply? {
        pending++
        try {
            val c = client() ?: throw java.io.IOException(NO_VOICE)
            val reply = c.turn(terminal, wav, lang)
            if (reply.status == MERGED) { notice = MERGED; return null } // the next turn answers both
            return reply.also { heard(it); error = null }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failUnlessCancelled(e) // a hang-up interrupts the SSH read as an IOException: not a failure
            return null
        } finally {
            pending = (pending - 1).coerceAtLeast(0) // hang-up may have zeroed it already
        }
    }

    /**
     * News the agent sends on its own during the call ("Novidade: ..."): queued behind the answers, so it
     * never plays over the person. Mute doesn't stop it (mute is about the person's mic).
     */
    private suspend fun watchNews(answers: Channel<Deferred<VoiceReply?>>) {
        var cursor: Long? = null
        while (true) {
            val c = client()
            if (c == null) { delay(NEWS_RETRY_MS); continue }
            try {
                val asked = System.currentTimeMillis()
                val found = c.watch(terminal, cursor, lang)
                cursor = found.cursor ?: cursor
                val news = found.news
                if (news != null) { heard(news); answers.trySend(CompletableDeferred(news)) }
                // A mod that doesn't watch answers at once with nothing: don't start one every few ms.
                else if (System.currentTimeMillis() - asked < NEWS_QUICK_MS) delay(NEWS_RETRY_MS)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                delay(NEWS_RETRY_MS) // the link dropped or the Mac is busy: the call goes on, news resumes
            }
        }
    }

    /** Answers wait for the person to finish talking; talking over one stops it (see [listenAll]). */
    private suspend fun playWhenQuiet(reply: VoiceReply) {
        do { while (userTalking) delay(50) } while (!speak(reply.audio, call = true))
        strictUntil = System.currentTimeMillis() + ECHO_TAIL_MS
    }

    /** False when the person started talking right as it was about to play: try again when they stop. */
    private suspend fun speak(audio: ByteArray, call: Boolean): Boolean {
        if (audio.isEmpty()) return true
        player.arm()
        playbackPeak = 0f
        playbackFrames = 0
        bargedIn = false
        speaking = true
        try {
            if (call && userTalking) return false
            player.play(audio, call)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failUnlessCancelled(e)
        } finally {
            speaking = false
            // Numbers only, never audio or words: how loud the person got while the answer played.
            if (call) Log.i(TAG, "playback: peak %.3f, frames %d, barge-in bar %.3f, barged in: %s, muted: %s"
                .format(playbackPeak, playbackFrames, liveBar, bargedIn, muted))
        }
        return true
    }

    /** Never stops listening: each utterance goes to [onTurn] as soon as the person goes quiet. */
    private suspend fun listenAll(onTurn: (ByteArray) -> Unit) {
        val vad = Vad(endSilenceMs = pauseMs, minLevel = Vad.NEAR_LEVEL, overFloor = Vad.NEAR_OVER_FLOOR)
        liveVad = vad
        val cut = Utterance()
        Mic(call = true).read { frame ->
            if (muted) {
                // What was said before the mute (still in its end-of-speech pause) is sent, not dropped.
                if (vad.flush() == Vad.Event.END) onTurn(cut.finish(frame)) else cut.drop()
                userTalking = false
                return@read true
            }
            val strict = speaking || System.currentTimeMillis() < strictUntil
            if (speaking) { playbackPeak = maxOf(playbackPeak, frame.rms); playbackFrames++ }
            when (vad.feed(frame.rms, Mic.FRAME_MS, strict)) {
                Vad.Event.START -> {
                    cut.begin()
                    userTalking = true
                    if (speaking) { bargedIn = true; player.stop() } // barge-in
                    liveBar = vad.level(true)
                }
                Vad.Event.END -> { userTalking = false; onTurn(cut.finish(frame)) }
                Vad.Event.DISCARD -> { userTalking = false; cut.drop() }
                Vad.Event.NONE -> {}
            }
            cut.add(frame)
            true
        }
    }

    private fun fail(e: Exception) {
        error = e.message ?: e.javaClass.simpleName
    }

    private suspend fun failUnlessCancelled(e: Exception) {
        currentCoroutineContext().ensureActive()
        fail(e)
    }

    /** Collects one utterance's audio, starting a little before speech was detected. */
    private class Utterance {
        private val preRoll = ArrayDeque<ByteArray>()
        private var out: ByteArrayOutputStream? = null

        fun begin() {
            out = ByteArrayOutputStream().apply { preRoll.forEach { write(it) } }
        }

        fun add(frame: Mic.Frame) {
            out?.write(frame.pcm)
            preRoll.addLast(frame.pcm)
            while (preRoll.size > PRE_ROLL_FRAMES) preRoll.removeFirst()
        }

        fun finish(frame: Mic.Frame): ByteArray {
            val pcm = (out ?: ByteArrayOutputStream()).apply { write(frame.pcm) }.toByteArray()
            out = null
            return Wav.encode(pcm, Mic.RATE)
        }

        fun drop() { out = null }
    }

    companion object {
        /** The engine with a turn or call on (or the last one): the notification's hang-up reaches it. */
        @Volatile var current: VoiceEngine? = null
            private set

        /** The running (or last) run of any engine: the next run waits for it to end. */
        @Volatile private var active: Job? = null

        const val NOT_HEARD = "not-heard"
        const val MERGED = "merged"
        const val NO_VOICE = "no-voice-mod"
        private const val NO_SPEECH_MS = 8_000
        private const val PRE_ROLL_FRAMES = 15 // 300 ms
        private const val ECHO_TAIL_MS = 300L
        private const val NEWS_RETRY_MS = 3_000L
        private const val NEWS_QUICK_MS = 2_000L // a watching mod holds the request ~25 s
        private const val HISTORY = 10
        private const val TAG = "RebanhoVoice"

        /** The engine of this terminal: the running one if it is this terminal's, else a new idle one. */
        fun of(context: Context, serverId: String, terminal: String): VoiceEngine =
            current?.takeIf { it.serverId == serverId && it.terminal == terminal }
                ?: VoiceEngine(context.applicationContext, RebanhoApp.instance.scope, serverId, terminal)
    }
}
