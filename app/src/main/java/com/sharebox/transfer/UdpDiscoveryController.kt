package com.sharebox.transfer

import android.content.Context
import android.net.wifi.WifiManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.InetSocketAddress
import java.net.SocketException
import java.util.concurrent.ConcurrentHashMap

/**
 * Lightweight LAN discovery for ShareBox. UDP is used only for discovery/control;
 * file bytes must always travel through the authenticated TCP transfer protocol.
 * Discovery is scoped to the current local network and expires stale peers.
 */
class UdpDiscoveryController(
    context: Context,
    private val servicePort: Int,
    private val discoveryPort: Int = DEFAULT_DISCOVERY_PORT,
    private val scope: CoroutineScope,
    private val listener: Listener
) {
    interface Listener {
        fun onPeerFound(peer: Peer)
        fun onPeerLost(deviceId: String)
        fun onError(message: String)
    }

    data class Peer(val deviceId: String, val deviceName: String, val avatarId: String, val address: InetAddress, val servicePort: Int, val lastSeenMs: Long)

    private val appContext = context.applicationContext
    private val wifi = appContext.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private val peers = ConcurrentHashMap<String, Peer>()
    private var socket: DatagramSocket? = null
    private var receiveJob: Job? = null
    private var announceJob: Job? = null
    private var cleanupJob: Job? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    @Volatile private var running = false
    private var localId = ""
    private var localName = "ShareBox"
    private var localAvatarId = "nova"

    @Synchronized
    fun start(deviceId: String, deviceName: String, avatarId: String = "nova") {
        if (running) return
        require(deviceId.isNotBlank()) { "deviceId must not be blank" }
        require(servicePort in 1..65535 && discoveryPort in 1..65535)
        localId = deviceId.take(96)
        localName = deviceName.replace(Regex("[\\r\\n\\u0000-\\u001f]"), "_").take(64).ifBlank { "ShareBox" }
        try {
            val s = DatagramSocket(null).apply {
                reuseAddress = true
                broadcast = true
                soTimeout = 1200
                bind(InetSocketAddress(discoveryPort))
            }
            socket = s
            multicastLock = wifi.createMulticastLock("ShareBoxUdpDiscovery").apply { setReferenceCounted(false); acquire() }
            running = true
            receiveJob = scope.launch(Dispatchers.IO) { receiveLoop(s) }
            announceJob = scope.launch(Dispatchers.IO) {
                while (isActive && running) {
                    announce(s)
                    delay(1000)
                }
            }
            cleanupJob = scope.launch(Dispatchers.IO) {
                while (isActive && running) {
                    val cutoff = System.currentTimeMillis() - PEER_TTL_MS
                    peers.entries.toList().forEach { (id, peer) ->
                        if (peer.lastSeenMs < cutoff && peers.remove(id, peer)) listener.onPeerLost(id)
                    }
                    delay(1000)
                }
            }
        } catch (e: Exception) {
            stop()
            listener.onError("شروع کشف UDP ناموفق بود: ${e.localizedMessage ?: e.javaClass.simpleName}")
        }
    }

    private suspend fun receiveLoop(s: DatagramSocket) {
        val buffer = ByteArray(MAX_PACKET_BYTES)
        while (running && !s.isClosed) {
            try {
                val packet = DatagramPacket(buffer, buffer.size)
                s.receive(packet)
                val json = JSONObject(String(packet.data, packet.offset, packet.length, Charsets.UTF_8))
                if (json.optString("kind") != "sharebox-discovery-v1") continue
                val id = json.optString("id")
                val port = json.optInt("port", -1)
                val name = json.optString("name", "ShareBox")
                val avatar = json.optString("avatar", "nova").takeIf { it in VALID_AVATARS } ?: "nova"
                if (id.isBlank() || id == localId || port !in 1..65535) continue
                val peer = Peer(id.take(96), name.take(64), avatar, packet.address, port, System.currentTimeMillis())
                val previous = peers.put(id, peer)
                if (previous == null || previous.address != peer.address || previous.servicePort != peer.servicePort || previous.deviceName != peer.deviceName || previous.avatarId != peer.avatarId) {
                    listener.onPeerFound(peer)
                }
            } catch (_: java.net.SocketTimeoutException) {
                // Periodic timeout keeps stop() responsive.
            } catch (e: SocketException) {
                if (running) listener.onError("سوکت کشف UDP بسته شد: ${e.localizedMessage ?: "خطا"}")
                break
            } catch (_: Exception) {
                // Ignore malformed or unrelated LAN broadcast packets.
            }
        }
    }

    private fun announce(s: DatagramSocket) {
        try {
            val data = JSONObject().apply {
                put("kind", "sharebox-discovery-v1")
                put("id", localId)
                put("name", localName)
                put("avatar", localAvatarId)
                put("port", servicePort)
                put("time", System.currentTimeMillis())
            }.toString().toByteArray(Charsets.UTF_8)
            if (data.size > MAX_PACKET_BYTES) return
            // Android may have no default broadcast route while Wi-Fi Direct is active.
            // Send separately to each real Wi-Fi/P2P interface's subnet broadcast.
            val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            var sent = false
            interfaces.asSequence()
                .filter { it.isUp && !it.isLoopback && (it.name.contains("wlan", true) || it.name.contains("wifi", true) || it.name.contains("p2p", true)) }
                .forEach { networkInterface ->
                    networkInterface.interfaceAddresses.forEach { interfaceAddress ->
                        val local = interfaceAddress.address
                        val broadcast = interfaceAddress.broadcast
                        if (local is Inet4Address && !local.isLoopbackAddress &&
                            broadcast is Inet4Address && !broadcast.isAnyLocalAddress) {
                            try {
                                DatagramSocket(null).use { sender ->
                                    sender.broadcast = true
                                    sender.bind(InetSocketAddress(local, 0))
                                    sender.send(DatagramPacket(data, data.size, broadcast, discoveryPort))
                                    sent = true
                                }
                            } catch (_: java.net.SocketException) {
                                // Continue with other Wi-Fi interfaces if one is unavailable.
                            }
                        }
                    }
                }
            // No Wi-Fi/P2P broadcast route is normal before joining a local network.
            // UDP is optional metadata and must never block QR or direct connections.
            if (!sent) return
        } catch (e: Exception) {
            if (running && e !is java.net.NoRouteToHostException) {
                listener.onError("ارسال اعلان UDP ناموفق بود: ${e.localizedMessage ?: e.javaClass.simpleName}")
            }
        }
    }

    fun currentPeers(): List<Peer> = peers.values.sortedBy { it.deviceName.lowercase() }

    @Synchronized
    fun stop() {
        running = false
        receiveJob?.cancel(); receiveJob = null
        announceJob?.cancel(); announceJob = null
        cleanupJob?.cancel(); cleanupJob = null
        try { socket?.close() } catch (_: Exception) { }
        socket = null
        try { multicastLock?.let { if (it.isHeld) it.release() } } catch (_: Exception) { }
        multicastLock = null
        peers.clear()
    }

    companion object {
        const val DEFAULT_DISCOVERY_PORT = 45871
        private const val MAX_PACKET_BYTES = 1200
        private const val PEER_TTL_MS = 5000L
        private val VALID_AVATARS = setOf("nova", "orbit", "fox", "kitten", "owl", "panda", "penguin", "bunny", "dragon", "koala", "raccoon", "star", "spark")
    }
}
