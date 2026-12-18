package app.rebanho.voice

import app.rebanho.protocol.HcJson
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The contract with the Mac's voice mod (herdr_voice/mod.py and turn.py). */
class VoiceReplyTest {
    private fun parse(json: String) = VoiceReply.from(HcJson.parseToJsonElement(json).jsonObject)

    @Test
    fun aTurn() {
        val r = parse("""{"keep": true, "voice": {"transcript": "oi", "lang": "pt", "status": "done", "short": "Olá.", "full": "Olá.\n---\nMais.", "audio": "AAEC", "timings": {"stt": 0.3}}}""")
        assertEquals("oi", r.transcript)
        assertEquals("done", r.status)
        assertEquals("Olá.", r.short)
        assertTrue(r.full.contains("Mais."))
        assertContentEquals(byteArrayOf(0, 1, 2), r.audio)
    }

    @Test
    fun noAudioWhenSpeechFailedOnTheMac() {
        assertEquals(0, parse("""{"voice": {"short": "Feito.", "audio": ""}}""").audio.size)
    }

    @Test
    fun anErrorRaises() {
        val e = assertFailsWith<java.io.IOException> { parse("""{"keep": true, "error": "Open a terminal before speaking."}""") }
        assertEquals("Open a terminal before speaking.", e.message)
    }
}
