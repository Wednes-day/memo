package dev.memo.probe

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothDeviceFilter
import android.companion.CompanionDeviceManager
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowInsets
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Locale

@Suppress("DEPRECATION") // Platform activity results also support the Android 12 companion picker.
class MainActivity : Activity() {
    private val adapter get() = getSystemService(BluetoothManager::class.java)?.adapter
    private lateinit var status: TextView
    private lateinit var history: TextView
    private lateinit var paired: Button
    private lateinit var search: Button
    private lateinit var send: Button
    private lateinit var stop: Button
    private var selected: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val inset = (resources.displayMetrics.density * 16).toInt()
        val scroll = ScrollView(this).apply {
            addView(layout)
            setOnApplyWindowInsetsListener { view, insets ->
                val edges = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(inset + edges.left, inset + edges.top, inset + edges.right, inset + edges.bottom)
                WindowInsets.CONSUMED
            }
        }
        fun label(value: String, size: Float = 15f) = TextView(this).apply {
            text = value
            textSize = size
            setPadding(0, inset / 2, 0, inset / 2)
            layout.addView(this)
        }
        fun button(value: String, action: () -> Unit) = Button(this).apply {
            text = value
            setOnClickListener { action() }
            layout.addView(this)
        }
        label("Memo · 蓝牙验证", 22f)
        label("请先启动电脑端监听。首次连接时核对两端配对码，并在电脑控制台确认。")
        status = label("", 18f)
        button("授权附近设备与通知") { requestAccess() }
        paired = button("选择已配对的电脑") { withBluetooth { pickBonded(it) } }
        search = button("搜索附近电脑") { withBluetooth { discover() } }
        send = button("发送 PING") {
            startService(Intent(this, ProbeService::class.java).setAction(ProbeService.SEND))
        }
        val service = Intent(this, ProbeService::class.java)
        stop = button("停止验证") { stopService(service) }
        label("后台验证时请返回桌面或锁屏，在电脑发送 PING。日志仅保留本次进程最近 80 条。")
        history = label("", 13f)
        setContentView(scroll)
    }

    override fun onStart() {
        super.onStart()
        ProbeJournal.visible = true
        ProbeJournal.render = ::render
        render()
    }

    override fun onStop() {
        ProbeJournal.visible = false
        ProbeJournal.render = null
        super.onStop()
    }

    private fun render() {
        status.text = if (bluetoothAllowed()) ProbeJournal.status else "请授权附近设备"
        send.isEnabled = ProbeJournal.connected
        stop.isEnabled = ProbeJournal.active
        paired.isEnabled = !ProbeJournal.active
        search.isEnabled = !ProbeJournal.active
        history.text = ProbeJournal.lines
    }

    private fun requestAccess() {
        val permissions = mutableListOf(
            Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN
        )
        if (Build.VERSION.SDK_INT >= 33) permissions.add(Manifest.permission.POST_NOTIFICATIONS)
        val missing = permissions.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) ProbeJournal.event("权限已授予")
        else requestPermissions(missing.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        ProbeJournal.event(if (bluetoothAllowed()) "可选择电脑" else "请在应用权限中允许附近设备")
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) ProbeJournal.event("通知未开启，测试结束后请在此页停止服务")
    }

    @SuppressLint("MissingPermission")
    private fun withBluetooth(action: (BluetoothAdapter) -> Unit) {
        if (!bluetoothAllowed()) {
            requestAccess()
            return
        }
        try {
            val radio = adapter
            when {
                radio == null -> ProbeJournal.event("此设备不支持蓝牙")
                !radio.isEnabled -> startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
                else -> action(radio)
            }
        } catch (e: RuntimeException) {
            ProbeJournal.event("无法启动蓝牙操作 · ${e.javaClass.simpleName}")
        }
    }

    @SuppressLint("MissingPermission")
    private fun pickBonded(radio: BluetoothAdapter) {
        val devices = radio.bondedDevices.filterNot { it.type == BluetoothDevice.DEVICE_TYPE_LE }
        if (devices.isEmpty()) {
            ProbeJournal.event("没有已配对的经典蓝牙设备，请搜索附近电脑")
            return
        }
        val labels = devices.map { "${it.name ?: "未命名"} · ${it.address.takeLast(5)}" }.toTypedArray()
        AlertDialog.Builder(this).setTitle("选择 Windows 电脑")
            .setItems(labels) { _, index -> connect(devices[index].address) }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun discover() {
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_COMPANION_DEVICE_SETUP)) {
            ProbeJournal.event("此设备不支持系统搜索，请先在蓝牙设置中配对")
            return
        }
        selected = null
        val request = AssociationRequest.Builder()
            .addDeviceFilter(BluetoothDeviceFilter.Builder().build())
            .build()
        val callback = object : CompanionDeviceManager.Callback() {
            @Suppress("OVERRIDE_DEPRECATION")
            override fun onDeviceFound(chooserLauncher: IntentSender) = launch(chooserLauncher)
            override fun onAssociationPending(intentSender: IntentSender) = launch(intentSender)
            override fun onAssociationCreated(associationInfo: AssociationInfo) {
                if (Build.VERSION.SDK_INT >= 33) selected = associationInfo.deviceMacAddress?.toString()
            }
            override fun onFailure(error: CharSequence?) {
                ProbeJournal.event("搜索失败，请确认电脑可被发现、手机已开启定位服务")
            }
            private fun launch(sender: IntentSender) {
                if (isFinishing || isDestroyed) return
                try {
                    startIntentSenderForResult(sender, 2, null, 0, 0, 0)
                } catch (_: IntentSender.SendIntentException) {
                    ProbeJournal.event("无法打开系统选择器，请使用已配对列表")
                }
            }
        }
        val manager = getSystemService(CompanionDeviceManager::class.java)
        if (Build.VERSION.SDK_INT >= 33) manager.associate(request, mainExecutor, callback)
        else manager.associate(request, callback, null)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 2) return
        if (resultCode != RESULT_OK) {
            ProbeJournal.event("未选择设备")
            return
        }
        val device = data?.getParcelableExtra<BluetoothDevice>(CompanionDeviceManager.EXTRA_DEVICE)
        val associationAddress = if (Build.VERSION.SDK_INT >= 33) {
            data?.getParcelableExtra(CompanionDeviceManager.EXTRA_ASSOCIATION, AssociationInfo::class.java)
                ?.deviceMacAddress?.toString()
        } else null
        val address = associationAddress ?: device?.address ?: selected
        if (address != null) connect(address)
        else ProbeJournal.event("系统未返回设备地址，请改用已配对列表")
    }

    private fun connect(address: String) {
        withBluetooth {
            val intent = Intent(this, ProbeService::class.java)
                .setAction(ProbeService.CONNECT)
                .putExtra(ProbeService.ADDRESS, address.uppercase(Locale.ROOT))
            startForegroundService(intent)
        }
    }
}
