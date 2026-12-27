package dev.memo.probe

import dev.memo.probe.ProbeWire.Frame
import dev.memo.probe.ProbeWire.Kind.ACK
import dev.memo.probe.ProbeWire.Kind.PING
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class ProbeWireTest {
    @Test fun roundTripHandlesConcatenatedAndFragmentedFrames() {
        val frames = listOf(Frame(PING, "win-01"), Frame(ACK, "android_02"), Frame(PING, "a".repeat(64)))
        val out = ByteArrayOutputStream()
        frames.forEach { ProbeWire.write(out, it) }
        assertEquals("PING win-01\nACK android_02\nPING ${"a".repeat(64)}\n", out.toString("UTF-8"))
        val fragmented = object : ByteArrayInputStream(out.toByteArray()) {
            override fun read(b: ByteArray, off: Int, len: Int) = super.read(b, off, minOf(len, 2))
        }
        val received = mutableListOf<Frame>()
        ProbeWire.receive(fragmented) { received.add(it) }
        assertEquals(frames, received)
    }

    @Test fun ignoresBrokenFramesWithoutLosingNextValidOne() {
        val broken = listOf(
            "ACK ", "PONG win", "PING win\r", "PING a.b", "ACK x y", "\uFEFFPING a",
            "PING 123中文", "PING ${"b".repeat(65)}", "X".repeat(4096) + "PING trick"
        )
        val received = mutableListOf<Frame>()
        val input = broken.joinToString("\n") + "\nPING valid\nACK incomplete"
        ProbeWire.receive(input.byteInputStream()) { received.add(it) }
        assertEquals(listOf(Frame(PING, "valid")), received)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsOutgoingLineBreaks() {
        ProbeWire.write(ByteArrayOutputStream(), Frame(PING, "x\nACK x"))
    }

    @Test fun respondsOnceToEachPingAndNeverRepliesToAcks() {
        val out = ByteArrayOutputStream()
        val exchange = ProbeExchange(out) {}
        val input = "PING win-001\nACK unknown\nPING win-002\n".byteInputStream()
        ProbeWire.receive(input) { exchange.receive(it, "visible=false") }
        assertEquals("ACK win-001\nACK win-002\n", out.toString("UTF-8"))
    }

    @Test fun acceptsReorderedAcksOnlyOnceAndOnlyOnOriginalConnection() {
        val out = ByteArrayOutputStream()
        val events = mutableListOf<String>()
        val exchange = ProbeExchange(out) { events.add(it) }
        repeat(3) { exchange.ping() }
        val ids = out.toString("UTF-8").trim().lines().map { it.removePrefix("PING ") }
        assertEquals(3, ids.distinct().size)
        listOf("not-found", ids[1], ids[0], ids[1]).forEach { exchange.receive(Frame(ACK, it), "") }
        ProbeExchange(out) { events.add(it) }.receive(Frame(ACK, ids[2]), "")
        assertEquals(2, events.count { it.contains("往返成功") })
        assertEquals(3, events.count { it.contains("未匹配或重复") })
    }
}
