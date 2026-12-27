package dev.memo.probe

import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import dev.memo.probe.ProbeWire.Frame
import dev.memo.probe.ProbeWire.Kind

internal object ProbeWire {
    val serviceId: UUID = UUID.fromString("6177b545-ef57-4ab4-b688-99a12ed6bc11")
    private const val LIMIT = 1024
    private val format = Regex("(PING|ACK) ([a-zA-Z0-9_-]{1,64})")

    enum class Kind { PING, ACK }
    data class Frame(val kind: Kind, val id: String)

    fun write(out: OutputStream, frame: Frame) {
        val line = "${frame.kind} ${frame.id}"
        require(format.matches(line))
        out.write("$line\n".toByteArray(Charsets.UTF_8))
        out.flush()
    }

    // RFCOMM is a byte stream. Drain oversized lines through LF so their tails
    // can never become valid commands, and drop partial frames at disconnect.
    fun receive(input: InputStream, onFrame: (Frame) -> Unit) {
        val source = input.buffered()
        val bytes = ByteArray(LIMIT)
        var length = 0
        while (true) {
            when (val byte = source.read()) {
                -1 -> return
                10 -> {
                    if (length < LIMIT) {
                        val match = format.matchEntire(String(bytes, 0, length, Charsets.UTF_8))
                        if (match != null) {
                            onFrame(Frame(Kind.valueOf(match.groupValues[1]), match.groupValues[2]))
                        }
                    }
                    length = 0
                }
                else -> if (length < LIMIT) bytes[length++] = byte.toByte()
            }
        }
    }
}

/** Create one instance per connection. A stale or repeated ACK cannot confirm a new request. */
internal class ProbeExchange(
    private val out: OutputStream,
    private val log: (String) -> Unit
) {
    private val pending = linkedSetOf<String>()

    @Synchronized
    fun ping() {
        val id = "android-${UUID.randomUUID()}"
        if (pending.size == 32) pending.remove(pending.first())
        pending.add(id)
        send(Frame(Kind.PING, id))
    }

    @Synchronized
    fun receive(frame: Frame, evidence: String) {
        when (frame.kind) {
            Kind.PING -> {
                log("RX PING ${frame.id} · $evidence")
                send(Frame(Kind.ACK, frame.id))
            }
            Kind.ACK -> {
                val result = if (pending.remove(frame.id)) "往返成功" else "未匹配或重复"
                log("RX ACK ${frame.id} · $result · $evidence")
            }
        }
    }

    private fun send(frame: Frame) {
        ProbeWire.write(out, frame)
        log("TX ${frame.kind} ${frame.id}")
    }
}
