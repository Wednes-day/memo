package dev.memo.probe

// Only protocol bytes go to stdout. Failed assertions go to stderr.
fun main() {
    val events = mutableListOf<String>()
    val session = ProbeExchange(System.out) { events.add(it) }
    val received = mutableListOf<ProbeWire.Frame>()
    session.ping()
    ProbeWire.receive(System.`in`) { frame ->
        received.add(frame)
        session.receive(frame, "local pipe")
    }
    check(received.size == 2)
    check(received.single { it.kind == ProbeWire.Kind.PING }.id.startsWith("win-"))
    val ackId = received.single { it.kind == ProbeWire.Kind.ACK }.id
    check("TX PING $ackId" in events && events.count { "往返成功" in it } == 1) {
        "Kotlin did not receive a matching ACK from C#"
    }
}
