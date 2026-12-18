package com.sharebox.transfer

import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.Manifest
import androidx.core.content.ContextCompat
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.net.wifi.WifiManager
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.media.MediaScannerConnection
import java.io.File
import java.io.FileOutputStream
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.ConnectionsClient
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.google.android.gms.nearby.connection.Strategy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

internal data class NearbyPeer(val endpointId: String, val name: String, val avatar: String = "📱")
internal data class NearbyOutgoingFile(val uri: Uri, val name: String, val size: Long, val mimeType: String)

/** Independent Google Nearby Connections transport. QR/Wi-Fi Direct never calls this class. */
internal class NearbyConnectionsController(
    private val context: Context,
    private val onPeerFound: (NearbyPeer) -> Unit,
    private val onPeerLost: (String) -> Unit,
    private val onStatus: (String) -> Unit,
    private val onConnected: (String, String) -> Unit,
    private val onDisconnected: (String) -> Unit,
    private val onIncomingFile: (String, Long, Uri?) -> Unit,
    private val onIncomingProgress: (String, Long, Long) -> Unit,
    private val onIncomingBatchComplete: () -> Unit,
    private val onIncomingBatchStarted: () -> Unit
) {
    private val client: ConnectionsClient = Nearby.getConnectionsClient(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val serviceId = context.packageName
    private val strategy = Strategy.P2P_CLUSTER
    @Volatile private var connectedEndpoint: String? = null
    private val pendingOutgoing = ConcurrentHashMap<Long, CompletableDeferred<Unit>>()
    private data class OutgoingProgress(val completedBefore: Long, val total: Long, val fileSize: Long, val callback: (Float, Long, Long) -> Unit)
    private val outgoingProgress = ConcurrentHashMap<Long, OutgoingProgress>()
    @Volatile private var expectedIncomingFiles = -1
    private val savedIncomingFiles = AtomicInteger(0)
    private val incomingBatchCompleteSent = java.util.concurrent.atomic.AtomicBoolean(false)
    private data class IncomingMeta(val name: String, val size: Long, val mimeType: String)
    private val incomingMetadata = ConcurrentHashMap<Long, IncomingMeta>()
    private val endpointNames = ConcurrentHashMap<String, String>()
    private val incomingUris = ConcurrentHashMap<Long, Uri>()
    private val incomingPayloads = ConcurrentHashMap<Long, Payload>()
    private val incomingCompleted = ConcurrentHashMap.newKeySet<Long>()
    private val incomingSaving = ConcurrentHashMap.newKeySet<Long>()
    private val mainHandler = Handler(Looper.getMainLooper())

    private fun reportStatus(message: String) {
        mainHandler.post { onStatus.invoke(message) }
    }

    private val payloadCallback = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            when (payload.type) {
                Payload.Type.BYTES -> {
                    val raw = payload.asBytes() ?: return
                    try {
                        val json = JSONObject(String(raw, Charsets.UTF_8))
                        if (json.optBoolean("batchEnd", false)) {
                            expectedIncomingFiles = json.optInt("count", -1).coerceAtLeast(0)
                            maybeCompleteIncomingBatch()
                            return
                        }
                        val id = json.getLong("fileId")
                        val name = json.getString("name").take(240)
                        val size = json.optLong("size", 0L).coerceAtLeast(0L)
                        if (incomingBatchCompleteSent.get()) {
                            expectedIncomingFiles = -1
                            savedIncomingFiles.set(0)
                            incomingBatchCompleteSent.set(false)
                            mainHandler.post { onIncomingBatchStarted.invoke() }
                        }
                        incomingMetadata[id] = IncomingMeta(name, size, json.optString("mime", "application/octet-stream"))
                        finishIncomingIfReady(id)
                    } catch (_: Exception) {
                        reportStatus("اطلاعات فایل دریافتی معتبر نیست.")
                    }
                }
                Payload.Type.FILE -> {
                    // The file URI is only safe to consume after the SUCCESS update.
                    incomingPayloads[payload.id] = payload
                }
                else -> Unit
            }
        }

        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) {
            val id = update.payloadId
            if (update.status == PayloadTransferUpdate.Status.IN_PROGRESS) {
                incomingMetadata[id]?.let { meta -> mainHandler.post { onIncomingProgress(meta.name, update.bytesTransferred, update.totalBytes) } }
                outgoingProgress[id]?.let { meta ->
                    val current = (meta.completedBefore + update.bytesTransferred).coerceAtMost(meta.total)
                    meta.callback(if (meta.total <= 0L) 0f else current.toFloat() / meta.total, current, meta.total)
                }
                return
            }
            when (update.status) {
                PayloadTransferUpdate.Status.SUCCESS -> {
                    pendingOutgoing[id]?.complete(Unit)
                    outgoingProgress[id]?.let { meta -> meta.callback(if (meta.total <= 0L) 1f else ((meta.completedBefore + meta.fileSize).coerceAtMost(meta.total)).toFloat() / meta.total, (meta.completedBefore + meta.fileSize).coerceAtMost(meta.total), meta.total) }
                    incomingPayloads.remove(id)?.let { incomingPayload ->
                        // Google Play services may expose the file/URI as nullable.
                        // Do not register a completed payload unless its URI is available.
                        val uri = incomingPayload.asFile()?.asUri()
                        if (uri == null) {
                            reportStatus("فایل دریافتی آمادهٔ ذخیره‌سازی نیست؛ دوباره تلاش کن.")
                        } else {
                            incomingUris[id] = uri
                            incomingCompleted.add(id)
                            finishIncomingIfReady(id)
                        }
                    }
                }
                PayloadTransferUpdate.Status.FAILURE -> {
                    pendingOutgoing[id]?.completeExceptionally(IllegalStateException("انتقال Nearby ناموفق شد"))
                    if (incomingPayloads.remove(id) != null) reportStatus("دریافت فایل ناموفق شد؛ اتصال را بررسی کن.")
                }
                PayloadTransferUpdate.Status.CANCELED -> {
                    pendingOutgoing[id]?.cancel()
                    if (incomingPayloads.remove(id) != null) reportStatus("دریافت فایل لغو شد.")
                }
                else -> Unit
            }
        }
    }

    private val lifecycleCallback = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
            // Nearby provides an encrypted channel and symmetric acceptance. Keep the
            // authentication token visible in status so the session can be checked.
            val remoteProfile = decodeProfile(info.endpointName)
            endpointNames[endpointId] = remoteProfile.first
            reportStatus("درخواست امن از ${remoteProfile.first}؛ کد تطبیق: ${info.authenticationToken}")
            client.acceptConnection(endpointId, payloadCallback)
                .addOnSuccessListener { reportStatus("اتصال Nearby با ${info.endpointName} در حال تکمیل است…") }
                .addOnFailureListener { reportStatus("پذیرش اتصال Nearby ناموفق بود: ${it.message}") }
        }

        override fun onConnectionResult(endpointId: String, resolution: ConnectionResolution) {
            if (resolution.status.isSuccess) {
                connectedEndpoint = endpointId
                onConnected(endpointId, endpointNames[endpointId].orEmpty())
                reportStatus("اتصال مستقیم Nearby برقرار شد.")
            } else {
                reportStatus("اتصال Nearby برقرار نشد (کد ${resolution.status.statusCode}).")
            }
        }

        override fun onDisconnected(endpointId: String) {
            if (connectedEndpoint == endpointId) connectedEndpoint = null
            pendingOutgoing.values.forEach { it.completeExceptionally(IllegalStateException("اتصال Nearby قطع شد")) }
            pendingOutgoing.clear()
            outgoingProgress.clear()
            this@NearbyConnectionsController.onDisconnected.invoke(endpointId)
        }
    }

    private val discoveryCallback = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
            val remoteProfile = decodeProfile(info.endpointName)
            onPeerFound(NearbyPeer(endpointId, remoteProfile.first.ifBlank { "گوشی ShareBox" }, remoteProfile.second))
        }
        override fun onEndpointLost(endpointId: String) = onPeerLost(endpointId)
    }

    private fun decodeProfile(raw: String): Pair<String, String> {
        val parts = raw.split('|', limit = 2)
        val avatarIndex = parts.firstOrNull()?.toIntOrNull()?.coerceIn(0, 29) ?: -1
        val name = parts.getOrNull(1).orEmpty().ifBlank { raw.ifBlank { "Android" } }
        val avatars = listOf("🙂", "😎", "🤖", "🐱", "🐼", "🦊", "🐸", "🐵", "🐻", "🐯", "🦁", "🐨", "🐰", "🐧", "🦉", "🦄", "🐙", "🦋", "🌸", "🌻", "⭐", "🌙", "🔥", "💎", "🚀", "🎧", "⚽", "🎮", "🍀", "🌈")
        return name to avatars.getOrElse(avatarIndex) { "📱" }
    }

    private fun hasNearbyPermissions(): Boolean {
        val required = if (android.os.Build.VERSION.SDK_INT >= 31) {
            listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_ADVERTISE)
        } else {
            listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        val missing = required.filter { ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) {
            reportStatus("برای اتصال گوشی‌های نزدیک مجوز بلوتوث و دستگاه‌های نزدیک لازم است؛ از پنجره مجوز ShareBox آن‌ها را فعال کن.")
            return false
        }
        return true
    }

    private fun radiosReady(): Boolean {
        if (!hasNearbyPermissions()) return false
        val bluetooth = if (android.os.Build.VERSION.SDK_INT >= 31) {
            (context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        } else BluetoothAdapter.getDefaultAdapter()
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        if (bluetooth == null) {
            reportStatus("این گوشی آداپتور بلوتوث قابل‌دسترسی ندارد؛ Nearby روی این دستگاه قابل اجرا نیست.")
            return false
        }
        if (!bluetooth.isEnabled) {
            reportStatus("برای Nearby بلوتوث را از تنظیمات گوشی روشن کن.")
            return false
        }
        if (!wifi.isWifiEnabled) {
            reportStatus("برای انتقال سریع Nearby، Wi-Fi گوشی را روشن کن؛ اتصال به مودم لازم نیست.")
            return false
        }
        return true
    }

    fun startAdvertising(name: String) {
        if (!radiosReady()) return
        client.startAdvertising(
            name.take(80).ifBlank { "ShareBox" }, serviceId, lifecycleCallback,
            AdvertisingOptions.Builder().setStrategy(strategy).build()
        ).addOnSuccessListener { reportStatus("دریافت Nearby فعال است؛ منتظر گوشی‌های نزدیک هستیم.") }
            .addOnFailureListener { reportStatus("فعال‌سازی دریافت Nearby ناموفق بود: ${it.message}") }
    }

    fun startDiscovery() {
        if (!radiosReady()) return
        client.startDiscovery(
            serviceId, discoveryCallback,
            DiscoveryOptions.Builder().setStrategy(strategy).build()
        ).addOnSuccessListener { reportStatus("جست‌وجوی Google Nearby شروع شد.") }
            .addOnFailureListener { reportStatus("جست‌وجوی Nearby ناموفق بود: ${it.message}") }
    }

    fun requestConnection(peer: NearbyPeer, localName: String) {
        if (!radiosReady()) return
        client.requestConnection(localName.take(80).ifBlank { "ShareBox" }, peer.endpointId, lifecycleCallback)
            .addOnFailureListener { reportStatus("درخواست اتصال به ${peer.name} ناموفق بود: ${it.message}") }
    }

    fun sendFiles(endpointId: String, files: List<NearbyOutgoingFile>, onProgress: (Float, Long, Long) -> Unit) {
        scope.launch {
            try {
                val total = files.sumOf { it.size.coerceAtLeast(0L) }
                var completed = 0L
                files.forEach { item ->
                    val pfd: ParcelFileDescriptor = context.contentResolver.openFileDescriptor(item.uri, "r")
                        ?: throw IllegalStateException("فایل ${item.name} قابل خواندن نیست")
                    val payload = try { Payload.fromFile(pfd) } catch (e: Exception) { pfd.close(); throw e }
                    val completion = CompletableDeferred<Unit>()
                    pendingOutgoing[payload.id] = completion
                    outgoingProgress[payload.id] = OutgoingProgress(completed, total, item.size.coerceAtLeast(0L), onProgress)
                    val metadata = JSONObject().put("fileId", payload.id).put("name", item.name).put("size", item.size).put("mime", item.mimeType)
                    try {
                        sendPayloadAwait(endpointId, Payload.fromBytes(metadata.toString().toByteArray(Charsets.UTF_8)))
                        sendPayloadAwait(endpointId, payload)
                        withTimeout(30 * 60 * 1000L) { completion.await() }
                        completed += item.size.coerceAtLeast(0L)
                        onProgress(if (total <= 0L) 1f else completed.toFloat() / total, completed, total)
                    } finally {
                        pendingOutgoing.remove(payload.id)
                        outgoingProgress.remove(payload.id)
                        try { pfd.close() } catch (_: Exception) {}
                    }
                }
                sendPayloadAwait(endpointId, Payload.fromBytes(JSONObject().put("batchEnd", true).put("count", files.size).toString().toByteArray(Charsets.UTF_8)))
                reportStatus("ارسال ${files.size} فایل با Nearby کامل شد.")
            } catch (e: TimeoutCancellationException) {
                reportStatus("زمان انتقال Nearby تمام شد؛ اتصال یا گوشی مقصد را بررسی کن.")
            } catch (e: Exception) {
                reportStatus("ارسال Nearby ناموفق بود: ${e.message ?: "خطای انتقال"}")
            }
        }
    }

    private suspend fun sendPayloadAwait(endpointId: String, payload: Payload) = withContext(Dispatchers.IO) {
        kotlinx.coroutines.suspendCancellableCoroutine<Unit> { continuation ->
            client.sendPayload(endpointId, payload)
                .addOnSuccessListener { if (continuation.isActive) continuation.resumeWith(Result.success(Unit)) }
                .addOnFailureListener { if (continuation.isActive) continuation.resumeWith(Result.failure(it)) }
        }
    }

    private fun finishIncomingIfReady(id: Long) {
        val meta = incomingMetadata[id] ?: return
        val uri = incomingUris[id] ?: return
        if (!incomingCompleted.contains(id) || !incomingSaving.add(id)) return
        scope.launch {
            var savedUri: Uri? = null
            try {
                savedUri = saveToDownloads(uri, meta.name, meta.mimeType)
                mainHandler.post { onIncomingFile(meta.name, meta.size, savedUri) }
                savedIncomingFiles.incrementAndGet()
                reportStatus("دریافت ${meta.name} کامل شد.")
                maybeCompleteIncomingBatch()
            } catch (e: Exception) {
                reportStatus("ذخیره فایل ${meta.name} ناموفق بود: ${e.message}")
            } finally {
                incomingMetadata.remove(id)
                incomingUris.remove(id)
                incomingPayloads.remove(id)
                incomingCompleted.remove(id)
                incomingSaving.remove(id)
            }
        }
    }

    private fun maybeCompleteIncomingBatch() {
        val expected = expectedIncomingFiles
        if (expected >= 0 && savedIncomingFiles.get() >= expected && incomingBatchCompleteSent.compareAndSet(false, true)) {
            mainHandler.post { onIncomingBatchComplete.invoke() }
        }
    }

    private suspend fun saveToDownloads(source: Uri, displayName: String, mimeType: String): Uri = withContext(Dispatchers.IO) {
        val safeName = displayName.substringAfterLast('/').substringAfterLast('\\').take(180).ifBlank { "ShareBox-file" }
        val mime = mimeType.ifBlank { context.contentResolver.getType(source) ?: "application/octet-stream" }
        if (android.os.Build.VERSION.SDK_INT < 29) {
            val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val folder = File(downloads, "ShareBox").apply { if (!exists() && !mkdirs()) throw IllegalStateException("ساخت پوشه Downloads/ShareBox ناموفق بود") }
            var target = File(folder, safeName)
            var suffix = 1
            while (target.exists()) {
                val dot = safeName.lastIndexOf('.')
                val candidate = if (dot > 0) safeName.substring(0, dot) + " ($suffix)" + safeName.substring(dot) else "$safeName ($suffix)"
                target = File(folder, candidate)
                suffix++
            }
            try {
                context.contentResolver.openInputStream(source).use { input ->
                    if (input == null) throw IllegalStateException("فایل موقت Nearby در دسترس نیست")
                    FileOutputStream(target).use { output -> input.copyTo(output, 128 * 1024) }
                }
                MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), arrayOf(mime), null)
                Uri.fromFile(target)
            } finally {
                try { context.contentResolver.delete(source, null, null) } catch (_: Exception) {}
            }
        } else {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/ShareBox")
            }
            val target = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("ساخت فایل در Downloads ناموفق بود")
            try {
                context.contentResolver.openInputStream(source).use { input ->
                    if (input == null) throw IllegalStateException("فایل موقت Nearby در دسترس نیست")
                    context.contentResolver.openOutputStream(target, "w").use { output ->
                        if (output == null) throw IllegalStateException("مسیر ذخیره فایل باز نشد")
                        input.copyTo(output, 128 * 1024)
                    }
                }
                target
            } catch (e: Exception) {
                try { context.contentResolver.delete(target, null, null) } catch (_: Exception) {}
                throw e
            } finally {
                try { context.contentResolver.delete(source, null, null) } catch (_: Exception) {}
            }
        }
    }

    fun stopDiscovery() { try { client.stopDiscovery() } catch (_: Exception) {} }
    fun stopAdvertising() { try { client.stopAdvertising() } catch (_: Exception) {} }
    fun disconnect() { try { client.stopAllEndpoints() } catch (_: Exception) {}; connectedEndpoint = null }
    fun connectedEndpointId(): String? = connectedEndpoint
}
