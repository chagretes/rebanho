package app.rebanho.voice

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VadTest {
    private fun Vad.run(rms: Float, ms: Int, strict: Boolean = false): List<Vad.Event> =
        (0 until ms / 20).map { feed(rms, 20, strict) }.filter { it != Vad.Event.NONE }

    @Test
    fun speechThenSilenceEndsTheTurn() {
        val vad = Vad(endSilenceMs = 800)
        assertEquals(emptyList(), vad.run(0.002f, 1000))
        assertEquals(listOf(Vad.Event.START), vad.run(0.1f, 1600))
        assertEquals(emptyList(), vad.run(0.002f, 700), "a short pause is not the end")
        assertEquals(listOf(Vad.Event.END), vad.run(0.002f, 200))
        assertFalse(vad.speaking)
    }

    @Test
    fun theDefaultPauseIsTwoSecondsAndLongerAfterAFewWords() {
        val vad = Vad()
        vad.run(0.002f, 500)
        vad.run(0.1f, 2000)
        assertEquals(emptyList(), vad.run(0.002f, 1900), "a 1.9 s pause is still the same turn")
        assertEquals(listOf(Vad.Event.END), vad.run(0.002f, 200))
        vad.run(0.1f, 600) // a few words, then a thinking pause
        assertEquals(emptyList(), vad.run(0.002f, 2400), "after a few words it waits 0.6 s more")
        assertEquals(listOf(Vad.Event.END), vad.run(0.002f, 300))
    }

    @Test
    fun flushSendsWhatWasSaidAndDropsABlip() {
        val vad = Vad()
        vad.run(0.002f, 500)
        vad.run(0.1f, 600)
        vad.run(0.002f, 400) // in the pause before the end
        assertEquals(Vad.Event.END, vad.flush())
        assertEquals(Vad.Event.NONE, vad.flush())
        vad.run(0.1f, 120)
        assertEquals(Vad.Event.DISCARD, vad.flush())
    }

    @Test
    fun inACallOnlyNearSpeechCounts() {
        val call = Vad(minLevel = Vad.NEAR_LEVEL, overFloor = Vad.NEAR_OVER_FLOOR)
        call.run(0.002f, 500)
        assertEquals(emptyList(), call.run(0.01f, 1500), "talk across the room")
        assertTrue(call.run(0.12f, 300).contains(Vad.Event.START), "the person at the phone")
    }

    @Test
    fun aNoisyRoomDoesNotRaiseTheBargeInBarAboveTheCap() {
        val vad = Vad(minLevel = Vad.NEAR_LEVEL, overFloor = Vad.NEAR_OVER_FLOOR)
        val ramp = (0 until 150).map { vad.feed(0.002f + 0.00014f * it, 20) } // the room gets loud (~-33 dBFS)
        assertTrue(vad.level(strict = true) <= 0.05f)
        assertTrue(vad.run(0.12f, 360, strict = true).contains(Vad.Event.START), "the person talking over the answer")
    }

    @Test
    fun aBlipIsDiscarded() {
        val vad = Vad(minVoicedMs = 300)
        vad.run(0.002f, 500)
        assertEquals(listOf(Vad.Event.START, Vad.Event.DISCARD), vad.run(0.1f, 120) + vad.run(0.002f, 2700))
    }

    @Test
    fun steadyNoiseNeverStartsSpeech() {
        val vad = Vad()
        assertEquals(emptyList(), vad.run(0.006f, 5000))
    }

    @Test
    fun theFloorFollowsNoiseThatCreepsUp() {
        val vad = Vad()
        val ramp = (0 until 100).flatMap { i -> listOf(vad.feed(0.002f + 0.0002f * i, 20)) }
        assertTrue(ramp.all { it == Vad.Event.NONE }, "a fan spinning up is not speech")
        assertEquals(emptyList(), vad.run(0.022f, 4000))
        assertTrue(vad.run(0.3f, 300).contains(Vad.Event.START), "speech over the fan")
    }

    @Test
    fun aTurnIsCutWhenTheRoomNeverGoesQuiet() {
        val vad = Vad()
        vad.run(0.002f, 500)
        assertTrue(vad.run(0.2f, 31_000).contains(Vad.Event.END))
    }

    @Test
    fun bargeInNeedsLouderAndLongerSpeech() {
        val vad = Vad()
        vad.run(0.002f, 500)
        assertEquals(emptyList(), vad.run(0.015f, 1000, strict = true), "echo left over by the canceller")
        assertEquals(emptyList(), vad.run(0.2f, 260, strict = true), "an echo burst, too short")
        vad.reset()
        assertTrue(vad.run(0.05f, 340, strict = true).contains(Vad.Event.START), "the person's voice, ducked by the canceller")
    }
}
