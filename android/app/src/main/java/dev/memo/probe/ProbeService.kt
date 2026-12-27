package dev.memo.probe

import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.PowerManager
import android.os.SystemClock
import java.io.FileDescriptor
import java.io.IOException
import java.io.PrintWriter
import java.util.concurrent.Executors

/** User-started, manually stoppable diagnostic baseline. No boot receiver or automatic process restart. */
class ProbeService : Service() {
    companion object {
        const val CONNECT = "dev.memo.probe.CONNECT"
        const val SEND = "dev.memo.probe.SEND"
        const val ADDRESS = "address"
        private const val CHANNEL = "probe"
        private const val NOTIFICATION = 1
    }

    private var session: Session? = null
    private val writer = Executors.newSingleThreadExecutor()

    override fun onBind(intent: Intent?) = null

    // Some OEMs suppress logcat entries. Expose only this process's bounded,
    // synthetic test trace via the Android service diagnostics interface.
    override fun dump(fd: FileDescriptor, writer: PrintWriter, args: Array<out String>?) {
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE == 0) return
        writer.println("MemoProbe: active=${ProbeJournal.active} connected=${ProbeJournal.connected}")
        writer.println(ProbeJournal.lines)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!bluetoothAllowed()) {
            ProbeJournal.event("请先授权附近设备")
            stopSelf()
            return START_NOT_STICKY
        }
        when (intent?.action) {
            CONNECT -> {
                val address = intent.getStringExtra(ADDRESS)
                if (address == null || session != null) return START_NOT_STICKY
                try {
                    val notifications = getSystemService(NotificationManager::class.java)
                    notifications.createNotificationChannel(
                        NotificationChannel(CHANNEL, "蓝牙验证", NotificationManager.IMPORTANCE_LOW)
                    )
                    startForeground(
                        NOTIFICATION, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                    )
                    ProbeJournal.state("启动连接")
                    session = Session(address).also { it.start() }
                } catch (e: RuntimeException) {
                    ProbeJournal.event("服务启动失败 · ${e.javaClass.simpleName}")
                    stopSelf()
                }
            }
            SEND -> {
                val current = session
                if (current != null) writer.execute { current.ping() } else stopSelf()
            }
            else -> stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, ProbeService::class.java).setAction("stop"), PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("Memo 蓝牙验证运行中")
            .setContentText("点击查看连接和收发记录，测试结束后请停止。")
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "停止", stop).build())
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        session?.cancel()
        session = null
        writer.shutdownNow()
        stopForeground(STOP_FOREGROUND_REMOVE)
        ProbeJournal.state("已停止", running = false)
        super.onDestroy()
    }

    // Both Bluetooth permissions are checked before launch. Revocation while running
    // is handled separately from recoverable I/O failures in the worker.
    @SuppressLint("MissingPermission")
    private inner class Session(private val address: String) : Thread("Memo-RFCOMM") {
        @Volatile private var cancelled = false
        @Volatile private var channel: BluetoothSocket? = null
        @Volatile private var exchange: ProbeExchange? = null

        fun cancel() {
            cancelled = true
            interrupt()
            channel?.let { closeSocket(it) } // Unblock connect() or read().
        }

        private fun closeSocket(socket: BluetoothSocket) {
            try {
                socket.close()
            } catch (_: IOException) {
                ProbeJournal.event("关闭连接时发生 I/O 异常")
            }
        }

        private fun status(text: String, ready: Boolean = false) {
            mainExecutor.execute {
                if (!cancelled) ProbeJournal.state(text, ready = ready)
            }
        }

        override fun run() {
            try {
                connectLoop()
            } catch (_: InterruptedException) {
                // The operator stopped the test during backoff.
            } catch (_: SecurityException) {
                ProbeJournal.event("蓝牙权限已撤销，已结束验证")
            } catch (e: RuntimeException) {
                ProbeJournal.event("蓝牙不可用 · ${e.javaClass.simpleName}")
            } finally {
                mainExecutor.execute { if (!cancelled) stopSelf() }
            }
        }

        // A companion association identifies the user's choice. It does not
        // guarantee a Bluetooth bond. Wait for both OS confirmation dialogs
        // to finish before opening the RFCOMM socket.
        private fun awaitBond(device: BluetoothDevice): Boolean {
            if (device.bondState == BluetoothDevice.BOND_BONDED) return true
            status("请在电脑和手机核对系统配对码")
            if (device.bondState == BluetoothDevice.BOND_NONE && !device.createBond()
                && device.bondState == BluetoothDevice.BOND_NONE) {
                ProbeJournal.event("系统未能启动配对，请确认电脑可被发现")
                return false
            }
            val start = SystemClock.elapsedRealtime()
            while (!cancelled && SystemClock.elapsedRealtime() - start < 60_000) {
                when (device.bondState) {
                    BluetoothDevice.BOND_BONDED -> {
                        ProbeJournal.event("系统配对已完成")
                        return true
                    }
                    BluetoothDevice.BOND_NONE -> if (SystemClock.elapsedRealtime() - start > 3_000) {
                        ProbeJournal.event("系统配对未完成，请核对电脑名称和配对请求")
                        return false
                    }
                }
                sleep(250)
            }
            if (!cancelled) ProbeJournal.event("等待系统配对超时")
            return false
        }

        private fun connectLoop() {
            val adapter = getSystemService(BluetoothManager::class.java).adapter ?: return
            val device = adapter.getRemoteDevice(address.uppercase(java.util.Locale.ROOT))
            if (!adapter.isEnabled || cancelled) return
            adapter.cancelDiscovery()
            if (!awaitBond(device)) return
            var delay = 2L
            var waitingForBluetooth = false
            while (!cancelled) {
                if (!adapter.isEnabled) {
                    if (!waitingForBluetooth) status("蓝牙已关闭，等待开启")
                    waitingForBluetooth = true
                    sleep(2000)
                    continue
                }
                if (waitingForBluetooth) {
                    // Some vendors restore the list of bonded devices asynchronously.
                    sleep(2_000)
                    if (!adapter.isEnabled) continue
                    waitingForBluetooth = false
                }
                if (device.bondState != BluetoothDevice.BOND_BONDED) {
                    ProbeJournal.event("系统配对不可用，请重新选择电脑")
                    return
                }
                try {
                    adapter.cancelDiscovery()
                    status("已配对，正在连接电脑端服务")
                    val socket = device.createRfcommSocketToServiceRecord(ProbeWire.serviceId)
                    channel = socket
                    if (cancelled) return
                    socket.connect()
                    delay = 2L
                    val conversation = ProbeExchange(socket.outputStream, ProbeJournal::event)
                    exchange = conversation
                    status("已连接 · 可双向收发", ready = true)
                    conversation.ping()
                    ProbeWire.receive(socket.inputStream) { frame ->
                        conversation.receive(frame, screenState())
                    }
                } catch (_: IOException) {
                    if (!cancelled) ProbeJournal.event("连接中断或未建立，请检查电脑端监听")
                } finally {
                    exchange = null
                    channel?.let { closeSocket(it) }
                    channel = null
                }
                if (!cancelled) {
                    status("已断开，${delay} 秒后重试")
                    sleep(delay * 1000)
                    delay = minOf(30L, delay * 2)
                }
            }
        }

        fun ping() {
            val conversation = exchange ?: return
            val socket = channel ?: return
            if (cancelled || exchange !== conversation) return
            try {
                conversation.ping()
            } catch (_: IOException) {
                ProbeJournal.event("发送失败，将重连")
                closeSocket(socket)
            }
        }

        private fun screenState(): String {
            val screen = getSystemService(PowerManager::class.java).isInteractive
            val locked = getSystemService(KeyguardManager::class.java).isKeyguardLocked
            return "visible=${ProbeJournal.visible} screen=$screen locked=$locked"
        }
    }
}
