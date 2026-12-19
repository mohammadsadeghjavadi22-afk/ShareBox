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
import android.location.LocationManager
import android.os.Build
import android.os.Looper
import android.os.Handler
import androidx.core.content.ContextCompat

/** Real Android Wi-Fi Direct peer discovery/group control. Transfer still uses the app's TCP protocol. */
class WifiDirectController(
    private val context: Context,
    private val onPeers: (List<WifiP2pDevice>) -> Unit,
    private val onConnection: (WifiP2pInfo?) -> Unit,
    private val onStatus: (String) -> Unit,
    private val onLocalDeviceAddress: (String) -> Unit = {}
) {
    private val manager = context.getSystemService(Context.WIFI_P2P_SERVICE) as WifiP2pManager
    private val channel = manager.initialize(context, Looper.getMainLooper()) {
        onStatus("ارتباط Wi-Fi Direct با سیستم قطع شد؛ دوباره جست‌وجو کن.")
    }
    private var registered = false
    private val mainHandler = Handler(Looper.getMainLooper())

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
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        registered = true
    }

    fun unregister() {
        if (!registered) return
        try { context.unregisterReceiver(receiver) } catch (_: Exception) {}
        registered = false
    }

    fun discover() {
        if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT)) {
            onStatus("این گوشی از Wi-Fi Direct پشتیبانی نمی‌کند؛ هر دو گوشی باید Wi-Fi Direct داشته باشند.")
            return
        }
        if (!hasPermission()) {
            onStatus("مجوز دستگاه‌های نزدیک برای جست‌وجوی گوشی‌ها لازم است.")
            return
        }
        if (Build.VERSION.SDK_INT <= 32) {
            val location = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            if (!location.isLocationEnabled) {
                onStatus("برای پیدا کردن گوشی‌ها در این نسخه اندروید، موقعیت مکانی گوشی را روشن کن.")
                return
            }
        }
        // Do not tear down the current P2P group on every search. Removing a group
        // before each discovery adds latency and can interrupt an in-progress session.
        startPeerDiscovery()
    }

    private fun startPeerDiscovery() {
        manager.discoverPeers(channel, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                onStatus("جست‌وجوی مستقیم گوشی‌های نزدیک شروع شد؛ لازم نیست به یک مودم مشترک وصل باشید.")
                refreshPeers()
            }
            override fun onFailure(reason: Int) {
                val detail = when (reason) {
                    WifiP2pManager.BUSY -> "سیستم Wi-Fi مشغول است؛ اتصال قبلی را ببند و دوباره جست‌وجو کن."
                    WifiP2pManager.ERROR -> "خطای داخلی Wi-Fi Direct رخ داد."
                    WifiP2pManager.P2P_UNSUPPORTED -> "این گوشی از Wi-Fi Direct پشتیبانی نمی‌کند."
                    else -> "کد خطا: $reason"
                }
                onStatus("جست‌وجوی گوشی ناموفق بود. $detail")
            }
        })
    }

    fun refreshPeers() {
        if (!hasPermission()) return
        manager.requestPeers(channel) { list ->
            val peers = list.deviceList.toList()
            onPeers(peers)
            if (peers.isNotEmpty()) onStatus("${peers.size} گوشی نزدیک پیدا شد.")
        }
    }

    fun connect(device: WifiP2pDevice) {
        if (!hasPermission()) {
            onStatus("مجوز دستگاه‌های نزدیک لازم است.")
            return
        }
        // The receiver creates the group; prefer the remote peer as group owner.
        val config = WifiP2pConfig().apply {
            deviceAddress = device.deviceAddress
            groupOwnerIntent = 0
        }
        manager.connect(channel, config, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                onStatus("درخواست اتصال به ${device.deviceName} ارسال شد؛ در حال مذاکره با گوشی مقصد...")
                // Some Android builds do not deliver the connection broadcast promptly.
                // Ask for the current state as soon as the connect request is accepted.
                manager.requestConnectionInfo(channel) { info -> onConnection(info) }
            }
            override fun onFailure(reason: Int) {
                val message = when (reason) {
                    WifiP2pManager.BUSY -> "Wi-Fi Direct مشغول است؛ یک بار دیگر اتصال را امتحان می‌کنیم..."
                    WifiP2pManager.ERROR -> "خطای داخلی Wi-Fi Direct؛ دوباره تلاش می‌کنیم..."
                    WifiP2pManager.P2P_UNSUPPORTED -> "این گوشی از Wi-Fi Direct پشتیبانی نمی‌کند."
                    else -> "اتصال Wi-Fi Direct ناموفق بود (کد $reason)."
                }
                onStatus(message)
                if (reason == WifiP2pManager.BUSY || reason == WifiP2pManager.ERROR) {
                    mainHandler.postDelayed({
                        try {
                            manager.connect(channel, config, object : WifiP2pManager.ActionListener {
                                override fun onSuccess() {
                                    onStatus("درخواست اتصال دوباره ارسال شد؛ در حال اتصال...")
                                    manager.requestConnectionInfo(channel) { info -> onConnection(info) }
                                }
                                override fun onFailure(retryReason: Int) {
                                    onStatus("اتصال خودکار انجام نشد (کد $retryReason). دوباره جست‌وجو کن.")
                                }
                            })
                        } catch (_: Exception) { onStatus("اتصال خودکار انجام نشد؛ دوباره جست‌وجو کن.") }
                    }, 900L)
                }
            }
        })
    }

    /** Reads this phone's current Wi-Fi Direct address so QR pairing can match the exact peer. */
    @Suppress("DEPRECATION")
    private fun refreshLocalDeviceAddress() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || !hasPermission()) return
        try {
            manager.requestDeviceInfo(channel) { deviceInfo ->
                val address = deviceInfo?.deviceAddress.orEmpty()
                if (address.isNotBlank() && address != "02:00:00:00:00:00") onLocalDeviceAddress(address)
            }
        } catch (_: Exception) { }
    }

    /** Receiver creates the group so the receiver can advertise a stable group-owner address. */
    fun createReceiverGroup() {
        if (!hasPermission()) {
            onStatus("برای ساخت شبکه Wi-Fi Direct، مجوز دستگاه‌های نزدیک لازم است.")
            return
        }
        // A previous failed session may have left a group behind. Remove it first,
        // then make this receiver the group owner for the new independent session.
        manager.removeGroup(channel, object : WifiP2pManager.ActionListener {
            override fun onSuccess() = createFreshReceiverGroup()
            override fun onFailure(reason: Int) = createFreshReceiverGroup()
        })
    }

    private fun createFreshReceiverGroup() {
        manager.createGroup(channel, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                refreshLocalDeviceAddress()
                onStatus("گوشی گیرنده میزبان اتصال مستقیم شد؛ در حال آماده‌سازی شناسه QR...")
            }
            override fun onFailure(reason: Int) { onStatus("ساخت اتصال مستقیم ناموفق بود (کد $reason). Wi-Fi را روشن کن و دوباره تلاش کن.") }
        })
    }

    fun removeGroup(onRemoved: () -> Unit = {}) {
        if (!hasPermission()) {
            onStatus("مجوز دستگاه‌های نزدیک برای بستن گروه Wi-Fi Direct لازم است.")
            onRemoved()
            return
        }
        manager.removeGroup(channel, object : WifiP2pManager.ActionListener {
            override fun onSuccess() { onConnection(null); onStatus("شبکه Wi-Fi Direct بسته شد."); onRemoved() }
            override fun onFailure(reason: Int) { onStatus("بستن شبکه ناموفق بود (کد $reason). تلاش برای ادامه مسیر..."); onRemoved() }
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
