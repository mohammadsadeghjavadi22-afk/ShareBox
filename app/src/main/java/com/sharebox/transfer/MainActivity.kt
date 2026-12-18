package com.sharebox.transfer

import android.content.ContentValues
import android.content.BroadcastReceiver
import android.app.PendingIntent
import android.content.pm.PackageInstaller
import android.widget.Toast
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pInfo
import android.Manifest
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.core.graphics.drawable.toBitmap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.rotate
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import kotlinx.coroutines.*
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.ZipFile
import java.io.InputStream
import java.io.OutputStream
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.CipherOutputStream
import javax.crypto.SecretKeyFactory
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import java.security.MessageDigest
import java.net.Inet4Address
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyFactory
import java.security.PublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.KeyAgreement
import java.util.Locale
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import android.graphics.Bitmap

private const val PORT = 45454
private const val INVITE_PORT = 45455
private const val INVITE_MAGIC = 0x53424931 // SBI1
private val Bg = Color(0xFF080711)
private val Panel = Color(0xFF171426)
private val Panel2 = Color(0xFF211B35)
private val Purple = Color(0xFF8B5CF6)
private val Blue = Color(0xFF28A5FF)
private val Muted = Color(0xFFAAA4BD)

class MainActivity : ComponentActivity() {
    private val incomingShareUris = mutableStateListOf<Uri>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = android.graphics.Color.rgb(8, 7, 17)
        window.navigationBarColor = android.graphics.Color.rgb(8, 7, 17)
        collectIncomingShare(intent)
        setContent { ShareBoxApp(this, incomingShareUris.toList()) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        collectIncomingShare(intent)
    }

    /** Accept files shared from Gallery, Files, Downloads and other Android apps. */
    private fun collectIncomingShare(intent: Intent?) {
        if (intent == null) return
        val found = linkedSetOf<Uri>()
        when (intent.action) {
            Intent.ACTION_SEND -> {
                val single = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri
                }
                if (single != null) found.add(single)
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val many: ArrayList<Uri>? = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                }
                many?.let { found.addAll(it) }
            }
        }
        intent.clipData?.let { clip ->
            for (index in 0 until clip.itemCount) clip.getItemAt(index).uri?.let { found.add(it) }
        }
        if (found.isNotEmpty()) {
            incomingShareUris.clear()
            incomingShareUris.addAll(found.take(100))
        }
    }
}

private data class PickedFile(val uri: Uri, val name: String, val size: Long)
private data class InstalledApp(val label: String, val packageName: String, val sourcePaths: List<String>)
private data class ReceivedFile(val uri: Uri, val name: String, val size: Long, val mime: String)
private data class PendingTransfer(val id: String, val name: String, val received: Long, val total: Long)
private data class NearbyDevice(val name: String, val host: String, val port: Int)
private const val NSD_SERVICE_TYPE = "_sharebox._tcp."

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ShareBoxApp(context: Context, incomingSharedUris: List<Uri>) {
    var showSplash by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) { delay(2400); showSplash = false }
    var tab by remember { mutableIntStateOf(0) }
    var files by remember { mutableStateOf(listOf<PickedFile>()) }
    var ip by remember { mutableStateOf(TransferRuntime.receiverIp.ifBlank { localIp(context).orEmpty() }) }
    var pin by remember { mutableStateOf("") }
    var receiverPin by remember { mutableStateOf(TransferRuntime.receiverPin.ifBlank { newPin().also { TransferRuntime.receiverPin = it } }) }
    var receiverOn by remember { mutableStateOf(TransferRuntime.serverSocket?.isClosed == false) }
    // Explicit session role: only the receiver creates the Wi-Fi Direct group.
    var receiverHostMode by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var transferredBytes by remember { mutableLongStateOf(0L) }
    var transferTotalBytes by remember { mutableLongStateOf(0L) }
    var completedReceivedNames by remember { mutableStateOf(emptyList<String>()) }
    var status by remember { mutableStateOf("برای شروع، ارسال یا دریافت را انتخاب کن.") }
    var server by remember { mutableStateOf(TransferRuntime.serverSocket) }
    var senderServer by remember { mutableStateOf<ServerSocket?>(null) }
    var senderQrIp by remember { mutableStateOf("") }
    var senderQrPin by remember { mutableStateOf("") }
    var senderDeviceName by remember { mutableStateOf(Build.MODEL.ifBlank { "گوشی فرستنده" }) }
    var selectedSenderName by remember { mutableStateOf("") }
    var senderWaiting by remember { mutableStateOf(false) }
    var senderServerStarted by remember { mutableStateOf(false) }
    var senderPreparationPending by remember { mutableStateOf(false) }
    var senderConnected by remember { mutableStateOf(false) }
    var receiverConnected by remember { mutableStateOf(false) }
    var pendingDirectPin by remember { mutableStateOf("") }
    var pendingDirectDevice by remember { mutableStateOf("") }
    var pendingDirectConnectRequested by remember { mutableStateOf(false) }
    var receiverTransferStarted by remember { mutableStateOf(false) }
    var pendingNearbyInvite by remember { mutableStateOf(false) }
    var invitationSender by remember { mutableStateOf("") }
    var invitationItems by remember { mutableStateOf(emptyList<Pair<String, Long>>()) }
    var invitationDecision by remember { mutableStateOf<CompletableDeferred<Boolean>?>(null) }
    var invitationServerSocket by remember { mutableStateOf<ServerSocket?>(null) }
    val activeSendSocket = TransferRuntime.activeSendSocket
    val activeReceiveSocket = TransferRuntime.activeReceiveSocket
    var history by remember { mutableStateOf(loadHistory(context)) }
    var apps by remember { mutableStateOf(emptyList<InstalledApp>()) }
    var appsLoading by remember { mutableStateOf(false) }
    val selectedApps = remember { mutableStateListOf<InstalledApp>() }
    val scope = rememberCoroutineScope()

    // Files shared into ShareBox from another app are queued on the Send screen.
    LaunchedEffect(incomingSharedUris) {
        if (incomingSharedUris.isNotEmpty()) {
            val sharedFiles = withContext(Dispatchers.IO) {
                incomingSharedUris.mapNotNull { uri ->
                    try {
                        PickedFile(uri, displayName(context, uri), fileSize(context, uri))
                    } catch (_: Exception) { null }
                }
            }
            if (sharedFiles.isNotEmpty()) {
                files = sharedFiles
                tab = 1
                status = "${sharedFiles.size} فایل از برنامه دیگر دریافت شد؛ آماده ارسال است."
            } else {
                status = "فایل اشتراک‌گذاری‌شده قابل خواندن نیست؛ دوباره از برنامه مبدأ انتخابش کن."
            }
        }
    }

    // Starts the authenticated TCP transfer server after Wi-Fi Direct forms a group.
    fun launchSenderServer(groupOwnerIp: String) {
        // QR can be shown before Wi-Fi Direct finishes negotiating. Bind the TCP
        // listener immediately on all interfaces; the P2P address is filled in later.
        if (groupOwnerIp.isNotBlank()) {
            senderQrIp = groupOwnerIp
            ip = groupOwnerIp
            TransferRuntime.receiverIp = groupOwnerIp
        }
        if (senderServerStarted) return
        senderServerStarted = true
        val sessionPin = senderQrPin
        TransferRuntime.scope.launch {
            var serverSocket: ServerSocket? = null
            try {
                serverSocket = ServerSocket(PORT)
                senderServer = serverSocket
                withContext(Dispatchers.Main) { status = "کد QR آماده است؛ گوشی دریافت‌کننده می‌تواند همین حالا آن را اسکن کند." }
                val socket = serverSocket.accept()
                // For app sharing, APK packaging runs in parallel with QR display.
                // Do not start the transfer until the selected app bundles are ready.
                withContext(Dispatchers.Main) {
                    while (senderPreparationPending) delay(80)
                }
                val chosen = withContext(Dispatchers.Main) { files.toList() }
                if (chosen.isEmpty()) throw IllegalStateException("فایل یا بسته برنامه‌ای برای ارسال آماده نیست")
                withContext(Dispatchers.Main) {
                    transferTotalBytes = chosen.sumOf { it.size.coerceAtLeast(0L) }
                    senderWaiting = false; senderConnected = true
                    status = "گوشی دریافت‌کننده متصل شد؛ در حال ارسال..."
                    sending = true; progress = 0f; transferredBytes = 0L
                    tab = 14 // QR screen ends here; transfer has its own screen.
                }
                sendBatchAsServer(context, chosen, socket, sessionPin, activeSendSocket) { fraction ->
                    scope.launch(Dispatchers.Main) {
                        progress = fraction
                        transferredBytes = (fraction * transferTotalBytes).toLong()
                        status = "در حال ارسال فایل‌ها..."
                    }
                }
                withContext(Dispatchers.Main) {
                    status = "ارسال ${chosen.size} فایل کامل شد."
                    history = (chosen.map { "ارسال: ${it.name}" } + history).take(100)
                    saveHistory(context, history); progress = 1f
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { status = "ارسال ناموفق: ${e.message ?: "اتصال برقرار نشد"}" }
            } finally {
                try { serverSocket?.close() } catch (_: Exception) {}
                senderServer = null
                withContext(Dispatchers.Main) {
                    senderWaiting = false; sending = false; senderServerStarted = false
                    stopTransferForeground(context)
                }
            }
        }
    }

    // A separate control socket asks permission before any file bytes are sent.
    // The receiver's existing transfer listener remains untouched until the user accepts.
    fun launchReceiverInviteServer(sessionPin: String) {
        if (invitationServerSocket?.isClosed == false) return
        TransferRuntime.scope.launch(Dispatchers.IO) {
            var inviteServer: ServerSocket? = null
            try {
                inviteServer = ServerSocket(INVITE_PORT)
                invitationServerSocket = inviteServer
                while (!inviteServer.isClosed) {
                    val inviteSocket = inviteServer.accept()
                    try {
                        inviteSocket.soTimeout = 120000
                        val input = DataInputStream(inviteSocket.getInputStream())
                        val output = DataOutputStream(inviteSocket.getOutputStream())
                        if (input.readInt() != INVITE_MAGIC) throw SecurityException("درخواست اتصال نامعتبر است")
                        val senderName = input.readUTF().take(80).ifBlank { "گوشی ناشناس" }
                        val count = input.readInt()
                        if (count !in 1..100) throw IllegalArgumentException("فهرست فایل‌های ارسالی نامعتبر است")
                        val items = ArrayList<Pair<String, Long>>(count)
                        repeat(count) {
                            val name = input.readUTF().take(180).substringAfterLast('/').substringAfterLast('\\')
                            val size = input.readLong().coerceAtLeast(0L)
                            items.add(name to size)
                        }
                        val decision = CompletableDeferred<Boolean>()
                        withContext(Dispatchers.Main) {
                            invitationSender = senderName
                            invitationItems = items
                            invitationDecision = decision
                            status = "$senderName درخواست ارسال ${items.size} مورد را داده است؛ منتظر تأیید شماست."
                        }
                        val accepted = withTimeoutOrNull(120000) { decision.await() } ?: false
                        output.writeBoolean(accepted)
                        if (accepted) output.writeUTF(sessionPin)
                        output.flush()
                        withContext(Dispatchers.Main) {
                            invitationSender = ""
                            invitationItems = emptyList()
                            invitationDecision = null
                            status = if (accepted) "درخواست پذیرفته شد؛ اتصال امن در حال برقراری است..." else "درخواست ارسال رد شد."
                        }
                    } catch (e: Exception) {
                        try { inviteSocket.getOutputStream().let { DataOutputStream(it).writeBoolean(false); it.flush() } } catch (_: Exception) {}
                        withContext(Dispatchers.Main) {
                            invitationSender = ""
                            invitationItems = emptyList()
                            invitationDecision = null
                            status = "درخواست اتصال ناموفق بود: ${e.message ?: "خطای ناشناخته"}"
                        }
                    } finally { try { inviteSocket.close() } catch (_: Exception) {} }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { status = "سرویس دعوت‌نامه آماده نشد: ${e.message ?: "خطای شبکه"}" }
            } finally {
                try { inviteServer?.close() } catch (_: Exception) {}
                invitationServerSocket = null
            }
        }
    }

    fun beginDirectSend(host: String, sessionPin: String) {
        if (sending || host.isBlank() || sessionPin.length != 6) return
        ip = host
        pin = sessionPin
        senderConnected = false
        // The QR scan and Wi-Fi Direct negotiation may finish before APK packaging.
        // Wait asynchronously here instead of blocking the selection/scan screen.
        scope.launch {
            while (senderPreparationPending) delay(100)
            val chosen = files.toList()
            if (chosen.isEmpty()) {
                status = "فایل یا بسته برنامه‌ای برای ارسال آماده نیست. دوباره انتخاب کن."
                tab = 9
                return@launch
            }
            tab = 14
            transferTotalBytes = chosen.sumOf { it.size.coerceAtLeast(0L) }
            sending = true; progress = 0f; transferredBytes = 0L
            startTransferForeground(context, "در حال ارسال فایل به گوشی مقصد")
            try {
                sendBatch(context, chosen, host, sessionPin, activeSendSocket) { fraction ->
                    scope.launch(Dispatchers.Main) {
                        senderConnected = true
                        progress = fraction
                        transferredBytes = (fraction * transferTotalBytes).toLong()
                        status = "در حال ارسال فایل‌ها..."
                    }
                }
                status = "ارسال ${chosen.size} فایل کامل شد."
                history = (chosen.map { "ارسال: ${it.name}" } + history).take(100)
                saveHistory(context, history)
                progress = 1f
            } catch (e: Exception) { status = "ارسال ناموفق: ${e.message ?: "اتصال برقرار نشد"}" }
            finally { stopTransferForeground(context); sending = false }
        }
    }


    fun beginDirectInvite(host: String, expectedPin: String = "") {
        if (host.isBlank()) return
        status = "درخواست ارسال به گوشی مقصد فرستاده می‌شود؛ منتظر تأیید دریافت‌کننده..."
        scope.launch(Dispatchers.IO) {
            var socket: Socket? = null
            try {
                while (withContext(Dispatchers.Main) { senderPreparationPending }) delay(100)
                val chosen = withContext(Dispatchers.Main) { files.toList() }
                if (chosen.isEmpty()) throw IllegalStateException("فایل یا بسته برنامه‌ای برای ارسال آماده نیست.")
                var lastInviteError: Exception? = null
                repeat(16) {
                    if (socket == null) {
                        val attempt = Socket()
                        try {
                            bindToWifiDirectNetwork(context, attempt, host)
                            attempt.connect(java.net.InetSocketAddress(host, INVITE_PORT), 2500)
                            socket = attempt
                        } catch (e: Exception) {
                            lastInviteError = e
                            try { attempt.close() } catch (_: Exception) {}
                            delay(350)
                        }
                    }
                }
                val inviteSocket = socket ?: throw (lastInviteError ?: java.net.ConnectException("سرویس درخواست گیرنده آماده نیست"))
                inviteSocket.soTimeout = 120000
                val output = DataOutputStream(inviteSocket.getOutputStream())
                val input = DataInputStream(inviteSocket.getInputStream())
                output.writeInt(INVITE_MAGIC)
                output.writeUTF(Build.MODEL.ifBlank { "گوشی فرستنده" }.take(80))
                output.writeInt(chosen.size)
                chosen.forEach { file -> output.writeUTF(file.name.take(180)); output.writeLong(file.size.coerceAtLeast(0L)) }
                output.flush()
                val accepted = input.readBoolean()
                if (!accepted) throw IllegalStateException("دریافت‌کننده درخواست ارسال را نپذیرفت یا پاسخی نداد.")
                val acceptedPin = input.readUTF()
                if (acceptedPin.length != 6 || (expectedPin.isNotBlank() && acceptedPin != expectedPin)) {
                    throw SecurityException("کد اتصال با QR دریافت‌کننده مطابقت ندارد.")
                }
                withContext(Dispatchers.Main) {
                    status = "دریافت‌کننده درخواست را تأیید کرد؛ انتقال شروع می‌شود..."
                    beginDirectSend(host, acceptedPin)
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    pendingNearbyInvite = false
                    pendingDirectPin = ""
                    status = "اتصال برقرار نشد: ${e.message ?: "گوشی مقصد پاسخ نداد"}"
                }
            } finally { try { socket?.close() } catch (_: Exception) {} }
        }
    }

    // Receiver owns the Wi-Fi Direct group. Sender asks permission before sending.
    fun launchReceiverServer(groupOwnerIp: String) {
        if (groupOwnerIp.isNotBlank()) {
            senderQrIp = groupOwnerIp
            ip = groupOwnerIp
            TransferRuntime.receiverIp = groupOwnerIp
        }
        if (senderServerStarted) return
        senderServerStarted = true
        val sessionPin = senderQrPin
        launchReceiverInviteServer(sessionPin)
        TransferRuntime.scope.launch {
            var serverSocket: ServerSocket? = null
            try {
                serverSocket = ServerSocket(PORT)
                senderServer = serverSocket
                withContext(Dispatchers.Main) { status = "گیرنده آماده است؛ منتظر درخواست فرستنده یا اسکن QR هستیم." }
                val socket = serverSocket.accept()
                withContext(Dispatchers.Main) {
                    senderWaiting = false; receiverConnected = true
                    sending = true; progress = 0f; transferredBytes = 0L
                    tab = 11
                    status = "فرستنده متصل شد؛ در حال دریافت فایل‌ها..."
                }
                val received = receiveBatch(context, socket, sessionPin) { fraction, message ->
                    scope.launch(Dispatchers.Main) {
                        progress = fraction
                        transferredBytes = (fraction * transferTotalBytes).toLong()
                        status = message
                    }
                }
                withContext(Dispatchers.Main) {
                    status = "دریافت ${received.size} فایل کامل شد."
                    history = (received.map { "دریافت: $it" } + history).take(100)
                    saveHistory(context, history)
                    completedReceivedNames = received
                    progress = 1f
                    tab = 12
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { status = "دریافت ناموفق: ${e.message ?: "اتصال برقرار نشد"}" }
            } finally {
                try { serverSocket?.close() } catch (_: Exception) {}
                senderServer = null
                withContext(Dispatchers.Main) {
                    senderWaiting = false; sending = false; senderServerStarted = false
                    stopTransferForeground(context)
                }
            }
        }
    }


    val nearbyDevices = remember { mutableStateListOf<NearbyDevice>() }
    fun beginDirectReceive(host: String, sessionPin: String) {
        if (receiverTransferStarted || host.isBlank() || sessionPin.length != 6) return
        receiverTransferStarted = true
        ip = host
        pin = sessionPin
        tab = 11
        receiverConnected = false
        scope.launch {
            sending = true
            progress = 0f
            transferredBytes = 0L
            transferTotalBytes = 0L
            startTransferForeground(context, "در حال دریافت فایل از ShareBox")
            try {
                val received = receiveBatchAsClient(context, host, sessionPin, activeReceiveSocket) { fraction, message, currentBytes, currentTotal ->
                    scope.launch(Dispatchers.Main) {
                        receiverConnected = true; progress = fraction
                        transferredBytes = currentBytes; transferTotalBytes = currentTotal; status = message
                    }
                }
                status = "دریافت ${received.size} فایل کامل شد."
                history = (received.map { "دریافت: $it" } + history).take(100)
                saveHistory(context, history)
                completedReceivedNames = received
                progress = 1f
                tab = 12
            } catch (e: Exception) {
                status = "دریافت ناموفق: ${e.message ?: "اتصال برقرار نشد"}"
            } finally {
                stopTransferForeground(context)
                sending = false
                receiverTransferStarted = false
                pendingDirectPin = ""
                pendingDirectConnectRequested = false
            }
        }
    }

    val wifiDirectPeers = remember { mutableStateListOf<WifiP2pDevice>() }
    var wifiDirectInfo by remember { mutableStateOf<WifiP2pInfo?>(null) }
    val wifiDirectController = remember(context) {
        WifiDirectController(context,
            onPeers = { peers -> wifiDirectPeers.clear(); wifiDirectPeers.addAll(peers) },
            onConnection = { info ->
                wifiDirectInfo = info
                if (info?.groupFormed == true) {
                    val address = info.groupOwnerAddress?.hostAddress
                    if (!address.isNullOrBlank()) {
                        ip = address
                        TransferRuntime.receiverIp = address
                        if (receiverHostMode) {
                            // The receiver is the group owner and has its invitation and
                            // transfer listeners running before the sender attempts to connect.
                            if (info.isGroupOwner) {
                                senderQrIp = address
                                status = "اتصال مستقیم آماده است؛ منتظر درخواست فرستنده هستیم."
                                launchReceiverServer(address)
                            } else {
                                status = "گوشی گیرنده باید میزبان اتصال مستقیم باشد؛ دریافت را دوباره فعال کن."
                            }
                        } else {
                            // Sender must join the receiver's group; it must never host its own group.
                            if (info.isGroupOwner) {
                                status = "نقش اتصال نامعتبر است؛ اتصال را لغو و دوباره به گوشی گیرنده وصل شو."
                            } else {
                                status = "به ${selectedSenderName.ifBlank { "گوشی گیرنده" }} وصل شدی؛ درخواست تأیید ارسال می‌شود."
                                val directPin = pendingDirectPin
                                if (pendingNearbyInvite || directPin.length == 6) {
                                    pendingNearbyInvite = false
                                    pendingDirectPin = ""
                                    beginDirectInvite(address, directPin)
                                }
                            }
                        }
                    }
                }
            },
            onStatus = { msg -> status = msg }
        )
    }
    LaunchedEffect(wifiDirectPeers.map { it.deviceAddress }, pendingDirectPin, pendingDirectDevice) {
        if (pendingDirectPin.length == 6 && !pendingDirectConnectRequested) {
            val exactMatch = wifiDirectPeers.firstOrNull {
                pendingDirectDevice.isNotBlank() && it.deviceName.equals(pendingDirectDevice, ignoreCase = true)
            }
            // Some Android builds expose a P2P name different from Build.MODEL.
            // Auto-connect only on an exact match or when there is exactly one peer.
            val match = exactMatch ?: wifiDirectPeers.singleOrNull()
            if (match != null) {
                pendingDirectConnectRequested = true
                selectedSenderName = match.deviceName.ifBlank { "گوشی ShareBox" }
                wifiDirectController.connect(match)
            }
        }
    }

    var wifiPermissionPurpose by remember { mutableStateOf("discover") }
    val wifiPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result.values.all { it }) {
            when (wifiPermissionPurpose) {
                "receiver" -> wifiDirectController.createReceiverGroup()
                else -> wifiDirectController.discover()
            }
        } else status = "مجوز لازم برای Wi-Fi Direct داده نشد."
    }
    fun discoverWifiDirect() {
        wifiDirectPeers.clear()
        wifiPermissionPurpose = "discover"
        val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION
        if (ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED) wifiDirectController.discover()
        else wifiPermissionLauncher.launch(arrayOf(permission))
    }
    val nsdManager = remember(context) { context.getSystemService(Context.NSD_SERVICE) as NsdManager }

    DisposableEffect(wifiDirectController) {
        wifiDirectController.register()
        onDispose { wifiDirectController.unregister() }
    }

    // Discover ShareBox receivers on the same Wi-Fi/hotspot without requiring manual IP entry.
    DisposableEffect(nsdManager) {
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (!serviceInfo.serviceType.trimEnd('.').equals(NSD_SERVICE_TYPE.trimEnd('.'), true)) return
                try {
                    nsdManager.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {}
                        override fun onServiceResolved(info: NsdServiceInfo) {
                            val host = info.host?.hostAddress ?: return
                            if (host.isNotBlank() && info.port == PORT && nearbyDevices.none { it.host == host }) {
                                nearbyDevices.add(NearbyDevice(info.serviceName, host, info.port))
                            }
                        }
                    })
                } catch (_: Exception) {}
            }
            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                nearbyDevices.removeAll { it.name == serviceInfo.serviceName }
            }
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) { try { nsdManager.stopServiceDiscovery(this) } catch (_: Exception) {} }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) { try { nsdManager.stopServiceDiscovery(this) } catch (_: Exception) {} }
        }
        try { nsdManager.discoverServices(NSD_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener) } catch (_: Exception) {}
        onDispose { try { nsdManager.stopServiceDiscovery(listener) } catch (_: Exception) {} }
    }

    DisposableEffect(receiverOn, server) {
        if (!receiverOn || server == null) return@DisposableEffect onDispose { }
        val info = NsdServiceInfo().apply {
            serviceName = "ShareBox-${android.os.Build.MODEL.take(18)}"
            serviceType = NSD_SERVICE_TYPE
            port = PORT
        }
        val registration = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {}
            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) { }
            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {}
            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
        }
        try { nsdManager.registerService(info, NsdManager.PROTOCOL_DNS_SD, registration) } catch (_: Exception) {}
        onDispose { try { nsdManager.unregisterService(registration) } catch (_: Exception) {} }
    }

    val qrScanner = rememberLauncherForActivityResult(ScanContract()) { result ->
        val raw = result.contents
        if (!raw.isNullOrBlank()) {
            try {
                val scanned = Uri.parse(raw)
                val scannedIp = scanned.getQueryParameter("ip").orEmpty()
                val scannedPin = scanned.getQueryParameter("pin").orEmpty()
                val scannedDevice = scanned.getQueryParameter("device").orEmpty()
                if (scanned.scheme == "sharebox" && scannedPin.length == 6) {
                    receiverHostMode = false
                    pendingDirectPin = scannedPin
                    pendingDirectDevice = scannedDevice
                    pendingDirectConnectRequested = false
                    pendingNearbyInvite = false
                    status = "QR گیرنده خوانده شد؛ در حال پیدا کردن همان گوشی از طریق Wi-Fi Direct..."
                    tab = 13
                    discoverWifiDirect()
                } else status = "QR معتبر ShareBox نیست."
            } catch (_: Exception) { status = "خواندن QR ناموفق بود." }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        scope.launch(Dispatchers.IO) {
            val picked = uris.map { uri ->
                try { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
                PickedFile(uri, displayName(context, uri), fileSize(context, uri))
            }
            withContext(Dispatchers.Main) {
                files = (files + picked).distinctBy { it.uri.toString() }.take(100)
                status = if (picked.isEmpty()) "انتخاب فایل لغو شد." else "${picked.size} فایل به صف ارسال اضافه شد؛ مجموع ${files.size} فایل."
            }
        }
    }

    fun loadApps() {
        appsLoading = true
        scope.launch(Dispatchers.IO) {
            val found = installedLauncherApps(context)
            withContext(Dispatchers.Main) { apps = found; appsLoading = false }
        }
    }


    fun startReceiverHost() {
        receiverHostMode = true
        receiverOn = true
        try { invitationServerSocket?.close() } catch (_: Exception) {}
        invitationServerSocket = null
        senderQrPin = newPin()
        senderDeviceName = Build.MODEL.ifBlank { "گوشی دریافت‌کننده" }
        transferredBytes = 0L
        transferTotalBytes = 0L
        try { senderServer?.close() } catch (_: Exception) {}
        senderServerStarted = false
        senderWaiting = true
        receiverOn = true
        receiverConnected = false
        senderQrIp = ""
        tab = 10
        // Bind invitation + transfer sockets before advertising the receiver to peers.
        launchReceiverServer("")
        startTransferForeground(context, "ShareBox آماده دریافت است")
        wifiPermissionPurpose = "receiver"
        val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION
        if (ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED) {
            wifiDirectController.createReceiverGroup()
        } else {
            wifiPermissionLauncher.launch(arrayOf(permission))
        }
    }

    fun startSenderHost(allowPreparingApps: Boolean = false) {
        val chosen = files.toList()
        if (chosen.isEmpty() && !allowPreparingApps) { status = "ابتدا حداقل یک فایل یا برنامه انتخاب کن."; return }
        senderQrPin = newPin()
        senderDeviceName = Build.MODEL.ifBlank { "گوشی فرستنده" }
        transferredBytes = 0L
        transferTotalBytes = chosen.sumOf { it.size.coerceAtLeast(0L) }
        try { senderServer?.close() } catch (_: Exception) {}
        senderServerStarted = false
        receiverHostMode = false
        senderWaiting = false
        senderConnected = false
        senderQrIp = ""
        senderPreparationPending = allowPreparingApps
        tab = 6
        status = "فایل‌ها آماده‌اند؛ روش اتصال را انتخاب کن."
    }

    MaterialTheme(colorScheme = darkColorScheme(primary = Purple, secondary = Blue, background = Bg, surface = Panel, onSurface = Color.White)) {
        Box(Modifier.fillMaxSize()) {
        Scaffold(
            containerColor = Bg,
            topBar = {
                Column(Modifier.fillMaxWidth().background(Bg).padding(horizontal = 20.dp, vertical = 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(46.dp).clip(RoundedCornerShape(15.dp)).background(Brush.linearGradient(listOf(Blue, Purple))), contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.Share, null, tint = Color.White, modifier = Modifier.size(27.dp))
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("ShareBox", fontSize = 25.sp, fontWeight = FontWeight.ExtraBold, color = Color.White)
                            Text("انتقال سریع فایل بین گوشی‌ها", fontSize = 11.sp, color = Muted)
                        }
                        IconButton(onClick = { tab = 8 }) {
                            Icon(Icons.Default.Settings, "راهنما", tint = Muted)
                        }
                    }
                }
            },
            bottomBar = {
                NavigationBar(containerColor = Color(0xFF12101D), contentColor = Color.White) {
                    NavigationBarItem(selected = tab == 0, onClick = { tab = 0 },
                        icon = { Icon(Icons.Default.Home, null) }, label = { Text("خانه") },
                        colors = NavigationBarItemDefaults.colors(selectedIconColor = Color.White, selectedTextColor = Color.White, indicatorColor = Purple, unselectedIconColor = Muted, unselectedTextColor = Muted))
                    NavigationBarItem(selected = tab == 8, onClick = { tab = 8 },
                        icon = { Icon(Icons.Default.Settings, null) }, label = { Text("تنظیمات") },
                        colors = NavigationBarItemDefaults.colors(selectedIconColor = Color.White, selectedTextColor = Color.White, indicatorColor = Purple, unselectedIconColor = Muted, unselectedTextColor = Muted))
                }
            }
        ) { padding ->
            when (tab) {
                0 -> HomePage(Modifier.padding(padding), receiverOn, status,
                    onSend = { tab = 9; if (apps.isEmpty()) loadApps() },
                    onReceive = { startReceiverHost() })
                8 -> SettingsPage(Modifier.padding(padding), status,
                    onHelp = { status = "برای انتقال، گوشی دریافت‌کننده باید آماده باشد و فرستنده QR را اسکن کند." })
                9 -> SendSelectionPage(Modifier.padding(padding), apps, appsLoading, selectedApps.toList(), files.size,
                    onRefresh = { loadApps() },
                    onToggleApp = { app -> if (selectedApps.any { it.packageName == app.packageName }) selectedApps.removeAll { it.packageName == app.packageName } else selectedApps.add(app) },
                    onPickFiles = { picker.launch(arrayOf("*/*")) },
                    onConfirm = {
                        if (selectedApps.isEmpty() && files.isEmpty()) status = "حداقل یک برنامه یا فایل انتخاب کن."
                        else {
                            val chosenApps = selectedApps.toList()
                            if (chosenApps.isEmpty()) {
                                tab = 6
                                status = "موارد آماده‌اند؛ روش اتصال را انتخاب کن."
                            } else {
                                // Move to the scan screen immediately. APK bundling continues in IO,
                                // while the user can already scan the receiver's QR code.
                                senderPreparationPending = true
                                tab = 6
                                status = "روش اتصال را انتخاب کن؛ آماده‌سازی برنامه‌ها در پس‌زمینه ادامه دارد..."
                                scope.launch(Dispatchers.IO) {
                                    val generated = mutableListOf<PickedFile>()
                                    chosenApps.forEach { app ->
                                        try {
                                            val exportDir = File(context.cacheDir, "shared_apks").apply { mkdirs() }
                                            val safeName = app.label.replace(Regex("[^A-Za-z0-9آ-ی._-]"), "_").take(50).ifBlank { "app" }
                                            val bundle = File(exportDir, "$safeName-apk-set.zip")
                                            java.util.zip.ZipOutputStream(bundle.outputStream().buffered()).use { zip ->
                                                // APK files are already ZIP-compressed; avoid spending CPU recompressing them.
                                                zip.setLevel(java.util.zip.Deflater.NO_COMPRESSION)
                                                app.sourcePaths.forEachIndexed { index, path ->
                                                    val source = File(path)
                                                    val entryName = if (index == 0) "base.apk" else "split_${index}_${source.name}.apk"
                                                    zip.putNextEntry(java.util.zip.ZipEntry(entryName))
                                                    FileInputStream(source).use { it.copyTo(zip) }
                                                    zip.closeEntry()
                                                }
                                                zip.putNextEntry(java.util.zip.ZipEntry("PACKAGE.txt"))
                                                zip.write(("Package: ${app.packageName}\\nApp: ${app.label}\\nAPK parts: ${app.sourcePaths.size}\\n").toByteArray())
                                                zip.closeEntry()
                                            }
                                            val uri = FileProvider.getUriForFile(context, "${context.packageName}.provider", bundle)
                                            generated.add(PickedFile(uri, bundle.name, bundle.length()))
                                        } catch (_: Exception) {}
                                    }
                                    withContext(Dispatchers.Main) {
                                        files = (files + generated).distinctBy { it.uri.toString() }
                                        selectedApps.clear()
                                        transferTotalBytes = files.sumOf { it.size.coerceAtLeast(0L) }
                                        senderPreparationPending = false
                                        status = if (generated.isEmpty()) "آماده‌سازی برنامه ناموفق بود؛ برنامه را دوباره انتخاب کن." else "برنامه‌ها آماده‌اند؛ حالا اسکن QR یا یافتن گوشی را انتخاب کن."
                                    }
                                }
                            }
                        }
                    })
                1 -> SendPage(Modifier.padding(padding), files, ip, pin, sending, progress, status,
                    onPick = { picker.launch(arrayOf("*/*")) },
                    onRemove = { index -> files = files.toMutableList().also { if (index in it.indices) it.removeAt(index) } },
                    onClear = { if (!sending) files = emptyList() },
                    onScanQr = { qrScanner.launch(ScanOptions().setPrompt("QR نمایش‌داده‌شده در گوشی دریافت‌کننده را اسکن کن").setBeepEnabled(false).setOrientationLocked(false)) },
                    onSend = {
                        if (files.isEmpty()) status = "ابتدا فایل انتخاب کن."
                        else if (ip.isBlank() || pin.length != 6) status = "ابتدا QR گوشی دریافت‌کننده را اسکن کن."
                        else {
                            sending = true; progress = 0f; status = "در حال اتصال به گیرنده..."
                            startTransferForeground(context, "در حال ارسال فایل به گوشی مقصد")
                            val chosen = files
                            TransferRuntime.scope.launch {
                                try {
                                    sendBatch(context, chosen, ip.trim(), pin, activeSendSocket) { f -> scope.launch(Dispatchers.Main) { progress = f; status = "در حال ارسال فایل‌ها..." } }
                                    withContext(Dispatchers.Main) { status = "ارسال ${chosen.size} فایل کامل شد."; history = (chosen.map { "ارسال: ${it.name}" } + history).take(100); saveHistory(context, history); progress = 1f }
                                } catch (e: Exception) { withContext(Dispatchers.Main) { status = "ارسال ناموفق: ${e.message ?: "اتصال برقرار نشد"}" } }
                                finally {
                                    stopTransferForeground(context)
                                    withContext(Dispatchers.Main) { sending = false }
                                }
                            }
                        }
                    },
                    onCancel = { try { activeSendSocket.getAndSet(null)?.close() } catch (_: Exception) {} }
                )
                2 -> ReceiverScanPage(Modifier.padding(padding), status,
                    onScan = { qrScanner.launch(ScanOptions().setPrompt("QR گوشی دریافت‌کننده را اسکن کن").setBeepEnabled(false).setOrientationLocked(false)) })
                10 -> SenderQrPage(Modifier.padding(padding), senderQrIp, senderQrPin, senderDeviceName, files,
                    waiting = senderWaiting, onCancel = {
                        try { senderServer?.close() } catch (_: Exception) {}
                        try { invitationServerSocket?.close() } catch (_: Exception) {}
                        try { activeSendSocket.getAndSet(null)?.close() } catch (_: Exception) {}
                        senderWaiting = false; sending = false; tab = 0
                    })
                11 -> TransferProgressPage(Modifier.padding(padding), "دریافت", progress, status, sending, receiverConnected, transferredBytes, transferTotalBytes)
                14 -> TransferProgressPage(Modifier.padding(padding), "ارسال", progress, status, sending, senderConnected, transferredBytes, transferTotalBytes)
                12 -> ReceiveCompletePage(Modifier.padding(padding), context, completedReceivedNames, onDone = { tab = 0 }, onFiles = { tab = 5 })
                3 -> AppsPage(Modifier.padding(padding), apps, appsLoading, onRefresh = { loadApps() }, onSendApk = { app ->
                    scope.launch(Dispatchers.IO) {
                        try {
                            val exportDir = File(context.cacheDir, "shared_apks").apply { mkdirs() }
                            val safeName = app.label.replace(Regex("[^A-Za-z0-9آ-ی._-]"), "_").take(50).ifBlank { "app" }
                            val bundle = File(exportDir, "$safeName-apk-set.zip")
                            java.util.zip.ZipOutputStream(bundle.outputStream().buffered()).use { zip ->
                                app.sourcePaths.forEachIndexed { index, path ->
                                    val source = File(path)
                                    val entryName = if (index == 0) "base.apk" else "split_${index}_${source.name}.apk"
                                    zip.putNextEntry(java.util.zip.ZipEntry(entryName))
                                    FileInputStream(source).use { it.copyTo(zip) }
                                    zip.closeEntry()
                                }
                                zip.putNextEntry(java.util.zip.ZipEntry("PACKAGE.txt"))
                                zip.write(("Package: ${app.packageName}\nApp: ${app.label}\nAPK parts: ${app.sourcePaths.size}\nInstall all APK parts together with a split APK installer.\n").toByteArray())
                                zip.closeEntry()
                            }
                            val uri = FileProvider.getUriForFile(context, "${context.packageName}.provider", bundle)
                            withContext(Dispatchers.Main) {
                                files = listOf(PickedFile(uri, bundle.name, bundle.length())); tab = 1
                                status = "مجموعه نصب ${app.label} آماده ارسال است؛ شامل ${app.sourcePaths.size} بخش APK."
                            }
                        } catch (e: Exception) { withContext(Dispatchers.Main) { status = "استخراج APK ناموفق بود: ${e.message}" } }
                    }
                })
                4 -> HistoryPage(Modifier.padding(padding), history, onClear = { history = emptyList(); saveHistory(context, history) })
                5 -> ReceivedFilesPage(Modifier.padding(padding), context)
                7 -> FeatureCenterPage(Modifier.padding(padding), onSend = { tab = 1 }, onReceive = { tab = 2 }, onConnect = { tab = 6 }, onApps = { tab = 3; if (apps.isEmpty()) loadApps() }, onFiles = { tab = 5 }, onHistory = { tab = 4 })
                6 -> ConnectionOptionsPage(
                    Modifier.padding(padding),
                    onScanQr = { qrScanner.launch(ScanOptions().setPrompt("QR نمایش‌داده‌شده در گوشی دریافت‌کننده را اسکن کن").setBeepEnabled(false).setOrientationLocked(false)) },
                    onFindPhone = { receiverHostMode = false; pendingDirectPin = ""; pendingNearbyInvite = false; selectedSenderName = ""; tab = 13; discoverWifiDirect() }
                )
                13 -> NearbySearchPage(
                    Modifier.padding(padding), wifiDirectPeers.toList(), status, selectedSenderName,
                    onRefresh = { discoverWifiDirect() },
                    onConnect = {
                        device ->
                        pendingNearbyInvite = pendingDirectPin.length != 6
                        pendingDirectConnectRequested = true
                        selectedSenderName = device.deviceName.ifBlank { "گوشی ShareBox" }
                        status = "در حال اتصال به ${selectedSenderName}؛ پس از اتصال، درخواست تأیید برای گیرنده فرستاده می‌شود."
                        wifiDirectController.connect(device)
                    },
                    onScanQr = { qrScanner.launch(ScanOptions().setPrompt("QR نمایش‌داده‌شده در گوشی دریافت‌کننده را اسکن کن").setBeepEnabled(false).setOrientationLocked(false)) },
                    onBack = { tab = 6 }
                )
            }
        }
        if (invitationSender.isNotBlank()) {
            AlertDialog(
                onDismissRequest = { invitationDecision?.complete(false) },
                title = { Text("درخواست دریافت فایل") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("${invitationSender} می‌خواهد موارد زیر را برای شما ارسال کند:")
                        invitationItems.take(8).forEach { (name, size) ->
                            Text("• $name  (${formatSize(size)})", fontSize = 12.sp)
                        }
                        if (invitationItems.size > 8) Text("و ${invitationItems.size - 8} مورد دیگر")
                        Text("فقط در صورت شناختن فرستنده و انتظار داشتن این فایل‌ها، درخواست را تأیید کن.", color = Muted, fontSize = 11.sp)
                    }
                },
                confirmButton = {
                    TextButton(onClick = { invitationDecision?.complete(true) }) { Text("تأیید دریافت", color = Color(0xFF55D995)) }
                },
                dismissButton = {
                    TextButton(onClick = { invitationDecision?.complete(false) }) { Text("رد درخواست", color = Color(0xFFE36A7A)) }
                }
            )
        }
        if (showSplash) {
            ShareBoxSplashScreen()
        }
        }
    }
}

@Composable
private fun ShareBoxSplashScreen() {
    val logoScale = remember { Animatable(0.72f) }
    val logoAlpha = remember { Animatable(0f) }
    val ringRotation = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        launch { logoScale.animateTo(1f, tween(850, easing = FastOutSlowInEasing)) }
        launch { logoAlpha.animateTo(1f, tween(650)) }
        launch { ringRotation.animateTo(360f, tween(1800, easing = FastOutSlowInEasing)) }
    }
    Box(
        Modifier.fillMaxSize().background(
            Brush.verticalGradient(listOf(Color(0xFF050611), Color(0xFF100A25), Color(0xFF050611)))
        ),
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier.size(244.dp).graphicsLayer { rotationZ = ringRotation.value }
                .clip(CircleShape)
                .background(Brush.sweepGradient(listOf(Color.Transparent, Purple, Blue, Color.Transparent)))
                .padding(2.dp)
                .clip(CircleShape)
                .background(Color(0xFF090817))
        )
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Image(
                painter = painterResource(id = R.drawable.sharebox_icon),
                contentDescription = "لوگوی ShareBox",
                modifier = Modifier.size(190.dp).graphicsLayer {
                    scaleX = logoScale.value
                    scaleY = logoScale.value
                    alpha = logoAlpha.value
                }
            )
            Spacer(Modifier.height(22.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Share", color = Color.White, fontSize = 34.sp, fontWeight = FontWeight.ExtraBold)
                Text("Box", color = Color(0xFFB66CFF), fontSize = 34.sp, fontWeight = FontWeight.ExtraBold)
            }
            Spacer(Modifier.height(8.dp))
            Text("انتقال سریع، امن و آسان فایل‌ها", color = Color(0xFFB9B2D0), fontSize = 13.sp)
            Spacer(Modifier.height(34.dp))
            LinearProgressIndicator(
                modifier = Modifier.width(116.dp).height(3.dp).clip(RoundedCornerShape(8.dp)),
                color = Blue,
                trackColor = Color(0xFF302448)
            )
            Spacer(Modifier.height(12.dp))
            Text("در حال آماده‌سازی…", color = Color(0xFF77718D), fontSize = 10.sp)
        }
    }
}

@Composable
private fun HomePage(modifier: Modifier, receiverOn: Boolean, status: String, onSend: () -> Unit, onReceive: () -> Unit) {
    Column(modifier.fillMaxSize().padding(horizontal = 20.dp).padding(top = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Card(shape = RoundedCornerShape(28.dp), colors = CardDefaults.cardColors(containerColor = Panel2), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.background(Brush.linearGradient(listOf(Color(0xFF292044), Color(0xFF151B32)))).padding(24.dp)) {
                Text("ShareBox آماده انتقال", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(10.dp))
                Text("فایل‌ها و برنامه‌ها را سریع و امن بین دو گوشی جابه‌جا کن.", color = Muted, fontSize = 13.sp)
                Spacer(Modifier.height(18.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Wifi, null, tint = Blue)
                    Spacer(Modifier.width(8.dp))
                    Text(if (receiverOn) "حالت دریافت فعال است" else "اتصال محلی آماده", color = Color.White, fontSize = 12.sp)
                }
            }
        }
        Spacer(Modifier.height(34.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            HomeActionCircle(
                title = "ارسال",
                subtitle = "فرستادن فایل",
                icon = Icons.Default.Send,
                colors = listOf(Color(0xFF168BFF), Color(0xFF5146D8)),
                modifier = Modifier.weight(1f),
                onClick = onSend
            )
            HomeActionCircle(
                title = "دریافت",
                subtitle = "گرفتن فایل",
                icon = Icons.Default.Download,
                colors = listOf(Color(0xFF00BFA6), Color(0xFF087FCE)),
                modifier = Modifier.weight(1f),
                onClick = onReceive
            )
        }
        Spacer(Modifier.height(24.dp))
        StatusCard(status)
    }
}

@Composable
private fun HomeActionCircle(
    title: String,
    subtitle: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    colors: List<Color>,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Card(
        onClick = onClick,
        modifier = modifier.aspectRatio(1f),
        shape = CircleShape,
        colors = CardDefaults.cardColors(containerColor = Color.Transparent),
        elevation = CardDefaults.cardElevation(defaultElevation = 9.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(CircleShape)
                .background(Brush.linearGradient(colors)),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier.padding(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(66.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.17f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(icon, contentDescription = title, tint = Color.White, modifier = Modifier.size(34.dp))
                }
                Spacer(Modifier.height(12.dp))
                Text(title, color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.ExtraBold)
                Spacer(Modifier.height(3.dp))
                Text(subtitle, color = Color.White.copy(alpha = 0.86f), fontSize = 10.sp, textAlign = TextAlign.Center)
            }
        }
    }
}


@Composable
private fun ReceiverScanPage(modifier: Modifier, status: String, onScan: () -> Unit) {
    Column(modifier.fillMaxSize().padding(22.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(Icons.Default.QrCodeScanner, null, tint = Blue, modifier = Modifier.size(72.dp))
        Spacer(Modifier.height(18.dp))
        Text("دریافت فایل", color = Color.White, fontSize = 25.sp, fontWeight = FontWeight.Bold)
        Text("کد QR نمایش‌داده‌شده در گوشی دریافت‌کننده را اسکن کن تا اتصال امن برقرار شود.", color = Muted, textAlign = TextAlign.Center)
        Spacer(Modifier.height(22.dp))
        Button(onClick = onScan, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = Purple)) {
            Icon(Icons.Default.QrCodeScanner, null); Spacer(Modifier.width(8.dp)); Text("اسکن QR گیرنده")
        }
        Spacer(Modifier.height(14.dp))
        Text(status, color = Muted, textAlign = TextAlign.Center)
    }
}

@Composable
private fun SenderQrPage(modifier: Modifier, ip: String, pin: String, deviceName: String, files: List<PickedFile>, waiting: Boolean, onCancel: () -> Unit) {
    Column(modifier.fillMaxSize().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Text(if (waiting) "منتظر اتصال گوشی فرستنده" else "آماده دریافت", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Text("نام گوشی: $deviceName", color = Blue, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(14.dp))
        ConnectionQr(ip, pin, deviceName)
        Text("گوشی فرستنده این QR را اسکن کند", color = Muted, fontSize = 12.sp)
        Text("کد اتصال: $pin", color = Blue, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(16.dp))
        Text("آماده دریافت فایل و برنامه", color = Color.White)
        Spacer(Modifier.height(18.dp))
        Text("این QR برای اتصال گوشی فرستنده است؛ پس از اتصال، دریافت فایل‌ها آغاز می‌شود.", color = Muted, textAlign = TextAlign.Center, fontSize = 12.sp)
        Spacer(Modifier.height(18.dp))
        OutlinedButton(onClick = onCancel) { Text("لغو") }
    }
}

@Composable
private fun TransferRing(progress: Float, diameter: androidx.compose.ui.unit.Dp = 220.dp, stroke: androidx.compose.ui.unit.Dp = 17.dp) {
    val value = progress.coerceIn(0f, 1f)
    Box(Modifier.size(diameter), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val sw = stroke.toPx()
            val inset = sw / 2f
            val arcSize = Size(size.width - sw, size.height - sw)
            drawArc(color = Color(0xFF142344), startAngle = -90f, sweepAngle = 360f, useCenter = false,
                topLeft = androidx.compose.ui.geometry.Offset(inset, inset), size = arcSize,
                style = Stroke(width = sw, cap = StrokeCap.Round))
            if (value > 0f) drawArc(brush = Brush.sweepGradient(listOf(Color(0xFF00D4E8), Color(0xFF168BFF), Color(0xFF315BFF), Color(0xFF00D4E8))),
                startAngle = -90f, sweepAngle = 360f * value, useCenter = false,
                topLeft = androidx.compose.ui.geometry.Offset(inset, inset), size = arcSize,
                style = Stroke(width = sw, cap = StrokeCap.Round))
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("${(value * 100).toInt()}٪", color = Color.White, fontSize = 36.sp, fontWeight = FontWeight.ExtraBold)
            Text("پیشرفت انتقال", color = Muted, fontSize = 11.sp)
        }
    }
}

@Composable
private fun TransferProgressPage(modifier: Modifier, title: String, progress: Float, status: String, active: Boolean, connected: Boolean, transferredBytes: Long, totalBytes: Long) {
    Column(modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        if (connected) Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.CheckCircle, null, tint = Color(0xFF45D483), modifier = Modifier.size(24.dp))
            Spacer(Modifier.width(8.dp))
            Text("اتصال امن برقرار شد", color = Color(0xFF45D483), fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(18.dp))
        Text(if (active) "در حال $title" else title, color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(22.dp))
        TransferRing(progress = progress)
        Spacer(Modifier.height(24.dp))
        Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(18.dp)) {
            Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("حجم انتقال‌یافته", color = Muted, fontSize = 12.sp)
                Spacer(Modifier.height(5.dp))
                Text("${formatSize(transferredBytes)}  از  ${formatSize(totalBytes)}", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            }
        }
        Spacer(Modifier.height(16.dp))
        Text(status, color = Muted, textAlign = TextAlign.Center)
        if (!active && progress >= 1f) Text("انتقال کامل شد", color = Color(0xFF54D98C), fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun ReceiveCompletePage(modifier: Modifier, context: Context, names: List<String>, onDone: () -> Unit, onFiles: () -> Unit) {
    val apkNames = names.filter { it.endsWith(".apk", ignoreCase = true) || it.endsWith("-apk-set.zip", ignoreCase = true) }
    var apkUris by remember { mutableStateOf<Map<String, Uri>>(emptyMap()) }
    LaunchedEffect(names) {
        withContext(Dispatchers.IO) {
            val found = mutableMapOf<String, Uri>()
            if (Build.VERSION.SDK_INT >= 29 && names.isNotEmpty()) {
                val projection = arrayOf(MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME)
                context.contentResolver.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, projection, null, null, "${MediaStore.Downloads.DATE_ADDED} DESC")?.use { cursor ->
                    val idCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads._ID)
                    val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads.DISPLAY_NAME)
                    while (cursor.moveToNext()) {
                        val name = cursor.getString(nameCol) ?: continue
                        if (name in apkNames && name !in found) found[name] = Uri.withAppendedPath(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cursor.getLong(idCol).toString())
                    }
                }
            }
            withContext(Dispatchers.Main) { apkUris = found }
        }
    }
    Column(modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Box(Modifier.size(92.dp).clip(CircleShape).background(Color(0xFF123D31)), contentAlignment = Alignment.Center) {
            Icon(Icons.Default.CheckCircle, null, tint = Color(0xFF55E39A), modifier = Modifier.size(58.dp))
        }
        Spacer(Modifier.height(18.dp))
        Text("دریافت کامل شد", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.ExtraBold)
        Spacer(Modifier.height(8.dp))
        Text("${names.size} مورد با موفقیت دریافت شد؛ تصاویر در گالری، ویدئوها در پوشه ویدئوها و سایر فایل‌ها در Downloads قرار می‌گیرند.", color = Muted, textAlign = TextAlign.Center)
        Spacer(Modifier.height(18.dp))
        Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(18.dp)) {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                names.take(6).forEach { name ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(if (name.endsWith(".apk", true) || name.endsWith("-apk-set.zip", true)) Icons.Default.Android else Icons.Default.InsertDriveFile, null, tint = Blue)
                        Spacer(Modifier.width(9.dp))
                        Text(name, color = Color.White, fontSize = 12.sp, maxLines = 1, modifier = Modifier.weight(1f))
                    }
                }
                if (names.size > 6) Text("و ${names.size - 6} فایل دیگر...", color = Muted, fontSize = 11.sp)
            }
        }
        if (apkNames.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            apkNames.forEach { apk ->
                Button(onClick = {
                    val uri = apkUris[apk]
                    if (uri != null) {
                        if (apk.endsWith("-apk-set.zip", true)) installApkSet(context, uri)
                        else try { context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        catch (_: Exception) { Toast.makeText(context, "بازکردن نصب‌کننده ممکن نشد", Toast.LENGTH_LONG).show() }
                    } else Toast.makeText(context, "بسته برنامه پیدا نشد؛ از پوشه دانلودها بازش کن.", Toast.LENGTH_LONG).show()
                }, enabled = apkUris.containsKey(apk), modifier = Modifier.fillMaxWidth().height(54.dp), colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF168A65)), shape = RoundedCornerShape(16.dp)) {
                    Icon(Icons.Default.InstallMobile, null); Spacer(Modifier.width(8.dp)); Text("نصب برنامه  •  ${apk}", maxLines = 1)
                }
            }
            Text("برای نصب، تأیید نهایی اندروید لازم است و ممکن است لازم باشد اجازه نصب برنامه برای ShareBox را فعال کنی.", color = Muted, fontSize = 10.sp, textAlign = TextAlign.Center)
        } else {
            Spacer(Modifier.height(10.dp))
            Text("تصاویر در گالری، ویدئوها در پوشه ویدئوها و سایر فایل‌ها در Downloads ذخیره شده‌اند.", color = Color(0xFF55E39A), fontSize = 12.sp)
        }
        Spacer(Modifier.height(20.dp))
        OutlinedButton(onClick = onFiles, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(15.dp)) { Text("مشاهده فایل‌های دریافتی") }
        Button(onClick = onDone, modifier = Modifier.fillMaxWidth().height(52.dp), colors = ButtonDefaults.buttonColors(containerColor = Purple), shape = RoundedCornerShape(15.dp)) { Text("بازگشت به خانه") }
    }
}

@Composable
private fun SendPage(modifier: Modifier, files: List<PickedFile>, ip: String, pin: String, sending: Boolean, progress: Float, status: String, onPick: () -> Unit, onRemove: (Int) -> Unit, onClear: () -> Unit, onScanQr: () -> Unit, onSend: () -> Unit, onCancel: () -> Unit) {
    Column(modifier.fillMaxSize().padding(18.dp)) {
        Text("ارسال فایل", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Text("فایل‌ها را انتخاب کن و QR گوشی دریافت‌کننده را اسکن کن.", color = Muted, fontSize = 12.sp)
        Spacer(Modifier.height(16.dp))
        Button(onClick = onPick, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = Panel2), shape = RoundedCornerShape(16.dp)) { Icon(Icons.Default.FolderOpen, null); Spacer(Modifier.width(8.dp)); Text("انتخاب فایل از گوشی") }
        val knownTotal = files.filter { it.size >= 0L }.sumOf { it.size }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("صف ارسال: ${files.size} فایل", color = Color.White, fontWeight = FontWeight.SemiBold)
                Text("حجم فایل‌های قابل‌اندازه‌گیری: ${formatSize(knownTotal)}", color = Muted, fontSize = 10.sp)
            }
            TextButton(onClick = onClear, enabled = files.isNotEmpty() && !sending) { Text("پاک‌کردن صف", color = Color(0xFFFF7188)) }
        }
        if (files.isEmpty()) Text("هنوز فایلی انتخاب نشده است.", color = Muted, fontSize = 11.sp)
        files.take(5).forEachIndexed { index, file ->
            Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                Row(Modifier.fillMaxWidth().padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.InsertDriveFile, null, tint = Blue, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(file.name, color = Color.White, fontSize = 11.sp, maxLines = 1)
                        Text(formatSize(file.size), color = Muted, fontSize = 10.sp)
                    }
                    IconButton(onClick = { onRemove(index) }, enabled = !sending) { Icon(Icons.Default.Close, "حذف از صف", tint = Color(0xFFFF7188)) }
                }
            }
        }
        if (files.size > 5) Text("${files.size - 5} فایل دیگر در صف هستند.", color = Muted, fontSize = 10.sp)
        Spacer(Modifier.height(16.dp))
        Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Default.QrCodeScanner, null, tint = Blue, modifier = Modifier.size(38.dp))
                Spacer(Modifier.height(8.dp))
                Text("اتصال به گیرنده", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Text(if (ip.isNotBlank() && pin.length == 6) "گوشی دریافت‌کننده شناسایی شد" else "برای اتصال، QR صفحه دریافت را اسکن کن.", color = if (ip.isNotBlank() && pin.length == 6) Color(0xFF9BE7B0) else Muted, fontSize = 11.sp)
                if (ip.isNotBlank() && pin.length == 6) Text("اتصال امن محلی آماده است", color = Blue, fontSize = 11.sp)
                Spacer(Modifier.height(12.dp))
                OutlinedButton(onClick = onScanQr, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) { Icon(Icons.Default.QrCodeScanner, null); Spacer(Modifier.width(8.dp)); Text("اسکن QR گوشی دریافت‌کننده") }
            }
        }
        Spacer(Modifier.height(14.dp))
        Button(onClick = onSend, enabled = !sending && files.isNotEmpty() && ip.isNotBlank() && pin.length == 6, modifier = Modifier.fillMaxWidth().height(52.dp), colors = ButtonDefaults.buttonColors(containerColor = Purple), shape = RoundedCornerShape(16.dp)) { Icon(Icons.Default.Send, null); Spacer(Modifier.width(8.dp)); Text(if (sending) "در حال ارسال..." else "شروع ارسال") }
        if (sending || progress > 0f) { Spacer(Modifier.height(12.dp)); LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth(), color = Blue); Text("${(progress * 100).toInt()}٪", color = Muted, modifier = Modifier.align(Alignment.End)) }
        if (sending) { Spacer(Modifier.height(8.dp)); OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFFF7188))) { Icon(Icons.Default.Cancel, null); Spacer(Modifier.width(6.dp)); Text("لغو انتقال فعال") } }
        Spacer(Modifier.height(14.dp)); StatusCard(status)
    }
}

@Composable
private fun ReceivePage(modifier: Modifier, receiverOn: Boolean, ip: String, pin: String, status: String, progress: Float, onToggle: () -> Unit) {
    Column(modifier.fillMaxSize().padding(18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("دریافت فایل", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.fillMaxWidth())
        Text("برای دریافت، این صفحه را باز نگه دار و QR را به فرستنده نشان بده.", color = Muted, fontSize = 12.sp, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(18.dp))
        Card(shape = RoundedCornerShape(26.dp), colors = CardDefaults.cardColors(containerColor = Panel), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Default.Wifi, null, tint = Blue, modifier = Modifier.size(42.dp))
                Spacer(Modifier.height(10.dp))
                Text(if (receiverOn) "آماده دریافت" else "دریافت خاموش است", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 19.sp)
                if (receiverOn) {
                    Spacer(Modifier.height(14.dp))
                    // The receiver QR is generated automatically as soon as the local server is ready.
                    ConnectionQr(ip, pin, Build.MODEL.ifBlank { "گوشی دریافت‌کننده" })
                    Spacer(Modifier.height(10.dp))
                    Text("اسکن این کد با گوشی فرستنده", color = Color(0xFF9BE7B0), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(8.dp))
                    Text("می‌توانی از Wi‑Fi مشترک، هات‌اسپات یا اتصال مستقیم Wi‑Fi Direct استفاده کنی.", color = Muted, fontSize = 11.sp, textAlign = TextAlign.Center)
                    if (ip.isNotBlank()) Text("شبکه محلی آماده است", color = Blue, fontSize = 11.sp)
                } else {
                    Text("با فعال‌کردن دریافت، QR اتصال به‌صورت خودکار ساخته می‌شود.", color = Muted, fontSize = 12.sp, textAlign = TextAlign.Center)
                }
                Spacer(Modifier.height(18.dp))
                Button(onClick = onToggle, modifier = Modifier.fillMaxWidth().height(50.dp), colors = ButtonDefaults.buttonColors(containerColor = if (receiverOn) Color(0xFF9B344B) else Purple), shape = RoundedCornerShape(15.dp)) { Text(if (receiverOn) "توقف دریافت" else "فعال‌کردن دریافت و ساخت QR") }
            }
        }
        Spacer(Modifier.height(16.dp)); StatusCard(status)
        if (progress > 0f) { Spacer(Modifier.height(10.dp)); LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth(), color = Blue) }
    }
}

@Composable
private fun ConnectionOptionsPage(modifier: Modifier, onScanQr: () -> Unit, onFindPhone: () -> Unit) {
    Column(modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Text("اتصال دستگاه‌ها", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Text("برای انتقال مستقیم، یکی از دو روش زیر را انتخاب کن. به اینترنت یا مودم مشترک نیاز نیست.", color = Muted, fontSize = 13.sp)
        Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(Icons.Default.QrCodeScanner, null, tint = Purple, modifier = Modifier.size(42.dp))
                Text("اسکن QR", color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                Text("QR گوشی دریافت‌کننده را با این گوشی اسکن کن.", color = Muted, fontSize = 12.sp, textAlign = TextAlign.Center)
                Button(onClick = onScanQr, modifier = Modifier.fillMaxWidth().height(54.dp), colors = ButtonDefaults.buttonColors(containerColor = Purple), shape = RoundedCornerShape(15.dp)) {
                    Icon(Icons.Default.QrCodeScanner, null); Spacer(Modifier.width(8.dp)); Text("اسکن کد QR")
                }
            }
        }
        Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(Icons.Default.Wifi, null, tint = Blue, modifier = Modifier.size(42.dp))
                Text("یافتن گوشی دیگر", color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                Text("گوشی دریافت‌کننده با Wi‑Fi Direct پیدا می‌شود.", color = Muted, fontSize = 12.sp, textAlign = TextAlign.Center)
                Button(onClick = onFindPhone, modifier = Modifier.fillMaxWidth().height(54.dp), colors = ButtonDefaults.buttonColors(containerColor = Blue), shape = RoundedCornerShape(15.dp)) {
                    Icon(Icons.Default.Search, null); Spacer(Modifier.width(8.dp)); Text("یافتن گوشی دیگر")
                }
            }
        }
    }
}

@Composable
private fun NearbySearchPage(
    modifier: Modifier, peers: List<WifiP2pDevice>, status: String, selectedName: String,
    onRefresh: () -> Unit, onConnect: (WifiP2pDevice) -> Unit, onScanQr: () -> Unit, onBack: () -> Unit
) {
    Column(modifier.fillMaxSize().padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "بازگشت", tint = Color.White) }
            Text("یافتن گوشی دیگر", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        }
        Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(22.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Default.Wifi, null, tint = Blue, modifier = Modifier.size(48.dp))
                Spacer(Modifier.height(10.dp))
                Text(if (peers.isEmpty()) "در حال جست‌وجوی گوشی‌ها…" else "گوشی‌های پیدا‌شده", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Text("هر دو گوشی باید Wi‑Fi و قابلیت Wi‑Fi Direct را روشن داشته باشند.", color = Muted, fontSize = 12.sp, textAlign = TextAlign.Center)
                Spacer(Modifier.height(12.dp))
                OutlinedButton(onClick = onRefresh, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Default.Refresh, null); Spacer(Modifier.width(7.dp)); Text("جست‌وجوی دوباره") }
            }
        }
        if (peers.isEmpty()) {
            Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(color = Blue)
                    Spacer(Modifier.height(10.dp))
                    Text("منتظر پیدا شدن گوشی دریافت‌کننده هستیم", color = Muted, fontSize = 12.sp)
                }
            }
        } else {
            Text("برای اتصال، گوشی دریافت‌کننده را انتخاب کن:", color = Muted, fontSize = 12.sp)
            peers.forEach { device ->
                Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().clickable { onConnect(device) }) {
                    Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.PhoneAndroid, null, tint = Blue, modifier = Modifier.size(28.dp))
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(device.deviceName.ifBlank { "گوشی ناشناس" }, color = Color.White, fontWeight = FontWeight.Bold)
                            Text(if (device.status == WifiP2pDevice.AVAILABLE) "آماده اتصال" else "دستگاه نزدیک ShareBox", color = Muted, fontSize = 11.sp)
                        }
                        Text("انتخاب", color = Blue, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
        if (selectedName.isNotBlank()) Text("گوشی انتخاب‌شده: $selectedName", color = Color(0xFF9BE7B0), fontWeight = FontWeight.SemiBold)
        Text(status, color = Muted, fontSize = 12.sp)
        OutlinedButton(onClick = onScanQr, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Default.QrCodeScanner, null); Spacer(Modifier.width(8.dp)); Text("یا اسکن QR گیرنده") }
    }
}

@Composable
private fun SendSelectionPage(
    modifier: Modifier, apps: List<InstalledApp>, loading: Boolean, selectedApps: List<InstalledApp>, fileCount: Int,
    onRefresh: () -> Unit, onToggleApp: (InstalledApp) -> Unit, onPickFiles: () -> Unit, onConfirm: () -> Unit
) {
    var section by remember { mutableIntStateOf(0) }
    val context = LocalContext.current
    Column(modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 10.dp)) {
        Text("انتخاب موارد ارسالی", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Text("برنامه‌ها و فایل‌ها را انتخاب کن؛ سپس تأیید را بزن.", color = Muted, fontSize = 12.sp)
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            FilterChip(selected = section == 0, onClick = { section = 0 }, label = { Text("برنامه‌ها") })
            FilterChip(selected = section == 1, onClick = { section = 1 }, label = { Text("فایل‌ها") })
        }
        if (section == 0) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("انتخاب‌شده: ${selectedApps.size}", color = Color.White, modifier = Modifier.weight(1f))
                TextButton(onClick = onRefresh) { Text("به‌روزرسانی") }
            }
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Blue)
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                items(apps, key = { it.packageName }) { app ->
                    val checked = selectedApps.any { it.packageName == app.packageName }
                    Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(14.dp)) {
                        Row(Modifier.fillMaxWidth().clickable { onToggleApp(app) }.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            val appIcon = remember(app.packageName) {
                                runCatching { context.packageManager.getApplicationIcon(app.packageName).toBitmap(96, 96).asImageBitmap() }.getOrNull()
                            }
                            if (appIcon != null) {
                                Image(bitmap = appIcon, contentDescription = app.label, modifier = Modifier.size(42.dp).clip(RoundedCornerShape(9.dp)))
                            } else {
                                Icon(Icons.Default.Android, null, tint = Color(0xFF8FE3A4), modifier = Modifier.size(42.dp))
                            }
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(app.label, color = Color.White, fontSize = 13.sp)
                                Text(app.packageName, color = Muted, fontSize = 9.sp, maxLines = 1)
                            }
                            Checkbox(checked = checked, onCheckedChange = { onToggleApp(app) })
                        }
                    }
                }
            }
        } else {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(18.dp)) {
                    Column(Modifier.fillMaxWidth().padding(18.dp)) {
                        Icon(Icons.Default.FolderOpen, null, tint = Blue, modifier = Modifier.size(34.dp))
                        Spacer(Modifier.height(8.dp))
                        Text("$fileCount فایل انتخاب شده", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        Text("می‌توانی چند فایل را از حافظه گوشی انتخاب کنی.", color = Muted, fontSize = 11.sp)
                        Spacer(Modifier.height(12.dp))
                        Button(onClick = onPickFiles, modifier = Modifier.fillMaxWidth()) { Text("انتخاب فایل‌ها") }
                    }
                }
            }
        }
        Button(onClick = onConfirm, modifier = Modifier.fillMaxWidth().height(54.dp), colors = ButtonDefaults.buttonColors(containerColor = Purple), shape = RoundedCornerShape(16.dp)) {
            Icon(Icons.Default.CheckCircle, null); Spacer(Modifier.width(8.dp)); Text("تأیید و ادامه به اسکن")
        }
    }
}

@Composable
private fun SettingsPage(modifier: Modifier, status: String, onHelp: () -> Unit) {
    Column(modifier.fillMaxSize().padding(20.dp)) {
        Text("تنظیمات ShareBox", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(16.dp))
        Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(16.dp)) {
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                Text("اتصال و شبکه", color = Color.White, fontWeight = FontWeight.Bold)
                Text("برای انتقال محلی، هر دو گوشی باید در یک شبکه باشند یا از Wi-Fi Direct استفاده کنند.", color = Muted, fontSize = 12.sp)
                TextButton(onClick = onHelp) { Text("راهنمای اتصال") }
            }
        }
        Spacer(Modifier.height(10.dp))
        Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(16.dp)) {
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                Text("درباره برنامه", color = Color.White, fontWeight = FontWeight.Bold)
                Text("ShareBox • نسخه 2.7 UI Update", color = Muted, fontSize = 12.sp)
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(status, color = Muted, fontSize = 11.sp)
    }
}

@Composable
private fun AppsPage(modifier: Modifier, apps: List<InstalledApp>, loading: Boolean, onRefresh: () -> Unit, onSendApk: (InstalledApp) -> Unit) {
    Column(modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Text("برنامه‌های نصب‌شده", color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.Bold); Text("برای ارسال، فایل APK برنامه ساخته می‌شود.", color = Muted, fontSize = 11.sp) }
            IconButton(onClick = onRefresh) { Icon(Icons.Default.Refresh, "به‌روزرسانی", tint = Blue) }
        }
        if (loading) LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = Blue)
        if (!loading && apps.isEmpty()) Text("برنامه‌ای پیدا نشد. دکمه به‌روزرسانی را بزن.", color = Muted, modifier = Modifier.padding(16.dp))
        LazyColumn(contentPadding = PaddingValues(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(apps, key = { it.packageName }) { app ->
                Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = Panel)) {
                    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(42.dp).clip(RoundedCornerShape(13.dp)).background(Panel2), contentAlignment = Alignment.Center) { Icon(Icons.Default.Android, null, tint = Color(0xFF9BE7B0)) }
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) { Text(app.label, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 13.sp); Text(app.packageName, color = Muted, fontSize = 9.sp, maxLines = 1) }
                        TextButton(onClick = { onSendApk(app) }) { Text("آماده‌سازی APK", color = Blue, fontSize = 10.sp) }
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryPage(modifier: Modifier, history: List<String>, onClear: () -> Unit) {
    Column(modifier.fillMaxSize().padding(18.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) { Text("تاریخچه انتقال", color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f)); TextButton(onClick = onClear) { Text("پاک‌کردن", color = Blue) } }
        if (history.isEmpty()) Text("هنوز انتقالی ثبت نشده است.", color = Muted, modifier = Modifier.padding(top = 20.dp))
        else LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) { items(history) { item -> Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(14.dp)) { Text(item, color = Color.White, modifier = Modifier.fillMaxWidth().padding(14.dp), fontSize = 12.sp) } } }
    }
}


@Composable
private fun FeatureCenterPage(
    modifier: Modifier,
    onSend: () -> Unit,
    onReceive: () -> Unit,
    onConnect: () -> Unit,
    onApps: () -> Unit,
    onFiles: () -> Unit,
    onHistory: () -> Unit
) {
    Column(modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Spacer(Modifier.height(8.dp))
        Text("مرکز امکانات ShareBox", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold)
        Text("ابزارهای انتقال، اتصال و مدیریت فایل در یک نگاه", color = Muted, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp, bottom = 14.dp))
        Card(
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = Panel),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(Modifier.fillMaxWidth().background(Brush.horizontalGradient(listOf(Color(0xFF27134B), Color(0xFF10294A)))).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(48.dp).clip(RoundedCornerShape(15.dp)).background(Brush.linearGradient(listOf(Purple, Blue))), contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.Apps, null, tint = Color.White, modifier = Modifier.size(27.dp))
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("اشتراک‌گذاری هوشمند", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    Text("بدون نیاز به اینترنت؛ با اتصال محلی و ابزارهای ShareBox", color = Color(0xFFD8D2EA), fontSize = 10.sp)
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        Text("اتصال و انتقال", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
        Spacer(Modifier.height(8.dp))
        FeatureActionCard(Icons.Default.Wifi, Blue, "اتصال نزدیک و Wi‑Fi Direct", "جست‌وجوی دستگاه‌های اطراف و مدیریت اتصال مستقیم", "رفتن به اتصال", onConnect)
        FeatureActionCard(Icons.Default.QrCode2, Purple, "اتصال با QR و کد", "اسکن کد اتصال برای آماده‌سازی ارسال به گیرنده", "اسکن یا اتصال", onConnect)
        FeatureActionCard(Icons.Default.Lock, Color(0xFF35C98A), "انتقال رمزنگاری‌شده", "کانال انتقال امن با تبادل کلید و بررسی صحت فایل", "شروع ارسال امن", onSend)
        FeatureActionCard(Icons.Default.Sync, Color(0xFFFFB74D), "انتقال چندفایلی و ادامه‌پذیر", "ارسال دسته‌ای فایل‌ها و نمایش روند انتقال", "انتخاب فایل‌ها", onSend)
        Spacer(Modifier.height(12.dp))
        Text("مدیریت و ابزارها", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
        Spacer(Modifier.height(8.dp))
        FeatureActionCard(Icons.Default.Folder, Blue, "مدیریت فایل‌های دریافتی", "مشاهده، بازکردن، اشتراک‌گذاری و حذف فایل‌ها", "مشاهده فایل‌ها", onFiles)
        FeatureActionCard(Icons.Default.Android, Color(0xFF83D89A), "اشتراک‌گذاری برنامه‌ها", "آماده‌سازی مجموعه APK و فایل‌های Split در صورت دسترسی", "برنامه‌ها", onApps)
        FeatureActionCard(Icons.Default.History, Purple, "گزارش و تاریخچه انتقال", "دسترسی سریع به سوابق ارسال و دریافت", "مشاهده تاریخچه", onHistory)
        FeatureActionCard(Icons.Default.Download, Color(0xFF4FC3F7), "دریافت فایل", "فعال‌کردن حالت دریافت و نمایش QR برای فرستنده", "فعال‌سازی دریافت", onReceive)
        Spacer(Modifier.height(18.dp))
    }
}

@Composable
private fun FeatureActionCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    tint: Color,
    title: String,
    description: String,
    actionLabel: String,
    onClick: () -> Unit
) {
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = Panel)
    ) {
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(42.dp).clip(RoundedCornerShape(13.dp)).background(tint.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = tint, modifier = Modifier.size(23.dp))
            }
            Spacer(Modifier.width(11.dp))
            Column(Modifier.weight(1f)) {
                Text(title, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                Text(description, color = Muted, fontSize = 10.sp, lineHeight = 14.sp)
            }
            Spacer(Modifier.width(6.dp))
            Icon(Icons.Default.ChevronRight, actionLabel, tint = tint)
        }
    }
}


@Composable
private fun ReceivedFilesPage(modifier: Modifier, context: Context) {
    var files by remember { mutableStateOf(emptyList<ReceivedFile>()) }
    var pending by remember { mutableStateOf(emptyList<PendingTransfer>()) }
    var message by remember { mutableStateOf("فایل‌های دریافتی و انتقال‌های نیمه‌تمام اینجا نمایش داده می‌شوند.") }
    fun refresh() {
        val found = mutableListOf<ReceivedFile>()
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                val projection = arrayOf(MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME, MediaStore.Downloads.SIZE, MediaStore.Downloads.MIME_TYPE)
                context.contentResolver.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, projection, null, null, "${MediaStore.Downloads.DATE_ADDED} DESC")?.use { c ->
                    val idCol = c.getColumnIndexOrThrow(MediaStore.Downloads._ID)
                    val nameCol = c.getColumnIndexOrThrow(MediaStore.Downloads.DISPLAY_NAME)
                    val sizeCol = c.getColumnIndexOrThrow(MediaStore.Downloads.SIZE)
                    val mimeCol = c.getColumnIndexOrThrow(MediaStore.Downloads.MIME_TYPE)
                    while (c.moveToNext()) {
                        val name = c.getString(nameCol) ?: "فایل"
                        val id = c.getLong(idCol)
                        val uri = Uri.withAppendedPath(MediaStore.Downloads.EXTERNAL_CONTENT_URI, id.toString())
                        found.add(ReceivedFile(uri, name, if (c.isNull(sizeCol)) 0L else c.getLong(sizeCol), c.getString(mimeCol) ?: "application/octet-stream"))
                    }
                }
            }
            files = found
            val dir = File(context.filesDir, "resumable-transfers")
            pending = dir.listFiles { f -> f.isFile && f.name.endsWith(".part") }?.mapNotNull { part ->
                val id = part.name.removeSuffix(".part")
                val meta = File(dir, "$id.meta")
                if (!meta.exists()) PendingTransfer(id, "انتقال قدیمی", part.length(), -1L)
                else try {
                    val props = java.util.Properties()
                    meta.inputStream().use { props.load(it) }
                    PendingTransfer(id, props.getProperty("name", "فایل نیمه‌تمام"), part.length(), props.getProperty("size", "-1").toLongOrNull() ?: -1L)
                } catch (_: Exception) { PendingTransfer(id, "انتقال بازیابی‌نشده", part.length(), -1L) }
            }?.sortedByDescending { it.received } ?: emptyList()
            message = "${found.size} فایل کامل و ${pending.size} انتقال نیمه‌تمام پیدا شد. برای ادامه، فرستنده باید همان فایل را دوباره ارسال کند."
        } catch (e: Exception) { message = "خواندن فهرست فایل‌ها ممکن نشد: ${e.message ?: "خطا"}" }
    }
    LaunchedEffect(Unit) { refresh() }
    Column(modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("مدیریت فایل‌های دریافتی", color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.Bold)
                Text("فایل‌های کامل و انتقال‌های قابل‌بازیابی", color = Muted, fontSize = 11.sp)
            }
            IconButton(onClick = { refresh() }) { Icon(Icons.Default.Refresh, "تازه‌سازی", tint = Blue) }
        }
        Text(message, color = Muted, fontSize = 11.sp, modifier = Modifier.padding(vertical = 8.dp))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
            if (pending.isNotEmpty()) {
                item { Text("انتقال‌های نیمه‌تمام", color = Color(0xFFFFC66D), fontWeight = FontWeight.Bold, fontSize = 14.sp) }
                items(pending, key = { "pending-${it.id}" }) { item ->
                    Card(colors = CardDefaults.cardColors(containerColor = Panel2), shape = RoundedCornerShape(16.dp)) {
                        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.History, null, tint = Color(0xFFFFC66D), modifier = Modifier.size(26.dp))
                            Spacer(Modifier.width(9.dp))
                            Column(Modifier.weight(1f)) {
                                Text(item.name, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                Text("دریافت‌شده ${formatSize(item.received)} از ${formatSize(item.total)}", color = Muted, fontSize = 10.sp)
                                if (item.total > 0L) LinearProgressIndicator(progress = { (item.received.toFloat() / item.total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth().padding(top = 5.dp), color = Blue)
                            }
                            IconButton(onClick = {
                                val dir = File(context.filesDir, "resumable-transfers")
                                File(dir, "${item.id}.part").delete()
                                File(dir, "${item.id}.meta").delete()
                                refresh()
                            }) { Icon(Icons.Default.DeleteOutline, "حذف انتقال نیمه‌تمام", tint = Color(0xFFFF7188)) }
                        }
                    }
                }
                item { Text("فایل‌های کامل", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp)) }
            }
            items(files, key = { it.uri.toString() }) { file ->
                Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(16.dp)) {
                    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.InsertDriveFile, null, tint = Blue, modifier = Modifier.size(28.dp))
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(file.name, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                            Text(formatSize(file.size), color = Muted, fontSize = 10.sp)
                        }
                        IconButton(onClick = {
                            try { context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(file.uri, file.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
                            catch (_: Exception) { message = "برنامه‌ای برای بازکردن این فایل پیدا نشد." }
                        }) { Icon(Icons.Default.OpenInNew, "بازکردن", tint = Blue) }
                        IconButton(onClick = {
                            try { context.contentResolver.delete(file.uri, null, null); refresh() }
                            catch (e: Exception) { message = "حذف فایل ممکن نشد: ${e.message ?: "خطا"}" }
                        }) { Icon(Icons.Default.DeleteOutline, "حذف", tint = Color(0xFFFF7188)) }
                        IconButton(onClick = {
                            val share = Intent(Intent.ACTION_SEND).setType(file.mime).putExtra(Intent.EXTRA_STREAM, file.uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            context.startActivity(Intent.createChooser(share, "اشتراک‌گذاری فایل"))
                        }) { Icon(Icons.Default.Share, "اشتراک‌گذاری", tint = Purple) }
                    }
                }
            }
            if (files.isEmpty() && pending.isEmpty()) item { Text("هنوز فایلی دریافت نشده است.", color = Muted, fontSize = 12.sp) }
        }
    }
}

@Composable
private fun AdPlaceholder() {
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 5.dp),
        shape = RoundedCornerShape(13.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF171426))
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Campaign, contentDescription = null, tint = Blue)
            Spacer(Modifier.width(9.dp))
            Column(Modifier.weight(1f)) {
                Text("فضای تبلیغات ShareBox", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                Text("جایگاه آماده اتصال به شبکه تبلیغاتی", color = Muted, fontSize = 9.sp)
            }
            Text("AD", color = Blue, fontSize = 10.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun ConnectionQr(ip: String, pin: String, deviceName: String) {
    val payload = remember(ip, pin, deviceName) {
        Uri.Builder().scheme("sharebox").authority("connect")
            .appendQueryParameter("ip", ip)
            .appendQueryParameter("port", PORT.toString())
            .appendQueryParameter("pin", pin)
            .appendQueryParameter("device", deviceName)
            .build().toString()
    }
    val bitmap = remember(payload) { if (pin.length == 6) createQrBitmap(payload) else null }
    if (bitmap != null) {
        Image(bitmap = bitmap.asImageBitmap(), contentDescription = "QR اتصال ShareBox", modifier = Modifier.size(164.dp).clip(RoundedCornerShape(12.dp)).background(Color.White).padding(7.dp))
    } else {
        Text("QR پس از آماده‌شدن اتصال نمایش داده می‌شود", color = Muted, fontSize = 10.sp)
    }
}

private fun createQrBitmap(value: String): Bitmap? {
    return try {
        val hints = mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 1)
        val matrix = QRCodeWriter().encode(value, BarcodeFormat.QR_CODE, 360, 360, hints)
        Bitmap.createBitmap(360, 360, Bitmap.Config.ARGB_8888).also { bitmap ->
            for (x in 0 until 360) for (y in 0 until 360) bitmap.setPixel(x, y, if (matrix[x, y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
        }
    } catch (_: Exception) { null }
}

@Composable
private fun StatusCard(status: String) {
    Card(colors = CardDefaults.cardColors(containerColor = Panel2), shape = RoundedCornerShape(17.dp), modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) { Icon(Icons.Default.Info, null, tint = Blue); Spacer(Modifier.width(9.dp)); Text(status, color = Color.White, fontSize = 11.sp) }
    }
}

@Suppress("DEPRECATION")
private fun installedLauncherApps(context: Context): List<InstalledApp> {
    val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    return context.packageManager.queryIntentActivities(intent, 0)
        .mapNotNull { resolve ->
            val info = resolve.activityInfo?.applicationInfo ?: return@mapNotNull null
            if (info.packageName == context.packageName) return@mapNotNull null
            val source = info.sourceDir ?: return@mapNotNull null
            val paths = listOf(source) + (info.splitSourceDirs?.toList() ?: emptyList())
            InstalledApp(resolve.loadLabel(context.packageManager).toString(), info.packageName, paths)
        }
        .distinctBy { it.packageName }
        .sortedBy { it.label.lowercase(Locale.ROOT) }
}

private fun newPin(): String = (100000 + SecureRandom().nextInt(900000)).toString()

/**
 * Android may keep cellular or the ordinary Wi-Fi network as the process default even
 * after a Wi-Fi Direct group has formed. Bind each outgoing P2P socket to the network
 * whose interface is p2p-* so invitations and file bytes use the direct link.
 * If no P2P network is published (for example, ordinary LAN mode), keep the default
 * routing behavior unchanged.
 */
private fun bindToWifiDirectNetwork(context: Context, socket: Socket, host: String) {
    try {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val hostPrefix = host.split('.').take(3).joinToString(".")
        val candidates = manager.allNetworks.mapNotNull { network ->
            val properties = manager.getLinkProperties(network) ?: return@mapNotNull null
            val iface = properties.interfaceName.orEmpty()
            if (!iface.contains("p2p", ignoreCase = true)) return@mapNotNull null
            network to properties
        }
        val selected = candidates.firstOrNull { (_, properties) ->
            hostPrefix.isNotBlank() && properties.linkAddresses.any { address ->
                address.address is Inet4Address && address.address.hostAddress.startsWith("$hostPrefix.")
            }
        } ?: candidates.firstOrNull()
        selected?.first?.bindSocket(socket)
    } catch (_: Exception) {
        // Let the normal connect attempt report the useful network error and retry.
    }
}

private fun localIp(context: Context): String? {
    // First use Android's active Wi-Fi network information.
    try {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val net = cm.activeNetwork
        val capabilities = net?.let { cm.getNetworkCapabilities(it) }
        if (net != null && capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) {
            val lp: LinkProperties? = cm.getLinkProperties(net)
            val address = lp?.linkAddresses?.firstOrNull { it.address is Inet4Address && !it.address.isLoopbackAddress }?.address?.hostAddress
            if (!address.isNullOrBlank()) return address
        }
    } catch (_: Exception) { /* Try interface enumeration below. */ }
    // Some Android hotspot configurations do not expose the address through the active network.
    return try {
        java.net.NetworkInterface.getNetworkInterfaces()?.toList()
            ?.sortedByDescending { it.name.startsWith("p2p", ignoreCase = true) }
            ?.asSequence()?.filter { it.isUp && !it.isLoopback }
            ?.flatMap { it.inetAddresses.toList().asSequence() }
            ?.filterIsInstance<Inet4Address>()
            ?.firstOrNull { it.isSiteLocalAddress && !it.isLoopbackAddress }
            ?.hostAddress
    } catch (_: Exception) { null }
}

private fun displayName(context: Context, uri: Uri): String = try {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else "ShareBox-file" } ?: "ShareBox-file"
} catch (_: Exception) { "ShareBox-file" }
private fun fileSize(context: Context, uri: Uri): Long = try {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else -1L } ?: -1L
} catch (_: Exception) { -1L }
private fun formatSize(bytes: Long): String = if (bytes < 0) "اندازه نامشخص" else String.format(Locale.US, "%.1f MB", bytes / 1048576.0)

private fun startTransferForeground(context: Context, title: String) {
    if (Build.VERSION.SDK_INT >= 33 && context is ComponentActivity &&
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
        context.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 454)
    }
    val intent = Intent(context, TransferForegroundService::class.java)
        .setAction(TransferForegroundService.ACTION_START)
        .putExtra(TransferForegroundService.EXTRA_TITLE, title)
    androidx.core.content.ContextCompat.startForegroundService(context, intent)
}

private fun stopTransferForeground(context: Context) {
    try { context.stopService(Intent(context, TransferForegroundService::class.java)) } catch (_: Exception) { }
}

private const val TRANSFER_CHUNK_SIZE = 1024 * 1024

private suspend fun sendBatch(context: Context, files: List<PickedFile>, host: String, pin: String, activeSocket: java.util.concurrent.atomic.AtomicReference<Socket?>, onProgress: (Float) -> Unit) = withContext(Dispatchers.IO) {
    var socket: Socket? = null
    var lastConnectError: Exception? = null
    try {
        // Receiver may finish binding its TCP listener a moment after Wi-Fi Direct
        // reports the group. Retry briefly instead of failing on this race.
        repeat(20) {
            if (socket == null) {
                val attempt = Socket()
                activeSocket.set(attempt)
                try {
                    bindToWifiDirectNetwork(context, attempt, host)
                    attempt.connect(java.net.InetSocketAddress(host, PORT), 2000)
                    socket = attempt
                } catch (e: Exception) {
                    lastConnectError = e
                    activeSocket.compareAndSet(attempt, null)
                    try { attempt.close() } catch (_: Exception) {}
                    kotlinx.coroutines.delay(350)
                }
            }
        }
        val connectedSocket = socket ?: throw (lastConnectError ?: java.net.ConnectException("اتصال به گیرنده برقرار نشد"))
        connectedSocket.soTimeout = 120000
        connectedSocket.tcpNoDelay = true
        connectedSocket.keepAlive = true
        val out = DataOutputStream(connectedSocket.getOutputStream())
        val input = DataInputStream(connectedSocket.getInputStream())
        val salt = ByteArray(16)
        val challenge = ByteArray(32)
        input.readFully(salt)
        input.readFully(challenge)
        val serverPublicLength = input.readInt()
        if (serverPublicLength !in 64..256) throw SecurityException("کلید مقصد نامعتبر است")
        val serverPublicBytes = ByteArray(serverPublicLength)
        input.readFully(serverPublicBytes)
        val clientKeyPair = createEphemeralKeyPair()
        val sharedSecret = agreeSharedSecret(clientKeyPair, decodeEcPublicKey(serverPublicBytes))
        val keys = deriveTransferKeys(pin, salt, sharedSecret)
        val clientPublicBytes = clientKeyPair.public.encoded
        out.writeInt(clientPublicBytes.size)
        out.write(clientPublicBytes)
        out.write(createChallengeResponse(keys.authKey, challenge))
        out.flush()
        if (!input.readBoolean()) throw SecurityException("کد اتصال اشتباه است")

        out.writeInt(files.size)
        out.flush()
        val sizes = files.map { file ->
            if (file.size >= 0) file.size else context.contentResolver.openAssetFileDescriptor(file.uri, "r")?.use { it.length } ?: -1L
        }
        if (sizes.any { it < 0L || it > 20_000_000_000L }) throw IllegalStateException("اندازه یکی از فایل‌ها مشخص نیست یا بیش از حد مجاز است")
        val total = sizes.sum().coerceAtLeast(1L)
        val contentHashes = files.mapIndexed { index, file -> sha256ContentUri(context, file.uri, sizes[index]) }
        var sentAll = 0L
        val chunkRandom = SecureRandom()

        files.forEachIndexed { fileIndex, file ->
            val size = sizes[fileIndex]
            val contentHash = contentHashes[fileIndex]
            val transferId = MessageDigest.getInstance("SHA-256")
                .digest("${file.uri}|${file.name}|$size|${contentHash.joinToString("") { "%02x".format(it) }}".toByteArray(Charsets.UTF_8))
                .take(16).joinToString("") { "%02x".format(it) }
            out.writeUTF(transferId)
            out.writeUTF(file.name.take(180))
            out.writeLong(size)
            out.write(contentHash)
            out.flush()
            val offset = input.readLong()
            if (offset < 0L || offset > size || (offset != size && offset % TRANSFER_CHUNK_SIZE != 0L)) {
                throw IllegalStateException("نقطه ادامه انتقال در گوشی مقصد معتبر نیست")
            }
            sentAll += offset
            onProgress((sentAll.toFloat() / total).coerceIn(0f, 1f))

            val stream = context.contentResolver.openInputStream(file.uri)
                ?: throw IllegalStateException("خواندن ${file.name} ممکن نیست")
            stream.use { source ->
                skipInputFully(source, offset)
                var position = offset
                while (position < size) {
                    val wanted = minOf(TRANSFER_CHUNK_SIZE.toLong(), size - position).toInt()
                    val plain = ByteArray(wanted)
                    var filled = 0
                    while (filled < wanted) {
                        val n = source.read(plain, filled, wanted - filled)
                        if (n < 0) throw IllegalStateException("فایل هنگام ارسال کوتاه‌تر از اندازه اعلام‌شده بود")
                        filled += n
                    }
                    val chunkIndex = position / TRANSFER_CHUNK_SIZE
                    val iv = ByteArray(12).also { chunkRandom.nextBytes(it) }
                    val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                        init(Cipher.ENCRYPT_MODE, keys.aesKey, GCMParameterSpec(128, iv))
                        updateAAD("$transferId:$chunkIndex:$position:$wanted".toByteArray(Charsets.UTF_8))
                    }
                    val encrypted = cipher.doFinal(plain)
                    out.writeLong(position)
                    out.writeInt(wanted)
                    out.write(iv)
                    out.writeInt(encrypted.size)
                    out.write(encrypted)
                    out.flush()
                    val acknowledged = input.readLong()
                    if (acknowledged != position + wanted) throw IllegalStateException("تأیید دریافت قطعه نامعتبر است")
                    position = acknowledged
                    sentAll += wanted
                    onProgress((sentAll.toFloat() / total).coerceIn(0f, 1f))
                }
            }
            out.writeLong(-1L) // end-of-file marker; receiver finalizes the persisted partial file.
            out.flush()
            if (!input.readBoolean()) throw IllegalStateException("گوشی مقصد نتوانست فایل را نهایی کند")
        }
    } finally {
        socket?.let { activeSocket.compareAndSet(it, null); try { it.close() } catch (_: Exception) {} }
    }
}


private suspend fun sendBatchAsServer(
    context: Context,
    files: List<PickedFile>,
    socket: Socket,
    pin: String,
    activeSocket: java.util.concurrent.atomic.AtomicReference<Socket?>,
    onProgress: (Float) -> Unit
) = withContext(Dispatchers.IO) {
    activeSocket.set(socket)
    try {
        socket.soTimeout = 120000
        socket.tcpNoDelay = true
        socket.keepAlive = true
        val out = DataOutputStream(socket.getOutputStream())
        val input = DataInputStream(socket.getInputStream())
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val challenge = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val serverKeyPair = createEphemeralKeyPair()
        out.write(salt)
        out.write(challenge)
        out.writeInt(serverKeyPair.public.encoded.size)
        out.write(serverKeyPair.public.encoded)
        out.flush()
        val clientPublicLength = input.readInt()
        if (clientPublicLength !in 64..256) throw SecurityException("کلید گوشی دریافت‌کننده نامعتبر است")
        val clientPublicBytes = ByteArray(clientPublicLength)
        input.readFully(clientPublicBytes)
        val keys = deriveTransferKeys(pin, salt, agreeSharedSecret(serverKeyPair, decodeEcPublicKey(clientPublicBytes)))
        val response = ByteArray(32)
        input.readFully(response)
        val accepted = MessageDigest.isEqual(response, createChallengeResponse(keys.authKey, challenge))
        out.writeBoolean(accepted)
        out.flush()
        if (!accepted) throw SecurityException("کد اتصال اشتباه است")
        out.writeInt(files.size)
        out.flush()
        val sizes = files.map { file ->
            if (file.size >= 0) file.size else context.contentResolver.openAssetFileDescriptor(file.uri, "r")?.use { it.length } ?: -1L
        }
        if (sizes.any { it < 0L || it > 20_000_000_000L }) throw IllegalStateException("اندازه یکی از فایل‌ها مشخص نیست یا بیش از حد مجاز است")
        val total = sizes.sum().coerceAtLeast(1L)
        val contentHashes = files.mapIndexed { index, file -> sha256ContentUri(context, file.uri, sizes[index]) }
        var sentAll = 0L
        val chunkRandom = SecureRandom()

        files.forEachIndexed { fileIndex, file ->
            val size = sizes[fileIndex]
            val contentHash = contentHashes[fileIndex]
            val transferId = MessageDigest.getInstance("SHA-256")
                .digest("${file.uri}|${file.name}|$size|${contentHash.joinToString("") { "%02x".format(it) }}".toByteArray(Charsets.UTF_8))
                .take(16).joinToString("") { "%02x".format(it) }
            out.writeUTF(transferId)
            out.writeUTF(file.name.take(180))
            out.writeLong(size)
            out.write(contentHash)
            out.flush()
            val offset = input.readLong()
            if (offset < 0L || offset > size || (offset != size && offset % TRANSFER_CHUNK_SIZE != 0L)) {
                throw IllegalStateException("نقطه ادامه انتقال در گوشی مقصد معتبر نیست")
            }
            sentAll += offset
            onProgress((sentAll.toFloat() / total).coerceIn(0f, 1f))

            val stream = context.contentResolver.openInputStream(file.uri)
                ?: throw IllegalStateException("خواندن ${file.name} ممکن نیست")
            stream.use { source ->
                skipInputFully(source, offset)
                var position = offset
                while (position < size) {
                    val wanted = minOf(TRANSFER_CHUNK_SIZE.toLong(), size - position).toInt()
                    val plain = ByteArray(wanted)
                    var filled = 0
                    while (filled < wanted) {
                        val n = source.read(plain, filled, wanted - filled)
                        if (n < 0) throw IllegalStateException("فایل هنگام ارسال کوتاه‌تر از اندازه اعلام‌شده بود")
                        filled += n
                    }
                    val chunkIndex = position / TRANSFER_CHUNK_SIZE
                    val iv = ByteArray(12).also { chunkRandom.nextBytes(it) }
                    val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                        init(Cipher.ENCRYPT_MODE, keys.aesKey, GCMParameterSpec(128, iv))
                        updateAAD("$transferId:$chunkIndex:$position:$wanted".toByteArray(Charsets.UTF_8))
                    }
                    val encrypted = cipher.doFinal(plain)
                    out.writeLong(position)
                    out.writeInt(wanted)
                    out.write(iv)
                    out.writeInt(encrypted.size)
                    out.write(encrypted)
                    out.flush()
                    val acknowledged = input.readLong()
                    if (acknowledged != position + wanted) throw IllegalStateException("تأیید دریافت قطعه نامعتبر است")
                    position = acknowledged
                    sentAll += wanted
                    onProgress((sentAll.toFloat() / total).coerceIn(0f, 1f))
                }
            }
            out.writeLong(-1L) // end-of-file marker; receiver finalizes the persisted partial file.
            out.flush()
            if (!input.readBoolean()) throw IllegalStateException("گوشی مقصد نتوانست فایل را نهایی کند")
        }
    } finally {
        activeSocket.compareAndSet(socket, null)
        try { socket.close() } catch (_: Exception) {}
    }
}

private fun sha256ContentUri(context: Context, uri: Uri, expectedSize: Long): ByteArray {
    val digest = MessageDigest.getInstance("SHA-256")
    var read = 0L
    context.contentResolver.openInputStream(uri).use { stream ->
        requireNotNull(stream) { "خواندن فایل برای بررسی صحت ممکن نیست" }
        val buffer = ByteArray(128 * 1024)
        while (true) {
            val n = stream.read(buffer)
            if (n < 0) break
            read += n
            if (read > expectedSize) throw IllegalStateException("اندازه فایل هنگام بررسی تغییر کرد")
            digest.update(buffer, 0, n)
        }
    }
    if (read != expectedSize) throw IllegalStateException("فایل هنگام بررسی اندازه تغییر کرده است")
    return digest.digest()
}

private fun sha256File(file: File): ByteArray {
    val digest = MessageDigest.getInstance("SHA-256")
    FileInputStream(file).use { input ->
        val buffer = ByteArray(128 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
        }
    }
    return digest.digest()
}

private fun skipInputFully(input: InputStream, count: Long) {
    var remaining = count
    while (remaining > 0L) {
        val skipped = input.skip(remaining)
        if (skipped > 0L) remaining -= skipped
        else {
            if (input.read() < 0) throw IllegalStateException("امکان ادامه از نقطه ذخیره‌شده وجود ندارد؛ فایل مبدأ تغییر کرده است")
            remaining--
        }
    }
}

private suspend fun receiveBatch(context: Context, socket: Socket, expectedPin: String, onProgress: (Float, String) -> Unit): List<String> = withContext(Dispatchers.IO) {
    socket.soTimeout = 120000
    socket.tcpNoDelay = true
    socket.keepAlive = true
    val input = DataInputStream(socket.getInputStream())
    val out = DataOutputStream(socket.getOutputStream())
    val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
    val challenge = ByteArray(32).also { SecureRandom().nextBytes(it) }
    val receiverKeyPair = createEphemeralKeyPair()
    val receiverPublicBytes = receiverKeyPair.public.encoded
    out.write(salt)
    out.write(challenge)
    out.writeInt(receiverPublicBytes.size)
    out.write(receiverPublicBytes)
    out.flush()
    val senderPublicLength = input.readInt()
    if (senderPublicLength !in 64..256) throw SecurityException("کلید فرستنده نامعتبر است")
    val senderPublicBytes = ByteArray(senderPublicLength)
    input.readFully(senderPublicBytes)
    val sharedSecret = agreeSharedSecret(receiverKeyPair, decodeEcPublicKey(senderPublicBytes))
    val keys = deriveTransferKeys(expectedPin, salt, sharedSecret)
    val response = ByteArray(32)
    input.readFully(response)
    val accepted = MessageDigest.isEqual(response, createChallengeResponse(keys.authKey, challenge))
    out.writeBoolean(accepted)
    out.flush()
    if (!accepted) throw SecurityException("کد اتصال معتبر نیست")

    val count = input.readInt()
    if (count !in 1..100) throw IllegalArgumentException("تعداد فایل‌ها نامعتبر است")
    val names = mutableListOf<String>()
    val transferDir = File(context.filesDir, "resumable-transfers").apply { mkdirs() }
    repeat(count) { index ->
        val transferId = input.readUTF()
        if (!transferId.matches(Regex("[a-f0-9]{32}"))) throw IllegalArgumentException("شناسه انتقال نامعتبر است")
        val rawName = input.readUTF().substringAfterLast('/').substringAfterLast('\\').take(180)
        val name = rawName.replace(Regex("[\\u0000-\\u001F]"), "_").ifBlank { "ShareBox-file" }
        val size = input.readLong()
        if (size < 0L || size > 20_000_000_000L) throw IllegalArgumentException("اندازه فایل نامعتبر است")
        val expectedHash = ByteArray(32)
        input.readFully(expectedHash)
        val partial = File(transferDir, "$transferId.part")
        val metadata = File(transferDir, "$transferId.meta")
        if (partial.exists() && (partial.length() > size || (partial.length() != size && partial.length() % TRANSFER_CHUNK_SIZE != 0L))) partial.delete()
        if (partial.exists() && partial.length() == size && !MessageDigest.isEqual(sha256File(partial), expectedHash)) partial.delete()
        if (!partial.exists()) partial.createNewFile()
        // Keep enough metadata to show recoverable transfers after the app is restarted.
        val properties = java.util.Properties().apply {
            setProperty("name", name)
            setProperty("size", size.toString())
            setProperty("sha256", expectedHash.joinToString("") { "%02x".format(it) })
        }
        metadata.outputStream().use { properties.store(it, "ShareBox resumable transfer") }
        var position = partial.length()
        out.writeLong(position)
        out.flush()

        FileOutputStream(partial, true).use { fileOut ->
            while (true) {
                val chunkOffset = input.readLong()
                if (chunkOffset == -1L) break
                val plainLength = input.readInt()
                if (chunkOffset != position || plainLength !in 1..TRANSFER_CHUNK_SIZE || position + plainLength > size) {
                    throw IllegalArgumentException("قطعه دریافتی با نقطه ادامه انتقال سازگار نیست")
                }
                val iv = ByteArray(12)
                input.readFully(iv)
                val encryptedLength = input.readInt()
                if (encryptedLength != plainLength + 16) throw IllegalArgumentException("اندازه قطعه رمزنگاری‌شده نامعتبر است")
                val encrypted = ByteArray(encryptedLength)
                input.readFully(encrypted)
                val chunkIndex = position / TRANSFER_CHUNK_SIZE
                val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                    init(Cipher.DECRYPT_MODE, keys.aesKey, GCMParameterSpec(128, iv))
                    updateAAD("$transferId:$chunkIndex:$position:$plainLength".toByteArray(Charsets.UTF_8))
                }
                val plain = cipher.doFinal(encrypted)
                if (plain.size != plainLength) throw SecurityException("اعتبار قطعه تأیید نشد")
                fileOut.write(plain)
                fileOut.flush()
                position += plainLength
                out.writeLong(position)
                out.flush()
                onProgress((index + if (size == 0L) 1f else position.toFloat() / size) / count, "دریافت امن فایل ${index + 1} از $count: $name")
            }
        }

        val complete = position == size && partial.length() == size
        if (complete && !MessageDigest.isEqual(sha256File(partial), expectedHash)) {
            partial.delete()
            throw SecurityException("بررسی صحت فایل ناموفق بود؛ انتقال را دوباره آغاز کن")
        }
        var finalized = false
        if (complete) {
            val lowerName = name.lowercase(Locale.ROOT)
            val imageFile = lowerName.endsWith(".jpg") || lowerName.endsWith(".jpeg") || lowerName.endsWith(".png") || lowerName.endsWith(".webp") || lowerName.endsWith(".gif") || lowerName.endsWith(".heic")
            val videoFile = lowerName.endsWith(".mp4") || lowerName.endsWith(".mkv") || lowerName.endsWith(".webm") || lowerName.endsWith(".3gp") || lowerName.endsWith(".mov")
            val mime = when {
                imageFile -> when { lowerName.endsWith(".png") -> "image/png"; lowerName.endsWith(".webp") -> "image/webp"; lowerName.endsWith(".gif") -> "image/gif"; lowerName.endsWith(".heic") -> "image/heic"; else -> "image/jpeg" }
                videoFile -> when { lowerName.endsWith(".mkv") -> "video/x-matroska"; lowerName.endsWith(".webm") -> "video/webm"; lowerName.endsWith(".3gp") -> "video/3gpp"; lowerName.endsWith(".mov") -> "video/quicktime"; else -> "video/mp4" }
                lowerName.endsWith(".apk") -> "application/vnd.android.package-archive"
                else -> "application/octet-stream"
            }
            val collection = if (Build.VERSION.SDK_INT >= 29 && imageFile) MediaStore.Images.Media.EXTERNAL_CONTENT_URI else if (Build.VERSION.SDK_INT >= 29 && videoFile) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Downloads.EXTERNAL_CONTENT_URI
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                if (Build.VERSION.SDK_INT >= 29) {
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                    if (imageFile) put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/ShareBox")
                    else if (videoFile) put(MediaStore.MediaColumns.RELATIVE_PATH, "Movies/ShareBox")
                }
            }
            val uri = context.contentResolver.insert(collection, values)
            if (uri != null) {
                try {
                    context.contentResolver.openOutputStream(uri, "w").use { output ->
                        requireNotNull(output)
                        FileInputStream(partial).use { it.copyTo(output, 64 * 1024) }
                        output.flush()
                    }
                    if (Build.VERSION.SDK_INT >= 29) {
                        val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                        context.contentResolver.update(uri, done, null, null)
                    }
                    partial.delete()
                    metadata.delete()
                    finalized = true
                    names.add(name)
                } catch (e: Exception) {
                    context.contentResolver.delete(uri, null, null)
                    throw e
                }
            }
        }
        out.writeBoolean(finalized)
        out.flush()
        if (!finalized) throw IllegalStateException("فایل کامل دریافت شد اما ذخیره نهایی نشد؛ با اتصال دوباره می‌توان نهایی‌سازی را تکرار کرد")
    }
    names
}


private suspend fun receiveBatchAsClient(
    context: Context,
    host: String,
    pin: String,
    activeSocket: java.util.concurrent.atomic.AtomicReference<Socket?>,
    onProgress: (Float, String, Long, Long) -> Unit
): List<String> = withContext(Dispatchers.IO) {
    var socket: Socket? = null
    try {
        var connectedSocket: Socket? = null
        var lastConnectError: Exception? = null
        repeat(24) {
            if (connectedSocket == null) {
                val attempt = Socket()
                activeSocket.set(attempt)
                try {
                    bindToWifiDirectNetwork(context, attempt, host)
                    attempt.connect(java.net.InetSocketAddress(host, PORT), 2500)
                    connectedSocket = attempt
                } catch (e: Exception) {
                    lastConnectError = e
                    activeSocket.compareAndSet(attempt, null)
                    try { attempt.close() } catch (_: Exception) {}
                    kotlinx.coroutines.delay(500)
                }
            }
        }
        val transferSocket = connectedSocket ?: throw (lastConnectError ?: java.net.ConnectException("اتصال به فرستنده برقرار نشد"))
        socket = transferSocket
        transferSocket.soTimeout = 120000
        transferSocket.tcpNoDelay = true
        transferSocket.keepAlive = true
        val input = DataInputStream(transferSocket.getInputStream())
        val out = DataOutputStream(transferSocket.getOutputStream())
        val salt = ByteArray(16)
        val challenge = ByteArray(32)
        input.readFully(salt)
        input.readFully(challenge)
        val serverPublicLength = input.readInt()
        if (serverPublicLength !in 64..256) throw SecurityException("کلید فرستنده نامعتبر است")
        val serverPublicBytes = ByteArray(serverPublicLength)
        input.readFully(serverPublicBytes)
        val clientKeyPair = createEphemeralKeyPair()
        val keys = deriveTransferKeys(pin, salt, agreeSharedSecret(clientKeyPair, decodeEcPublicKey(serverPublicBytes)))
        val clientPublicBytes = clientKeyPair.public.encoded
        out.writeInt(clientPublicBytes.size)
        out.write(clientPublicBytes)
        out.write(createChallengeResponse(keys.authKey, challenge))
        out.flush()
        if (!input.readBoolean()) throw SecurityException("کد اتصال اشتباه است")
    val count = input.readInt()
    if (count !in 1..100) throw IllegalArgumentException("تعداد فایل‌ها نامعتبر است")
    val names = mutableListOf<String>()
    val transferDir = File(context.filesDir, "resumable-transfers").apply { mkdirs() }
    repeat(count) { index ->
        val transferId = input.readUTF()
        if (!transferId.matches(Regex("[a-f0-9]{32}"))) throw IllegalArgumentException("شناسه انتقال نامعتبر است")
        val rawName = input.readUTF().substringAfterLast('/').substringAfterLast('\\').take(180)
        val name = rawName.replace(Regex("[\\u0000-\\u001F]"), "_").ifBlank { "ShareBox-file" }
        val size = input.readLong()
        if (size < 0L || size > 20_000_000_000L) throw IllegalArgumentException("اندازه فایل نامعتبر است")
        val expectedHash = ByteArray(32)
        input.readFully(expectedHash)
        val partial = File(transferDir, "$transferId.part")
        val metadata = File(transferDir, "$transferId.meta")
        if (partial.exists() && (partial.length() > size || (partial.length() != size && partial.length() % TRANSFER_CHUNK_SIZE != 0L))) partial.delete()
        if (partial.exists() && partial.length() == size && !MessageDigest.isEqual(sha256File(partial), expectedHash)) partial.delete()
        if (!partial.exists()) partial.createNewFile()
        // Keep enough metadata to show recoverable transfers after the app is restarted.
        val properties = java.util.Properties().apply {
            setProperty("name", name)
            setProperty("size", size.toString())
            setProperty("sha256", expectedHash.joinToString("") { "%02x".format(it) })
        }
        metadata.outputStream().use { properties.store(it, "ShareBox resumable transfer") }
        var position = partial.length()
        out.writeLong(position)
        out.flush()

        FileOutputStream(partial, true).use { fileOut ->
            while (true) {
                val chunkOffset = input.readLong()
                if (chunkOffset == -1L) break
                val plainLength = input.readInt()
                if (chunkOffset != position || plainLength !in 1..TRANSFER_CHUNK_SIZE || position + plainLength > size) {
                    throw IllegalArgumentException("قطعه دریافتی با نقطه ادامه انتقال سازگار نیست")
                }
                val iv = ByteArray(12)
                input.readFully(iv)
                val encryptedLength = input.readInt()
                if (encryptedLength != plainLength + 16) throw IllegalArgumentException("اندازه قطعه رمزنگاری‌شده نامعتبر است")
                val encrypted = ByteArray(encryptedLength)
                input.readFully(encrypted)
                val chunkIndex = position / TRANSFER_CHUNK_SIZE
                val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                    init(Cipher.DECRYPT_MODE, keys.aesKey, GCMParameterSpec(128, iv))
                    updateAAD("$transferId:$chunkIndex:$position:$plainLength".toByteArray(Charsets.UTF_8))
                }
                val plain = cipher.doFinal(encrypted)
                if (plain.size != plainLength) throw SecurityException("اعتبار قطعه تأیید نشد")
                fileOut.write(plain)
                fileOut.flush()
                position += plainLength
                out.writeLong(position)
                out.flush()
                onProgress((index + if (size == 0L) 1f else position.toFloat() / size) / count, "دریافت امن فایل ${index + 1} از $count: $name", position, size)
            }
        }

        val complete = position == size && partial.length() == size
        if (complete && !MessageDigest.isEqual(sha256File(partial), expectedHash)) {
            partial.delete()
            throw SecurityException("بررسی صحت فایل ناموفق بود؛ انتقال را دوباره آغاز کن")
        }
        var finalized = false
        if (complete) {
            val lowerName = name.lowercase(Locale.ROOT)
            val imageFile = lowerName.endsWith(".jpg") || lowerName.endsWith(".jpeg") || lowerName.endsWith(".png") || lowerName.endsWith(".webp") || lowerName.endsWith(".gif") || lowerName.endsWith(".heic")
            val videoFile = lowerName.endsWith(".mp4") || lowerName.endsWith(".mkv") || lowerName.endsWith(".webm") || lowerName.endsWith(".3gp") || lowerName.endsWith(".mov")
            val mime = when {
                imageFile -> when { lowerName.endsWith(".png") -> "image/png"; lowerName.endsWith(".webp") -> "image/webp"; lowerName.endsWith(".gif") -> "image/gif"; lowerName.endsWith(".heic") -> "image/heic"; else -> "image/jpeg" }
                videoFile -> when { lowerName.endsWith(".mkv") -> "video/x-matroska"; lowerName.endsWith(".webm") -> "video/webm"; lowerName.endsWith(".3gp") -> "video/3gpp"; lowerName.endsWith(".mov") -> "video/quicktime"; else -> "video/mp4" }
                lowerName.endsWith(".apk") -> "application/vnd.android.package-archive"
                else -> "application/octet-stream"
            }
            val collection = if (Build.VERSION.SDK_INT >= 29 && imageFile) MediaStore.Images.Media.EXTERNAL_CONTENT_URI else if (Build.VERSION.SDK_INT >= 29 && videoFile) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Downloads.EXTERNAL_CONTENT_URI
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                if (Build.VERSION.SDK_INT >= 29) {
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                    if (imageFile) put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/ShareBox")
                    else if (videoFile) put(MediaStore.MediaColumns.RELATIVE_PATH, "Movies/ShareBox")
                }
            }
            val uri = context.contentResolver.insert(collection, values)
            if (uri != null) {
                try {
                    context.contentResolver.openOutputStream(uri, "w").use { output ->
                        requireNotNull(output)
                        FileInputStream(partial).use { it.copyTo(output, 64 * 1024) }
                        output.flush()
                    }
                    if (Build.VERSION.SDK_INT >= 29) {
                        val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                        context.contentResolver.update(uri, done, null, null)
                    }
                    partial.delete()
                    metadata.delete()
                    finalized = true
                    names.add(name)
                } catch (e: Exception) {
                    context.contentResolver.delete(uri, null, null)
                    throw e
                }
            }
        }
        out.writeBoolean(finalized)
        out.flush()
        if (!finalized) throw IllegalStateException("فایل کامل دریافت شد اما ذخیره نهایی نشد؛ با اتصال دوباره می‌توان نهایی‌سازی را تکرار کرد")
    }
    names
    } finally {
        socket?.let { activeSocket.compareAndSet(it, null); try { it.close() } catch (_: Exception) {} }
    }
}

private fun installApkSet(context: Context, uri: Uri) {
    CoroutineScope(Dispatchers.IO).launch {
        var temp: File? = null
        var sessionId = -1
        try {
            val archiveFile = File(context.cacheDir, "sharebox-install-${System.currentTimeMillis()}.zip")
            temp = archiveFile
            context.contentResolver.openInputStream(uri).use { input ->
                requireNotNull(input) { "فایل بسته برنامه خوانده نشد" }
                archiveFile.outputStream().use { output -> input.copyTo(output) }
            }
            ZipFile(archiveFile).use { zip ->
                val packageEntry = zip.getEntry("PACKAGE.txt") ?: throw IllegalArgumentException("اطلاعات بسته برنامه پیدا نشد")
                val packageInfo = zip.getInputStream(packageEntry).bufferedReader().use { it.readText() }
                val packageName = Regex("""(?m)^Package:\s*([A-Za-z0-9_.]+)""").find(packageInfo)?.groupValues?.get(1)
                    ?: throw IllegalArgumentException("شناسه برنامه نامعتبر است")
                val apkEntries = zip.entries().asSequence().filter { !it.isDirectory && it.name.endsWith(".apk", true) }.toList()
                if (apkEntries.isEmpty() || apkEntries.none { it.name.substringAfterLast('/') == "base.apk" }) {
                    throw IllegalArgumentException("فایل اصلی برنامه در بسته وجود ندارد")
                }
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                    setAppPackageName(packageName)
                }
                val installer = context.packageManager.packageInstaller
                sessionId = installer.createSession(params)
                installer.openSession(sessionId).use { session ->
                    apkEntries.forEach { entry ->
                        val safeName = entry.name.substringAfterLast('/').replace(Regex("[^A-Za-z0-9_.-]"), "_")
                        session.openWrite(safeName, 0, entry.size).use { output ->
                            zip.getInputStream(entry).use { input -> input.copyTo(output) }
                            session.fsync(output)
                        }
                    }
                    val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                    val callback = PendingIntent.getBroadcast(context, sessionId, Intent(context, InstallStatusReceiver::class.java), flags)
                    session.commit(callback.intentSender)
                }
            }
            withContext(Dispatchers.Main) { Toast.makeText(context, "درخواست نصب به اندروید ارسال شد؛ تأیید نصب را انجام بده.", Toast.LENGTH_LONG).show() }
        } catch (e: Exception) {
            if (sessionId >= 0) try { context.packageManager.packageInstaller.abandonSession(sessionId) } catch (_: Exception) {}
            withContext(Dispatchers.Main) { Toast.makeText(context, "نصب برنامه انجام نشد: ${e.message ?: "خطای نامشخص"}", Toast.LENGTH_LONG).show() }
        } finally { try { temp?.delete() } catch (_: Exception) {} }
    }
}

class InstallStatusReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            @Suppress("DEPRECATION")
            val confirm = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java) else intent.getParcelableExtra(Intent.EXTRA_INTENT) as? Intent
            confirm?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (confirm != null) try { context.startActivity(confirm) } catch (_: Exception) {}
        } else {
            val message = if (status == PackageInstaller.STATUS_SUCCESS) "نصب برنامه با موفقیت انجام شد." else "نصب برنامه ناموفق بود: ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()}"
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        }
    }
}

private data class TransferKeys(val aesKey: SecretKeySpec, val authKey: SecretKeySpec)

private fun createEphemeralKeyPair(): KeyPair = KeyPairGenerator.getInstance("EC").apply {
    initialize(ECGenParameterSpec("secp256r1"), SecureRandom())
}.generateKeyPair()

private fun decodeEcPublicKey(encoded: ByteArray): PublicKey =
    KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(encoded))

private fun agreeSharedSecret(local: KeyPair, remote: PublicKey): ByteArray =
    KeyAgreement.getInstance("ECDH").run {
        init(local.private)
        doPhase(remote, true)
        generateSecret()
    }

private fun deriveTransferKeys(pin: String, salt: ByteArray, sharedSecret: ByteArray): TransferKeys {
    // Combine the one-time ECDH secret with the pairing PIN; derive independent AES/HMAC keys.
    val spec = PBEKeySpec(pin.toCharArray(), salt, 210_000, 512)
    return try {
        val pinMaterial = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        val extract = Mac.getInstance("HmacSHA512").run {
            init(SecretKeySpec(sharedSecret, "HmacSHA512"))
            doFinal(pinMaterial)
        }
        TransferKeys(SecretKeySpec(extract.copyOfRange(0, 32), "AES"), SecretKeySpec(extract.copyOfRange(32, 64), "HmacSHA256"))
    } finally { spec.clearPassword() }
}

private fun createChallengeResponse(key: SecretKeySpec, challenge: ByteArray): ByteArray =
    Mac.getInstance("HmacSHA256").run { init(key); doFinal(challenge) }

private class NonClosingOutputStream(output: OutputStream) : java.io.FilterOutputStream(output) {
    override fun close() { flush() }
}

private class LimitedInputStream(input: InputStream, private var remaining: Long) : java.io.FilterInputStream(input) {
    override fun read(): Int {
        if (remaining <= 0) return -1
        val value = super.read()
        if (value >= 0) remaining--
        return value
    }
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (remaining <= 0) return -1
        val allowed = minOf(length.toLong(), remaining).toInt()
        val count = super.read(buffer, offset, allowed)
        if (count > 0) remaining -= count
        return count
    }
    override fun close() { /* Keep the parent socket stream open for the next file. */ }
}


private const val PREFS_NAME = "sharebox_local_data"
private const val HISTORY_KEY = "transfer_history_v1"

private fun loadHistory(context: Context): List<String> = try {
    context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .getString(HISTORY_KEY, "")
        .orEmpty()
        .split("\n")
        .filter { it.isNotBlank() }
        .take(100)
} catch (_: Exception) { emptyList() }

private fun saveHistory(context: Context, items: List<String>) {
    context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .edit()
        .putString(HISTORY_KEY, items.take(100).joinToString("\n"))
        .apply()
}
