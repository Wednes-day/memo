package dev.memo.probe

import android.app.Activity
import android.companion.CompanionDeviceManager
import android.content.Intent
import android.os.Build

/** Debug-only repeatable tests against an association already selected by the user. */
class ProbeControlActivity : Activity() {
    override fun onResume() {
        super.onResume()
        try {
            if (intent.action == "dev.memo.probe.STOP") {
                val service = Intent(this, ProbeService::class.java)
                stopService(service)
                return
            }
            if (Build.VERSION.SDK_INT < 33 || !bluetoothAllowed()) {
                ProbeJournal.event("请使用应用内选择器，检查附近设备权限")
                return
            }
            val id = intent.getIntExtra("associationId", -1)
            val manager = getSystemService(CompanionDeviceManager::class.java)
            val address = manager.myAssociations.singleOrNull { it.id == id }?.deviceMacAddress
            if (address == null || ProbeJournal.active) {
                ProbeJournal.event("没有对应的已授权设备，或验证已在运行")
                return
            }
            startForegroundService(Intent(this, ProbeService::class.java)
                .setAction(ProbeService.CONNECT).putExtra(ProbeService.ADDRESS, address.toString()))
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
        } finally {
            finish()
        }
    }
}
