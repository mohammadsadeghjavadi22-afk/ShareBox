package com.sharebox.transfer

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {
    private lateinit var manager: WifiP2pManager
    private lateinit var channel: WifiP2pManager.Channel
    private val worker = Executors.newCachedThreadPool()
    private val peerList = mutableStateListOf<WifiP2pDevice>()
    private var status by mutableStateOf("برای پیدا کردن دستگاه‌ها، جست‌وجو را بزنید.")
    private var connected by mutableStateOf(false)
    private var connectionInfo: WifiP2pInfo? = null
    private var serverStarted = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION -> {
                    if (hasWifiPermission()) {
                        manager.requestPeers(channel) { list ->
                            peerList.clear()
                            peerList.addAll(list.deviceList)
                            if (peerList.isEmpty()) status = "دستگاهی پیدا نشد؛ هر دو گوشی را در صفحه ShareBox نگه دارید."
                        }
                    }
                }
                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> {
                    if (hasWifiPermission()) {
                        manager.requestConnectionInfo(channel) { info ->
                            connectionInfo = info
                            connected = info.groupFormed
                            if (info.groupFormed) {
                                status = if (info.isGroupOwner) "متصل شدیم؛ آماده دریافت فایل." else "متصل شدیم؛ آماده ارسال فایل."
                                if (info.isGroupOwner && !serverStarted) {
                                    serverStarted = true
                                    startFileServer()
                                }
                            } else {
                                connected = false
                                serverStarted = false
                                status = "اتصال برقرار نیست."
                            }
                        }
                    }
                }
                WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION -> {
                    val enabled = intent.getIntExtra(WifiP2pManager.EXTRA_WIFI_STATE, -1) == WifiP2pManager.WIFI_P2P_STATE_ENABLED
                    if (!enabled) status = "وای‌فای گوشی را روشن کنید."
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        manager = getSystemService(Context.WIFI_P2P_SERVICE) as WifiP2pManager
        channel = manager.initialize(this, mainLooper, null)
        requestNeededPermissions()
        val filter = IntentFilter().apply {
            addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
        }
        ContextCompat.registerReceiver(this, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)

        setContent {
            ShareBoxScreen(
                peers = peerList.toList(),
                status = status,
                connected = connected,
                onDiscover = ::discoverPeers,
                onConnect = ::connectToPeer,
                onSend = ::sendSelectedFile
            )
        }
    }

    private fun hasWifiPermission(): Boolean {
        val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION
        return ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestNeededPermissions() {
        val permissions = if (Build.VERSION.SDK_INT >= 33) {
            arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        val missing = permissions.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) ActivityCompat.requestPermissions(this, missing.toTypedArray(), 100)
    }

    private fun discoverPeers() {
        if (!hasWifiPermission()) {
            requestNeededPermissions()
            status = "برای جست‌وجو، مجوز دستگاه‌های نزدیک را فعال کنید."
            return
        }
        status = "در حال جست‌وجوی دستگاه‌های نزدیک..."
        manager.discoverPeers(channel, object : WifiP2pManager.ActionListener {
            override fun onSuccess() { status = "جست‌وجو شروع شد؛ دستگاه مقصد را انتخاب کنید." }
            override fun onFailure(reason: Int) { status = "شروع جست‌وجو ناموفق بود (کد $reason)." }
        })
    }

    private fun connectToPeer(device: WifiP2pDevice) {
        if (!hasWifiPermission()) { requestNeededPermissions(); return }
        status = "در حال اتصال به ${device.deviceName}..."
        val config = WifiP2pConfig().apply { deviceAddress = device.deviceAddress }
        manager.connect(channel, config, object : WifiP2pManager.ActionListener {
            override fun onSuccess() { status = "درخواست اتصال ارسال شد؛ تأیید احتمالی سیستم را انجام دهید." }
            override fun onFailure(reason: Int) { status = "اتصال ناموفق بود (کد $reason)." }
        })
    }

    private fun sendSelectedFile(uri: Uri) {
        val info = connectionInfo
        if (info == null || !info.groupFormed || info.isGroupOwner) {
            status = "برای ارسال، به دستگاهی متصل شوید که ShareBox آن آماده دریافت است."
            return
        }
        worker.execute {
            try {
                val name = queryName(uri)
                val temp = File(cacheDir, "outgoing_sharebox.tmp")
                contentResolver.openInputStream(uri).use { input ->
                    requireNotNull(input) { "امکان خواندن فایل وجود ندارد." }
                    FileOutputStream(temp).use { output -> input.copyTo(output) }
                }
                Socket().use { socket ->
                    socket.connect(InetSocketAddress(info.groupOwnerAddress.hostAddress, PORT), 10000)
                    DataOutputStream(socket.getOutputStream()).use { out ->
                        out.writeUTF(name)
                        out.writeLong(temp.length())
                        temp.inputStream().use { it.copyTo(out) }
                        out.flush()
                    }
                }
                runOnUiThread { status = "فایل «$name» ارسال شد." }
                temp.delete()
            } catch (e: Exception) {
                runOnUiThread { status = "ارسال انجام نشد: ${e.localizedMessage ?: "خطای نامشخص"}" }
            }
        }
    }

    private fun queryName(uri: Uri): String {
        var name = "sharebox_file"
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) name = it.getString(0) ?: name
        }
        return name.replace(Regex("[\\\\/:*?\"<>|]"), "_")
    }

    private fun startFileServer() {
        worker.execute {
            try {
                ServerSocket(PORT).use { server ->
                    while (!server.isClosed) {
                        server.accept().use { socket ->
                            receiveFile(socket)
                        }
                    }
                }
            } catch (e: Exception) {
                runOnUiThread { status = "سرویس دریافت متوقف شد: ${e.localizedMessage}" }
            }
        }
    }

    private fun receiveFile(socket: Socket) {
        val input = DataInputStream(socket.getInputStream())
        val rawName = input.readUTF()
        val safeName = rawName.substringAfterLast('/').replace(Regex("[\\\\/:*?\"<>|]"), "_")
        val size = input.readLong()
        if (size < 0 || size > 2L * 1024 * 1024 * 1024) throw IllegalArgumentException("اندازه فایل معتبر نیست.")
        val folder = File(getExternalFilesDir(null), "Received").apply { mkdirs() }
        var outputFile = File(folder, safeName)
        var suffix = 1
        while (outputFile.exists()) {
            outputFile = File(folder, "${outputFile.nameWithoutExtension}_$suffix.${outputFile.extension}")
            suffix++
        }
        FileOutputStream(outputFile).use { output ->
            val buffer = ByteArray(64 * 1024)
            var remaining = size
            while (remaining > 0) {
                val count = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                if (count < 0) throw IllegalStateException("انتقال فایل ناقص بود.")
                output.write(buffer, 0, count)
                remaining -= count
            }
        }
        runOnUiThread { status = "فایل دریافت شد: ${outputFile.name} (پوشه Received برنامه)" }
    }

    override fun onDestroy() {
        super.onDestroy()
        unregisterReceiver(receiver)
        worker.shutdownNow()
    }

    companion object { private const val PORT = 8988 }
}

@Composable
private fun ShareBoxScreen(
    peers: List<WifiP2pDevice>,
    status: String,
    connected: Boolean,
    onDiscover: () -> Unit,
    onConnect: (WifiP2pDevice) -> Unit,
    onSend: (Uri) -> Unit
) {
    val navy = Color(0xFF0B1020)
    val blue = Color(0xFF2864E8)
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onSend(uri)
    }

    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Color(0xFF69A7FF),
            secondary = Color(0xFF8C7BFF),
            background = navy,
            surface = Color(0xFF151E33)
        )
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = navy) {
            Column(
                modifier = Modifier.fillMaxSize().padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Spacer(Modifier.height(24.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Wifi, null, tint = Color(0xFF71C7FF), modifier = Modifier.size(34.dp))
                    Spacer(Modifier.width(10.dp))
                    Text("ShareBox", fontSize = 30.sp, color = Color.White)
                }
                Text("انتقال سریع فایل بین دستگاه‌ها", color = Color(0xFF9EAFCE), fontSize = 14.sp)
                Spacer(Modifier.height(28.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ActionCard("ارسال فایل", Icons.Default.Send, blue, Modifier.weight(1f)) {
                        if (connected) picker.launch(arrayOf("*/*"))
                    }
                    ActionCard("دریافت فایل", Icons.Default.Download, Color(0xFF6047C8), Modifier.weight(1f)) {
                        onDiscover()
                    }
                }
                Spacer(Modifier.height(20.dp))
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF17233B)),
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Text("وضعیت اتصال", color = Color.White, style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(8.dp))
                        Text(status, color = Color(0xFFB8C7E2))
                        Spacer(Modifier.height(12.dp))
                        Button(onClick = onDiscover, modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Default.Wifi, null)
                            Spacer(Modifier.width(8.dp))
                            Text("جست‌وجوی دستگاه‌های نزدیک")
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
                Text("دستگاه‌های پیدا شده", color = Color.White, style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.align(Alignment.Start))
                Spacer(Modifier.height(8.dp))
                if (peers.isEmpty()) {
                    Text("هنوز دستگاهی پیدا نشده است.", color = Color(0xFF8797B5), modifier = Modifier.padding(16.dp))
                } else {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(peers, key = { it.deviceAddress }) { device ->
                            Card(
                                modifier = Modifier.fillMaxWidth().clickable { onConnect(device) },
                                colors = CardDefaults.cardColors(containerColor = Color(0xFF1B2944))
                            ) {
                                Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.Wifi, null, tint = Color(0xFF71C7FF))
                                    Spacer(Modifier.width(10.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(device.deviceName.ifBlank { "دستگاه اندرویدی" }, color = Color.White)
                                        Text(device.statusLabel(), color = Color(0xFF9EAFCE), style = MaterialTheme.typography.bodySmall)
                                    }
                                    Text("اتصال", color = Color(0xFF82B4FF))
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.weight(1f))
                Text("ShareBox • نسخه 1.0", color = Color(0xFF667895), fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun ActionCard(
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    tint: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Card(
        modifier = modifier.height(112.dp).clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = tint),
        shape = RoundedCornerShape(20.dp)
    ) {
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Icon(icon, null, tint = Color.White, modifier = Modifier.size(30.dp))
            Spacer(Modifier.height(8.dp))
            Text(title, color = Color.White)
        }
    }
}

private fun WifiP2pDevice.statusLabel(): String = when (status) {
    WifiP2pDevice.AVAILABLE -> "آماده اتصال"
    WifiP2pDevice.INVITED -> "در انتظار پذیرش"
    WifiP2pDevice.CONNECTED -> "متصل"
    WifiP2pDevice.FAILED -> "ناموفق"
    WifiP2pDevice.UNAVAILABLE -> "در دسترس نیست"
    else -> "وضعیت نامشخص"
}
