package com.sharebox.transfer

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Looper
import androidx.core.content.ContextCompat

/** Real Android Wi-Fi Direct peer discovery/group control. Transfer still uses the app's TCP protocol. */
class WifiDirectController(
    private val context: Context,
    private val onPeers: (List<WifiP2pDevice>) -> Unit,
    private val onConnection: (WifiP2pInfo?) -> Unit,
    private val onStatus: (String) -> Unit
) {
    private val manager = context.getSystemService(Context.WIFI_P2P_SERVICE) as WifiP2pManager
    private val channel = manager.initialize(context, Looper.getMainLooper()) {
        onStatus("ارتباط Wi-Fi Direct با سیستم قطع شد؛ دوباره جست‌وجو کن.")
    }
    private var registered = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION -> {
                    val enabled = intent.getIntExtra(WifiP2pManager.EXTRA_WIFI_STATE, -1) == WifiP2pManager.WIFI_P2P_STATE_ENABLED
                    onStatus(if (enabled) "Wi-Fi Direct روشن است." else "Wi-Fi Direct خاموش است؛ آن را در تنظیمات گوشی روشن کن.")
                }
                WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION -> refreshPeers()
                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> manager.requestConnectionInfo(channel) { info -> onConnection(info) }
            }
        }
    }

    fun register() {
        if (registered) return
        val filter = IntentFilter().apply {
            addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION)
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        registered = true
    }

    fun unregister() {
        if (!registered) return
        try { context.unregisterReceiver(receiver) } catch (_: Exception) {}
        registered = false
    }

    fun discover() {
        if (!hasPermission()) {
            onStatus("برای Wi-Fi Direct باید مجوز دستگاه‌های نزدیک را تأیید کنی.")
            return
        }
        manager.discoverPeers(channel, object : WifiP2pManager.ActionListener {
            override fun onSuccess() { onStatus("جست‌وجوی دستگاه‌های Wi-Fi Direct شروع شد…") }
            override fun onFailure(reason: Int) { onStatus("شروع جست‌وجو ناموفق بود (کد $reason). Wi-Fi و مجوزها را بررسی کن.") }
        })
    }

    fun refreshPeers() {
        if (!hasPermission()) return
        manager.requestPeers(channel) { list -> onPeers(list.deviceList.toList()) }
    }

    fun connect(device: WifiP2pDevice) {
        if (!hasPermission()) {
            onStatus("مجوز دستگاه‌های نزدیک لازم است.")
            return
        }
        val config = WifiP2pConfig().apply { deviceAddress = device.deviceAddress }
        manager.connect(channel, config, object : WifiP2pManager.ActionListener {
            override fun onSuccess() { onStatus("درخواست اتصال به ${device.deviceName} ارسال شد؛ تأیید گوشی مقابل را انجام بده.") }
            override fun onFailure(reason: Int) { onStatus("اتصال Wi-Fi Direct ناموفق بود (کد $reason).") }
        })
    }

    /** Receiver creates the group so the receiver can advertise a stable group-owner address. */
    fun createReceiverGroup() {
        if (!hasPermission()) {
            onStatus("برای ساخت شبکه Wi-Fi Direct، مجوز دستگاه‌های نزدیک لازم است.")
            return
        }
        manager.createGroup(channel, object : WifiP2pManager.ActionListener {
            override fun onSuccess() { onStatus("شبکه مستقیم ShareBox ساخته شد؛ گوشی فرستنده می‌تواند جست‌وجو کند.") }
            override fun onFailure(reason: Int) { onStatus("ساخت شبکه Wi-Fi Direct ناموفق بود (کد $reason).") }
        })
    }

    fun removeGroup() {
        if (!hasPermission()) return
        manager.removeGroup(channel, object : WifiP2pManager.ActionListener {
            override fun onSuccess() { onConnection(null); onStatus("شبکه Wi-Fi Direct بسته شد.") }
            override fun onFailure(reason: Int) { onStatus("بستن شبکه ناموفق بود (کد $reason).") }
        })
    }

    private fun hasPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= 33) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.NEARBY_WIFI_DEVICES) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        }
    }
}
