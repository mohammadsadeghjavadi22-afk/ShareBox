package com.sharebox.transfer

import android.content.Context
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
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import com.google.android.gms.tasks.Tasks
import org.json.JSONObject

/**
 * Google Nearby Connections transport controller. This is deliberately separate from
 * WifiDirectController: QR pairing remains Wi-Fi Direct, while the nearby-device flow
 * uses Google's Nearby Connections API and its own endpoint IDs/session lifecycle.
 *
 * File payloads are supported without loading whole files into memory. The app-level
 * transfer coordinator is responsible for mapping accepted payloads to its transfer
 * manifest, destination and progress UI.
 */
class NearbyConnectionsController(
    context: Context,
    private val serviceId: String,
    private val callbacks: Callbacks
) {
    interface Callbacks {
        fun onStatus(message: String)
        fun onEndpointFound(endpointId: String, name: String)
        fun onEndpointLost(endpointId: String)
        fun onConnectionInitiated(endpointId: String, name: String, authenticationToken: String)
        fun onConnectionResult(endpointId: String, success: Boolean, message: String)
        fun onDisconnected(endpointId: String)
        fun onPayloadReceived(endpointId: String, payload: Payload)
        fun onPayloadFileCompleted(endpointId: String, file: File, displayName: String, isLast: Boolean)
        fun onPayloadProgress(endpointId: String, payloadId: Long, bytesTransferred: Long, totalBytes: Long, status: Int)
    }

    private val client: ConnectionsClient = Nearby.getConnectionsClient(context.applicationContext)
    private val appContext = context.applicationContext
    private val endpointNames = ConcurrentHashMap<String, String>()
    private val incomingFilePayloads = ConcurrentHashMap<Long, Payload>()
    private val incomingFileNames = ConcurrentHashMap<Long, String>()
    private val incomingLastPayloadIds = ConcurrentHashMap.newKeySet<Long>()
    private val outgoingFilePayloadIds = ConcurrentHashMap.newKeySet<Long>()
    private val outgoingFiles = ConcurrentHashMap<Long, File>()
    @Volatile private var advertising = false
    @Volatile private var discovering = false

    private val payloadCallback = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            if (payload.type == Payload.Type.FILE) {
                incomingFilePayloads[payload.id] = payload
            } else if (payload.type == Payload.Type.BYTES) {
                try {
                    val meta = JSONObject(String(payload.asBytes() ?: ByteArray(0), Charsets.UTF_8))
                    if (meta.optString("kind") == "sharebox-file-meta") {
                        val fileId = meta.getLong("payloadId")
                        incomingFileNames[fileId] = meta.optString("name", "received_file")
                        if (meta.optBoolean("isLast", false)) incomingLastPayloadIds.add(fileId)
                    }
                } catch (_: Exception) { }
            }
            callbacks.onPayloadReceived(endpointId, payload)
        }

        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) {
            val isTrackedFile = incomingFilePayloads.containsKey(update.payloadId) || outgoingFilePayloadIds.contains(update.payloadId)
            if (isTrackedFile) callbacks.onPayloadProgress(
                endpointId, update.payloadId, update.bytesTransferred,
                update.totalBytes, update.status
            )
            if (update.status == PayloadTransferUpdate.Status.SUCCESS || update.status == PayloadTransferUpdate.Status.FAILURE || update.status == PayloadTransferUpdate.Status.CANCELED) {
                outgoingFilePayloadIds.remove(update.payloadId)
                outgoingFiles.remove(update.payloadId)?.delete()
            }
            if (update.status == PayloadTransferUpdate.Status.SUCCESS) {
                val payload = incomingFilePayloads.remove(update.payloadId)
                val source = try { payload?.asFile()?.asJavaFile() } catch (_: Exception) { null }
                if (source != null && source.isFile) {
                    val receiveDir = File(appContext.getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS) ?: appContext.filesDir, "ShareBox").apply { mkdirs() }
                    val requestedName = safeFileName(incomingFileNames.remove(update.payloadId) ?: source.name)
                    var destination = File(receiveDir, requestedName)
                    var suffix = 1
                    while (destination.exists()) {
                        val dot = requestedName.lastIndexOf('.')
                        val candidate = if (dot > 0) requestedName.substring(0, dot) + " ($suffix)" + requestedName.substring(dot) else "$requestedName ($suffix)"
                        destination = File(receiveDir, candidate)
                        suffix++
                    }
                    try {
                        FileInputStream(source).use { input -> FileOutputStream(destination).use { output -> input.copyTo(output) } }
                        val isLast = incomingLastPayloadIds.remove(update.payloadId)
                        callbacks.onPayloadFileCompleted(endpointId, destination, destination.name, isLast)
                    } catch (error: Exception) {
                        callbacks.onStatus("ذخیره فایل دریافتی Nearby ناموفق بود: ${error.localizedMessage ?: error.javaClass.simpleName}")
                    }
                }
            }
        }
    }

    private val lifecycleCallback = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
            callbacks.onConnectionInitiated(endpointId, endpointNames[endpointId] ?: info.endpointName, info.authenticationToken)
            // ShareBox handles the connection decision in-app. The receiver only
            // advertises while its receive screen is active; the sender explicitly
            // selected this endpoint before requesting a connection.
            // Wait for explicit receiver approval in the ShareBox UI before accepting.
        }

        override fun onConnectionResult(endpointId: String, result: ConnectionResolution) {
            val success = result.status.isSuccess
            callbacks.onConnectionResult(
                endpointId, success,
                if (success) "اتصال Nearby برقرار شد." else "اتصال Nearby ناموفق بود: ${result.status.statusCode}"
            )
            if (success) {
                stopDiscovery()
                stopAdvertising()
            }
        }

        override fun onDisconnected(endpointId: String) {
            callbacks.onDisconnected(endpointId)
        }
    }

    private val discoveryCallback = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
            endpointNames[endpointId] = info.endpointName
            callbacks.onEndpointFound(endpointId, info.endpointName)
        }

        override fun onEndpointLost(endpointId: String) {
            endpointNames.remove(endpointId)
            callbacks.onEndpointLost(endpointId)
        }
    }

    fun startAdvertising(deviceName: String) {
        if (advertising) return
        val options = AdvertisingOptions.Builder().setStrategy(Strategy.P2P_CLUSTER).build()
        client.startAdvertising(deviceName, serviceId, lifecycleCallback, options)
            .addOnSuccessListener {
                advertising = true
                callbacks.onStatus("گوشی با Nearby در دسترس دستگاه‌های نزدیک قرار گرفت.")
            }
            .addOnFailureListener { error -> callbacks.onStatus("شروع معرفی Nearby ناموفق بود: ${error.localizedMessage ?: error.javaClass.simpleName}") }
    }

    fun startDiscovery() {
        if (discovering) return
        val options = DiscoveryOptions.Builder().setStrategy(Strategy.P2P_CLUSTER).build()
        client.startDiscovery(serviceId, discoveryCallback, options)
            .addOnSuccessListener {
                discovering = true
                callbacks.onStatus("جست‌وجوی Google Nearby فعال شد.")
            }
            .addOnFailureListener { error -> callbacks.onStatus("جست‌وجوی Nearby ناموفق بود: ${error.localizedMessage ?: error.javaClass.simpleName}") }
    }

    fun requestConnection(endpointId: String, localDeviceName: String) {
        client.requestConnection(localDeviceName, endpointId, lifecycleCallback)
            .addOnFailureListener { error -> callbacks.onStatus("درخواست اتصال Nearby ارسال نشد: ${error.localizedMessage ?: error.javaClass.simpleName}") }
    }

    /** Call only after the receiver-side app has decided to accept this ShareBox peer. */
    fun acceptConnection(endpointId: String) {
        client.acceptConnection(endpointId, payloadCallback)
            .addOnFailureListener { error -> callbacks.onStatus("پذیرش اتصال Nearby ناموفق بود: ${error.localizedMessage ?: error.javaClass.simpleName}") }
    }

    fun rejectConnection(endpointId: String) {
        client.rejectConnection(endpointId)
            .addOnFailureListener { error -> callbacks.onStatus("رد اتصال Nearby ناموفق بود: ${error.localizedMessage ?: error.javaClass.simpleName}") }
    }

    fun sendBytes(endpointId: String, bytes: ByteArray) {
        require(bytes.size <= ConnectionsClient.MAX_BYTES_DATA_SIZE) {
            "Nearby BYTES payload exceeds ${ConnectionsClient.MAX_BYTES_DATA_SIZE} bytes. Use a FILE payload for larger data."
        }
        client.sendPayload(endpointId, Payload.fromBytes(bytes))
            .addOnFailureListener { error -> callbacks.onStatus("ارسال داده Nearby ناموفق بود: ${error.localizedMessage ?: error.javaClass.simpleName}") }
    }

    /** Sends one original file as an independent Nearby FILE payload, preceded by a tiny name/ID manifest. */
    fun sendFile(endpointId: String, file: File, displayName: String, isLast: Boolean) {
        val filePayload = Payload.fromFile(file)
        val metadata = JSONObject().apply {
            put("kind", "sharebox-file-meta")
            put("payloadId", filePayload.id)
            put("name", safeFileName(displayName))
            put("size", file.length())
            put("isLast", isLast)
        }.toString().toByteArray(Charsets.UTF_8)
        try {
            Tasks.await(client.sendPayload(endpointId, Payload.fromBytes(metadata)))
            outgoingFilePayloadIds.add(filePayload.id)
            outgoingFiles[filePayload.id] = file
            Tasks.await(client.sendPayload(endpointId, filePayload))
        } catch (error: Exception) {
            outgoingFilePayloadIds.remove(filePayload.id)
            outgoingFiles.remove(filePayload.id)
            callbacks.onStatus("ارسال ${displayName} با Nearby ناموفق بود: ${error.localizedMessage ?: error.javaClass.simpleName}")
            throw error
        }
    }

    private fun safeFileName(value: String): String = value.substringAfterLast('/').substringAfterLast('\\')
        .replace(Regex("[\\x00-\\x1F]"), "_").take(180).ifBlank { "received_file" }

    fun stopDiscovery() {
        if (discovering) client.stopDiscovery()
        discovering = false
    }

    fun stopAdvertising() {
        if (advertising) client.stopAdvertising()
        advertising = false
    }

    fun disconnect(endpointId: String) {
        client.disconnectFromEndpoint(endpointId)
    }

    fun stopAll() {
        stopDiscovery()
        stopAdvertising()
        client.stopAllEndpoints()
        endpointNames.clear()
        incomingFilePayloads.clear()
        incomingFileNames.clear()
        incomingLastPayloadIds.clear()
        outgoingFilePayloadIds.clear()
        outgoingFiles.values.forEach { it.delete() }
        outgoingFiles.clear()
    }
}
