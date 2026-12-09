package app.rebanho.protocol

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.io.ByteArrayInputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FrameCodecTest {
    @Test
    fun roundTrip() {
        val bytes = FrameCodec.encode(7, FrameKind.DATA, "olá".toByteArray()) +
            FrameCodec.encode(0xFFFFFFF0L, FrameKind.RESIZE, FrameCodec.size(120, 40))
        val input = ByteArrayInputStream(bytes)
        val a = FrameCodec.read(input)!!
        assertEquals(7, a.channel)
        assertEquals("olá", String(a.payload))
        val b = FrameCodec.read(input)!!
        assertEquals(0xFFFFFFF0L, b.channel)
        assertEquals(120 to 40, FrameCodec.readSize(b.payload))
        assertNull(FrameCodec.read(input))
    }
}

class FleetStateTest {
    private fun n(json: String): Notification {
        val o = HcJson.parseToJsonElement(json).jsonObject
        return Notification(o["method"]!!.toString().trim('"'), o["params"] as JsonObject)
    }

    private val t7 = """{"address":"t7","cols":80,"rows":24,"created_ms":1,"cwd":"/x","labels":{},"screen":"","state":"live","title":"claude"}"""

    @Test
    fun appliesEventsInOrder() {
        val fleet = FleetState()
        fleet.reset(10, emptyList())
        fleet.apply(n("""{"method":"event","params":{"seq":11,"type":"created","terminal":"t7","data":$t7}}"""))
        assertEquals(1, fleet.terminals.size)

        val change = fleet.apply(n("""{"method":"event","params":{"seq":12,"type":"status","terminal":"t7","data":{"status":{"state":"blocked","app":"claude-code","kind":"permission"},"reported":true,"status_ms":5}}}"""))
        assertIs<FleetState.Change.StatusChanged>(change)
        assertEquals("blocked", fleet["t7"]!!.statusWord)
        assertTrue(fleet["t7"]!!.needsAttention)

        // Old seq is ignored.
        fleet.apply(n("""{"method":"event","params":{"seq":12,"type":"title","terminal":"t7","data":{"title":"old"}}}"""))
        assertEquals("claude", fleet["t7"]!!.title)

        fleet.apply(n("""{"method":"event","params":{"seq":13,"type":"finished","terminal":"t7","data":{"reason":"exited","exit_code":0,"finished_ms":9}}}"""))
        assertEquals("finished", fleet["t7"]!!.state)

        fleet.apply(n("""{"method":"event","params":{"seq":14,"type":"removed","terminal":"t7","data":{}}}"""))
        assertTrue(fleet.terminals.isEmpty())
    }

    @Test
    fun labelledTabJoinsItsDocumentSpace() {
        fun term(id: String, labels: String) = HcJson.decodeFromString(Terminal.serializer(), t7.replace("\"t7\"", "\"$id\"").replace("{}", labels))
        val a = term("t1", """{"herdr.space":"sp1","herdr.tab":"tb1"}""")
        val b = term("t2", """{"herdr.space":"sp1","herdr.tab":"new1","where":"wm / logs"}""")
        val c = term("t3", """{"herdr.space":"rbx","herdr.tab":"rbt","where":"api / main"}""")
        val doc = HcJson.decodeFromString(
            HerdrAppDoc.serializer(),
            """{"spaces":[{"id":"sp1","name":"wm","folder":"/c/wm","tabs":[{"id":"tb1","name":"","root":{"type":"row","children":[{"type":"block","content":{"terminal":"t1"}}]}}]}]}"""
        )
        val spaces = FleetLayout.group(listOf(a, b, c), doc)
        assertEquals(listOf("wm", "api"), spaces.map { it.name })
        assertEquals(listOf("1", "logs"), spaces[0].tabs.map { it.name })
        assertEquals(listOf("main"), spaces[1].tabs.map { it.name })
    }

    @Test
    fun groupsByLayoutDocument() {
        val a = HcJson.decodeFromString(Terminal.serializer(), t7.replace("\"t7\"", "\"t1\"").replace("{}", """{"herdr.space":"sp1","herdr.tab":"tb1"}"""))
        val b = HcJson.decodeFromString(Terminal.serializer(), t7.replace("\"t7\"", "\"t2\""))
        val doc = HcJson.decodeFromString(
            HerdrAppDoc.serializer(),
            """{"spaces":[{"id":"sp1","name":"wm","folder":"/c/wm","tabs":[{"id":"tb1","name":"","root":{"type":"row","children":[{"type":"block","content":{"terminal":"t1"}}]}}]}]}"""
        )
        val spaces = FleetLayout.group(listOf(a, b), doc)
        assertEquals(listOf("wm", "Other"), spaces.map { it.name })
        assertEquals(listOf("t1"), spaces[0].terminals.map { it.address })
        assertEquals(listOf("t2"), spaces[1].terminals.map { it.address })
    }
}

class LinkFinderTest {
    @Test
    fun findsUrlUnderTap() {
        val row = "veja https://github.com/herdrdev/herdr/pull/12. obrigado"
        kotlin.test.assertEquals("https://github.com/herdrdev/herdr/pull/12", LinkFinder.at(listOf(row), 0, 10))
        kotlin.test.assertNull(LinkFinder.at(listOf(row), 0, 1))
        kotlin.test.assertNull(LinkFinder.at(listOf(row), 0, 48)) // "obrigado"
    }

    @Test
    fun joinsWrappedRows() {
        val rows = listOf("abc https://exa", "mple.com/x/y   ")
        kotlin.test.assertEquals("https://example.com/x/y", LinkFinder.at(rows, 1, 3))
        kotlin.test.assertEquals("https://example.com/x/y", LinkFinder.at(rows, 0, 6))
    }

    @Test
    fun keepsBalancedParensAndAddsScheme() {
        kotlin.test.assertEquals("https://en.wikipedia.org/wiki/Foo_(bar)", LinkFinder.at(listOf("(https://en.wikipedia.org/wiki/Foo_(bar))"), 0, 5))
        kotlin.test.assertEquals("https://www.example.com", LinkFinder.at(listOf("em www.example.com."), 0, 5))
    }

    @Test
    fun findsImagePaths() {
        val row = "O arquivo é ~/Codes/rebanho/.devtest/i5.png. Pronto"
        kotlin.test.assertEquals("~/Codes/rebanho/.devtest/i5.png", LinkFinder.imagePathAt(listOf(row), 0, 20))
        kotlin.test.assertNull(LinkFinder.imagePathAt(listOf(row), 0, 48))
        kotlin.test.assertEquals("1.png", LinkFinder.imagePathAt(listOf("shots/Tela 1.png"), 0, 13))
        kotlin.test.assertEquals("/tmp/a.JPG", LinkFinder.imagePathAt(listOf("(/tmp/a.JPG)"), 0, 3))
        kotlin.test.assertNull(LinkFinder.imagePathAt(listOf("arquivo.pngx"), 0, 3))
        val wrapped = listOf("ver /Users/x/scr", "een.png agora   ")
        kotlin.test.assertEquals("/Users/x/screen.png", LinkFinder.imagePathAt(wrapped, 1, 2))
        kotlin.test.assertTrue(LinkFinder.isImagePath("/a/b.HEIC"))
        kotlin.test.assertFalse(LinkFinder.isImagePath("/a/b.txt"))
    }
}
