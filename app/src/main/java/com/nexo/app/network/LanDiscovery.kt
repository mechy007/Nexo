package com.nexo.app.network

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Log
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketException
import java.net.UnknownHostException
import java.util.Enumeration
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import com.nexo.app.model.AppConfig
import com.nexo.app.model.LanServerInfo

/**
 * LAN Bedrock server discovery.
 *
 * Sends a RakNet Unconnected Ping (0x01) on a single broadcast-enabled UDP socket
 * and listens for Unconnected Pong (0x1c) replies on that same socket, so replies
 * routed back to the source port are actually received.
 *
 * Protocol notes (compile-check item LAN-01): Bedrock LAN ping/pong packet format
 * and the exact magic bytes are not part of a published spec; the parser below
 * implements the commonly observed RakNet/LAN beacon shape and should be validated
 * against a real Bedrock server.
 */
class LanDiscovery(
    private val context: Context,
    private val config: AppConfig,
    private val dispatcher: kotlinx.coroutines.CoroutineDispatcher = kotlinx.coroutines.Dispatchers.Default,
) {

    private val wifiManager = context.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private var socket: DatagramSocket? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var _running = false

    val isScanning: Boolean
        get() = _running

    /**
     * Start scanning for LAN Bedrock servers. Sends discovery pings and emits
     * discovered servers on the returned flow until [stop] is called or
     * [config.multicastLockMs] elapses.
     *
     * Runs on [dispatcher] so blocking socket I/O never blocks the UI thread.
     * Cancellation is honored: [stop] closes the socket, which makes the blocking
     * [receive] throw [SocketException] and exit the loop.
     */
    suspend fun startScanning(): Flow<LanServerInfo> = flow {
        acquireLockAndSocket()
        _running = true
        if (socket == null) {
            // Cannot scan without a socket: release anything we acquired (lock, _running)
            // before bailing so we don't leak state. The try/finally below would not run
            // on this early return, so stop() is called explicitly here.
            stop()
            return@flow
        }
        try {
            sendDiscoveryPing()
            val buffer = ByteArray(65536)
            val deadline = System.currentTimeMillis() + config.multicastLockMs
            var lastPingMs = System.currentTimeMillis()
            while (_running && System.currentTimeMillis() < deadline) {
                try {
                    val packet = DatagramPacket(buffer, buffer.size)
                    socket?.soTimeout = 500
                    socket?.receive(packet)
                    val info = parseLanResponse(packet)
                    if (info != null) emit(info)
                } catch (e: SocketException) {
                    // Socket closed (stop was called).
                    if (_running) throw e
                    break
                } catch (e: IOException) {
                    // Transient; continue scanning.
                    continue
                }
                // Re-send ping every ~2 seconds during the scan window.
                val now = System.currentTimeMillis()
                if (now - lastPingMs >= 2000) {
                    sendDiscoveryPing()
                    lastPingMs = now
                }
            }
        } finally {
            stop()
        }
    }.flowOn(dispatcher)

    /** Acquire the MulticastLock and open a single broadcast-enabled UDP socket (best-effort). */
    private fun acquireLockAndSocket() {
        // MulticastLock: never crash on missing permission or a null wifiManager.
        try {
            multicastLock = wifiManager.createMulticastLock("NexoLanDiscovery").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (e: Exception) {
            multicastLock = null
        }

        // Single socket used for both sending pings and receiving pongs, so pongs
        // routed back to our source port are actually received.
        try {
            socket = DatagramSocket(null).apply {
                reuseAddress = true
                setBroadcast(true)
                // Prefer the configured discovery port; fall back to ephemeral if busy.
                try {
                    bind(InetSocketAddress(config.lanDiscoveryPort))
                } catch (_: Exception) {
                    // ephemeral port already bound by DatagramSocket(null)
                }
            }
        } catch (e: Exception) {
            socket = null
        }
    }

    /** Send RakNet 0x01 Unconnected Pings to the limited broadcast and every active
     * non-loopback IPv4 interface broadcast address on the Bedrock ports. */
    private fun sendDiscoveryPing() {
        try {
            val payload = LanPacketParser.buildUnconnectedPing(System.currentTimeMillis(), 0)
            val targets = mutableListOf<InetSocketAddress>()
            try {
                val broadcast = InetAddress.getByName("255.255.255.255")
                targets.add(InetSocketAddress(broadcast, config.lanBedrockPort))
                targets.add(InetSocketAddress(broadcast, 19133))
            } catch (_: UnknownHostException) {}
            // Active non-loopback IPv4 interface broadcast addresses.
            try {
                val interfaces: Enumeration<NetworkInterface> = NetworkInterface.getNetworkInterfaces()
                while (interfaces.hasMoreElements()) {
                    val ni = interfaces.nextElement()
                    if (!ni.isUp || ni.isLoopback) continue
                    for (ia in ni.interfaceAddresses) {
                        val addr = ia.address
                        if (addr !is Inet4Address) continue
                        val bcast = ia.broadcast
                        if (bcast != null) {
                            targets.add(InetSocketAddress(bcast, config.lanBedrockPort))
                            targets.add(InetSocketAddress(bcast, 19133))
                        }
                    }
                }
            } catch (_: Exception) {}
            for (target in targets) {
                try {
                    socket?.send(DatagramPacket(payload, payload.size, target))
                } catch (_: Exception) {}
            }
        } catch (e: IOException) {
            Log.w("Nexo", "Failed to send LAN discovery ping", e)
        }
    }

    /** Stop scanning and release the socket and MulticastLock. */
    fun stop() {
        _running = false
        try { multicastLock?.release() } catch (_: Exception) {}
        multicastLock = null
        try { socket?.close() } catch (_: Exception) {}
        socket = null
    }

    private fun parseLanResponse(packet: DatagramPacket): LanServerInfo? =
        LanPacketParser.parse(packet.data, packet.length, packet.address.hostAddress ?: "", packet.port)

    private companion object {
        /** The well-known Bedrock LAN server-list ping port. */
        const val BEDROCK_LAN_PORT = 19132
        /** The well-known LAN discovery broadcast port. */
        const val DISCOVERY_PORT = 7551
    }
}
