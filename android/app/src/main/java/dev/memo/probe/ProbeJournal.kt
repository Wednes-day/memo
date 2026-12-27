package dev.memo.probe

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.time.LocalTime
import java.time.format.DateTimeFormatter

internal fun Context.bluetoothAllowed() =
    checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED &&
        checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED

/** Small in-memory trace. Never pass device addresses, names or raw exceptions. */
internal object ProbeJournal {
    private val main = Handler(Looper.getMainLooper())
    private val timeFormat = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")
    private val history = ArrayDeque<String>()
    val lines get() = history.joinToString("\n")
    var render: (() -> Unit)? = null
    @Volatile var visible = false
    var status = "尚未连接"
        private set
    var connected = false
        private set
    var active = false
        private set

    fun state(text: String, running: Boolean = true, ready: Boolean = false) {
        status = text
        connected = ready
        active = running
        event(text)
        render?.invoke()
    }

    fun event(text: String) {
        val line = "${LocalTime.now().format(timeFormat)}  $text"
        Log.i("MemoProbe", line)
        main.post {
            if (history.size == 80) history.removeLast()
            history.addFirst(line)
            render?.invoke()
        }
    }
}
