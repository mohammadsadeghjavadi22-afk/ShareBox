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
import android.os.Handler
import android.os.Looper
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
    private var peerPollCount = 0
    private var directConnectTimeout: Runnable? = null
    private val peerPoll = object : Runnable {
        override fun run() {
            if (peerPollCount <= 0) return
            refreshPeers()
            peerPollCount--
            if (peerPollCount > 0) mainHandler.postDelayed(this, 1_200L)
        }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION -> {
                    val enabled = intent.getIntExtra(WifiP2pManager.EXTRA_WIFI_STATE, -1) == WifiP2pManager.WIFI_P2P_STATE_ENABLED
                    onStatus(if (enabled) "Wi-Fi Direct روشن است." else "Wi-Fi Direct خاموش است؛ آن را در تنظیمات گوشی روشن کن.")
                }
                WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION -> refreshPeers()
                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> manager.requestConnectionInfo(channel) { info ->
                    if (info?.groupFormed == true) {
                        directConnectTimeout?.let(mainHandler::removeCallbacks)
                        directConnectTimeout = null
                    }
                    onConnection(info)
                }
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

    private fun stopPeerPolling() {
        mainHandler.removeCallbacks(peerPoll)
        peerPollCount = 0
    }

    fun unregister() {
        stopPeerPolling()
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
        // Request the cached list immediately, then poll while Android's asynchronous
        // peer discovery is running (some OEMs omit PEERS_CHANGED broadcasts).
        refreshPeers()
        mainHandler.removeCallbacks(peerPoll)
        peerPollCount = 24
        mainHandler.postDelayed(peerPoll, 700L)
        startPeerDiscovery()
    }

    private fun startPeerDiscovery() {
        manager.discoverPeers(channel, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                onStatus("جست‌وجوی مستقیم گوشی‌های نزدیک شروع شد؛ لازم نیست به یک مودم مشترک وصل باشید.")
                refreshPeers()
            }
            override fun onFailure(reason: Int) {
                if (reason == WifiP2pManager.BUSY) {
                    // BUSY commonly means discovery is already active. Keep polling the
                    // peer cache instead of presenting it as a hard failure.
                    refreshPeers()
                    onStatus("جست‌وجوی Wi-Fi Direct از قبل فعال است؛ در حال به‌روزرسانی فهرست گوشی‌ها...")
                    return
                }
                val detail = when (reason) {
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
                .distinctBy { it.deviceAddress.lowercase() }
                .sortedBy { it.deviceName.lowercase() }
            onPeers(peers)
            if (peers.isNotEmpty()) onStatus("${peers.size} گوشی نزدیک پیدا شد.")
        }
    }

    fun connect(device: WifiP2pDevice) = connectAddress(device.deviceAddress, device.deviceName)

    /**
     * QR contains the receiver's Wi-Fi Direct device address. Connect to that exact
     * peer directly instead of requiring a second asynchronous discovery/list match.
     * If the platform masks the address, MainActivity falls back to peer discovery.
     */
    fun connectAddress(address: String, displayName: String, fallbackToDiscovery: (() -> Unit)? = null) {
        stopPeerPolling()
        if (!hasPermission()) {
            onStatus("مجوز دستگاه‌های نزدیک لازم است.")
            fallbackToDiscovery?.invoke()
            return
        }
        if (address.isBlank() || address == "02:00:00:00:00:00") {
            onStatus("آدرس مستقیم Wi-Fi Direct در دسترس نیست؛ در حال جست‌وجوی گوشی...")
            fallbackToDiscovery?.invoke()
            return
        }
        directConnectTimeout?.let(mainHandler::removeCallbacks)
        val config = WifiP2pConfig().apply {
            deviceAddress = address
            groupOwnerIntent = 0
        }
        manager.connect(channel, config, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                onStatus("درخواست اتصال QR به ${displayName.ifBlank { "گوشی مقصد" }} ارسال شد؛ در حال مذاکره...")
                manager.requestConnectionInfo(channel) { info ->
                    if (info?.groupFormed == true) {
                        directConnectTimeout?.let(mainHandler::removeCallbacks)
                        directConnectTimeout = null
                    }
                    onConnection(info)
                }
                // A successful connect() callback only means the request was queued.
                // If Android/OEM firmware never completes group negotiation, release
                // the QR flow and fall back to normal peer discovery instead of hanging.
                val timeout = Runnable {
                    manager.requestConnectionInfo(channel) { info ->
                        if (info?.groupFormed != true) {
                            onStatus("اتصال مستقیم QR کامل نشد؛ در حال جست‌وجوی گوشی گیرنده...")
                            fallbackToDiscovery?.invoke()
                        }
                        directConnectTimeout = null
                    }
                }
                directConnectTimeout = timeout
                mainHandler.postDelayed(timeout, 18_000L)
            }
            override fun onFailure(reason: Int) {
                directConnectTimeout?.let(mainHandler::removeCallbacks)
                directConnectTimeout = null
                onStatus("اتصال مستقیم QR ناموفق بود (کد $reason)؛ فهرست گوشی‌های نزدیک بررسی می‌شود.")
                fallbackToDiscovery?.invoke()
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
