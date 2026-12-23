package com.voicepad.app.glasses

import com.voicepad.app.glasses.basis.G1Protocol
import com.voicepad.app.glasses.basis.TouchKind
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class G1ProtocolTest {

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    @Test
    fun shortPageIsOnePacketWithTheDemoAppsHeader() {
        val packets = G1Protocol.text("hi", seq = 7)
        assertEquals(1, packets.size)
        assertArrayEquals(
            bytes(0x4E, 7, 1, 0, 0x71, 0, 0, 1, 1, 'h'.code, 'i'.code),
            packets[0],
        )
    }

    @Test
    fun fullPageIsSplitIntoPacketsOf191TextBytes() {
        // Five full 40-column lines: 200 characters plus four newlines.
        val page = List(GlassesScreen.LINES) { "x".repeat(GlassesScreen.COLUMNS) }.joinToString("\n")
        val packets = G1Protocol.text(page, seq = 3)
        assertEquals(2, packets.size)
        packets.forEachIndexed { index, packet ->
            assertEquals(0x4E.toByte(), packet[0])
            assertEquals(3.toByte(), packet[1])
            assertEquals(2.toByte(), packet[2])
            assertEquals(index.toByte(), packet[3])
            assertTrue("packet $index is ${packet.size} bytes", packet.size <= 9 + G1Protocol.TEXT_CHUNK)
        }
        val rejoined = packets.flatMap { it.drop(9) }.toByteArray().decodeToString()
        assertEquals(page, rejoined)
    }

    @Test
    fun widePageInUtf8StillFitsEachPacket() {
        // 20 Han characters fill a line: 60 UTF-8 bytes each, 300 for a page.
        val page = List(GlassesScreen.LINES) { "你".repeat(20) }.joinToString("\n")
        val packets = G1Protocol.text(page, seq = 0)
        assertEquals(2, packets.size)
        assertTrue(packets.all { it.size <= 9 + G1Protocol.TEXT_CHUNK })
        assertEquals(page, packets.flatMap { it.drop(9) }.toByteArray().decodeToString())
    }

    @Test
    fun everyPacketDecodesOnItsOwn() {
        // Re-joining the packets and decoding hides the problem: a page of Han
        // characters is ~300 UTF-8 bytes, so a 191-byte boundary falls inside one of
        // them. The glasses decode the bytes of each packet, not the whole page, so
        // each one has to be valid UTF-8 by itself.
        val page = List(GlassesScreen.LINES) { "你".repeat(20) }.joinToString("\n")
        val packets = G1Protocol.text(page, seq = 0)
        assertEquals(2, packets.size)
        packets.forEachIndexed { index, packet ->
            val payload = packet.drop(9).toByteArray()
            assertTrue("packet $index is ${payload.size} bytes", payload.size <= G1Protocol.TEXT_CHUNK)
            val text = payload.decodeToString()
            assertFalse("packet $index has a replacement mark", text.contains('\uFFFD'))
            assertArrayEquals("packet $index does not round-trip", payload, text.encodeToByteArray())
        }
    }

    @Test
    fun astralCharactersAreNotSplitBetweenPackets() {
        // An emoji is four bytes and two Chars: a cut between the halves of the
        // surrogate pair breaks the glyph exactly like a split Han character.
        val page = "😀".repeat(60) // 240 bytes
        val packets = G1Protocol.text(page, seq = 0)
        assertTrue(packets.size >= 2)
        packets.forEachIndexed { index, packet ->
            val payload = packet.drop(9).toByteArray()
            assertTrue("packet $index is ${payload.size} bytes", payload.size <= G1Protocol.TEXT_CHUNK)
            assertEquals("packet $index does not round-trip", payload.toList(), payload.decodeToString().encodeToByteArray().toList())
        }
        assertEquals(page, packets.flatMap { it.drop(9) }.toByteArray().decodeToString())
    }

    @Test
    fun sequenceWrapsAtOneByte() {
        assertEquals(0x01.toByte(), G1Protocol.text("a", seq = 257)[0][1])
    }

    @Test
    fun emptyPageIsStillOnePacket() {
        assertEquals(1, G1Protocol.text("", seq = 0).size)
    }

    @Test
    fun heartbeatMatchesTheOfficialApp() {
        assertArrayEquals(bytes(0x25, 6, 0, 5, 0x04, 5), G1Protocol.heartbeat(5))
        assertTrue(G1Protocol.heartbeatAnswered(bytes(0x25, 6, 0, 5, 0x04, 5)))
        assertFalse(G1Protocol.heartbeatAnswered(bytes(0x25, 6)))
    }

    @Test
    fun acknowledgementsReadTheStatusByte() {
        assertTrue(G1Protocol.accepted(bytes(0x4E, 0xC9)))
        assertTrue(G1Protocol.accepted(bytes(0x4E, 0xCB)))
        assertFalse(G1Protocol.accepted(bytes(0x4E, 0xCA)))
        assertFalse(G1Protocol.accepted(bytes(0x4E)))
        assertFalse(G1Protocol.accepted(null))
    }

    @Test
    fun batteryLevelIsReadFromTheReport() {
        assertEquals(94, G1Protocol.batteryLevel(bytes(0x2C, 0x66, 0x5E, 0x00)))
        assertNull(G1Protocol.batteryLevel(bytes(0x2C, 0x01, 0x5E)))
        assertNull(G1Protocol.batteryLevel(bytes(0x4E, 0x66, 0x5E)))
    }

    // touch events --------------------------------------------------------------------------------

    @Test
    fun touchKindMapsEveryGestureSubCode() {
        assertEquals(TouchKind.SINGLE, G1Protocol.touchKind(bytes(0xF5, 0x01)))
        assertEquals(TouchKind.DOUBLE, G1Protocol.touchKind(bytes(0xF5, 0x00)))
        assertEquals(TouchKind.TILT_UP, G1Protocol.touchKind(bytes(0xF5, 0x02)))
        assertEquals(TouchKind.TILT_DOWN, G1Protocol.touchKind(bytes(0xF5, 0x03)))
        assertEquals(TouchKind.TRIPLE, G1Protocol.touchKind(bytes(0xF5, 0x04)))
        assertEquals(TouchKind.TRIPLE, G1Protocol.touchKind(bytes(0xF5, 0x05)))
        assertEquals(TouchKind.HOLD, G1Protocol.touchKind(bytes(0xF5, 0x17)))
        assertEquals(TouchKind.HOLD_RELEASE, G1Protocol.touchKind(bytes(0xF5, 0x18)))
    }

    @Test
    fun brightnessEchoIsNotATouch() {
        // F5 12 is the brightness echo: touchKind must say null so the tap
        // handler never mistakes it for a gesture.
        assertNull(G1Protocol.touchKind(bytes(0xF5, 0x12, 0x15)))
    }

    @Test
    fun malformedEventPacketsAreNotTouches() {
        assertNull(G1Protocol.touchKind(null))
        assertNull(G1Protocol.touchKind(bytes(0xF5)))
        assertNull(G1Protocol.touchKind(bytes()))
        assertNull(G1Protocol.touchKind(bytes(0x4E, 0x01)))
        assertNull(G1Protocol.touchKind(bytes(0xF5, 0x7F)))
    }

    // brightness ----------------------------------------------------------------------------------

    @Test
    fun brightnessPacketIsCommandLevelAuto() {
        assertArrayEquals(bytes(0x01, 21, 0), G1Protocol.brightness(21, auto = 0))
        assertArrayEquals(bytes(0x01, 42, 1), G1Protocol.brightness(42, auto = 1))
        assertArrayEquals(bytes(0x01, 0, 0), G1Protocol.brightness(0, auto = 0))
    }

    @Test
    fun brightnessLevelOutsideTheFirmwareRangeIsRefused() {
        assertThrows(IllegalArgumentException::class.java) { G1Protocol.brightness(-1, auto = 0) }
        assertThrows(IllegalArgumentException::class.java) { G1Protocol.brightness(43, auto = 0) }
    }

    @Test
    fun brightnessQueryIsOneByte() {
        assertArrayEquals(bytes(0x29), G1Protocol.brightnessQuery())
    }

    @Test
    fun brightnessEchoLevelIsReadFromThePush() {
        assertEquals(21, G1Protocol.brightnessEchoLevel(bytes(0xF5, 0x12, 0x15)))
        assertEquals(0, G1Protocol.brightnessEchoLevel(bytes(0xF5, 0x12, 0x00)))
        assertEquals(42, G1Protocol.brightnessEchoLevel(bytes(0xF5, 0x12, 0x2A)))
        // Not an echo: a touch, a short packet, another command, nothing.
        assertNull(G1Protocol.brightnessEchoLevel(bytes(0xF5, 0x01, 0x15)))
        assertNull(G1Protocol.brightnessEchoLevel(bytes(0xF5, 0x12)))
        assertNull(G1Protocol.brightnessEchoLevel(bytes(0x2C, 0x12, 0x15)))
        assertNull(G1Protocol.brightnessEchoLevel(null))
    }

    @Test
    fun brightnessReadingIsTakenFromTheQueryAnswer() {
        assertEquals(Pair(21, 0), G1Protocol.brightnessReading(bytes(0x29, 0x65, 0x15, 0x00)))
        assertEquals(Pair(42, 1), G1Protocol.brightnessReading(bytes(0x29, 0x65, 0x2A, 0x01)))
        // Refused (status != 0x65), short, other command, absent.
        assertNull(G1Protocol.brightnessReading(bytes(0x29, 0xCA, 0x15, 0x00)))
        assertNull(G1Protocol.brightnessReading(bytes(0x29, 0x65, 0x15)))
        assertNull(G1Protocol.brightnessReading(bytes(0x2C, 0x65, 0x15, 0x00)))
        assertNull(G1Protocol.brightnessReading(null))
    }
}
