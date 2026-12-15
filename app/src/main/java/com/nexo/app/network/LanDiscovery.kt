package com.nexo.app.network

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketException
import java.net.UnknownHostException
import kotlin.math.min
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext
import com.nexo.app.model.AppConfig
import com.nexo.app.model.LanServerInfo

/**
 * LAN Bedrock server discovery.
 *
 * Sends a Bedrock LAN server-list ping to the broadcast address on port 19132
 * and listens for responses on port 7551. Emits [LanServerInfo] as servers respond.
 *
 * Protocol notes (compile-check item LAN-01): Bedrock LAN ping/pong packet format
 * and the exact magic bytes are not part of a published spec; the parser below
 * implements the commonly observed RakNet/LAN beacon shape and should be validated
 * against a real Bedrock server.
 */
class LanDiscovery(
    private val context: Context,
    private val config: AppConfig,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {

    private val wifiManager = context.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private var listenSocket: DatagramSocket? = null
    private var sendSocket: DatagramSocket? = null
    private var _isScanning = false
    private var _running = false

    val isScanning: Boolean
        get() = _isScanning

    /**
     * Start scanning for LAN Bedrock servers. Sends discovery pings and emits
     * discovered servers on the returned flow until [stop] is called or
     * [config.multicastLockMs] elapses.
     */
    fun startScanning(): Flow<LanServerInfo> = callbackFlow {
        try {
            startLockAndSockets()
            _running = true
            _isScanning = true
            sendDiscoveryPing()

            val buffer = ByteArray(65536)
            val handler = Handler(Looper.getMainLooper())
            val deadline = System.currentTimeMillis() + config.multicastLockMs
            while (_running && System.currentTimeMillis() < deadline) {
                try {
                    val packet = DatagramPacket(buffer, buffer.size)
                    listenSocket?.soTimeout = 1000
                    listenSocket?.receive(packet)
                    val info = parseLanResponse(packet)
                    if (info != null) {
                        handler.post { trySend(info) }
                    }
                } catch (e: SocketException) {
                    // Socket closed (stop was called).
                    if (_running) throw e
                    break
                } catch (e: IOException) {
                    // Transient; continue scanning.
                    continue
                }
                // Re-send ping periodically during the scan window.
                if (System.currentTimeMillis() % 3000 < 1000) {
                    sendDiscoveryPing()
                }
            }
        } finally {
            stop()
        }
    }

    private fun startLockAndSockets() {
        // Listening socket on the discovery port (7551).
        listenSocket = DatagramSocket(config.lanDiscoveryPort)
        listenSocket?.setBroadcast(true)
        listenSocket?.reuseAddress = true

        // Sending socket (bound to any ephemeral port).
        sendSocket = DatagramSocket()
        sendSocket?.setBroadcast(true)
    }

    /** Send a Bedrock LAN discovery ping to the broadcast address on port 19132. */
    private fun sendDiscoveryPing() {
        try {
            val broadcast = InetAddress.getByName("255.255.255.255")
            // Minimal Bedrock LAN ping payload. The exact format is unverified
            // (see COMPILE_CHECKS.md LAN-01); this is a best-effort beacon.
            val payload = "MCPE;Bedrock;NexoDiscovery".toByteArray()
            val packet = DatagramPacket(payload, payload.size, broadcast, config.lanBedrockPort)
            sendSocket?.send(packet)
        } catch (e: IOException) {
            Log.w("Nexo", "Failed to send LAN discovery ping", e)
        }
    }

    /** Stop scanning and release the sockets. */
    fun stop() {
        _isScanning = false
        try { listenSocket?.close() } catch (_: Exception) {}
        listenSocket = null
        try { sendSocket?.close() } catch (_: Exception) {}
        sendSocket = null
    }

    /**
     * Parse a raw Bedrock LAN response packet into a [LanServerInfo], or null if
     * it is not a recognizable server list ping/pong.
     */
    private fun parseLanResponse(packet: DatagramPacket): LanServerInfo? =
        LanPacketParser.parse(packet.data, packet.length, packet.address.hostAddress, packet.port)

    companion object {
        /** The well-known Bedrock LAN server-list ping port. */
        const val BEDROCK_LAN_PORT = 19132
        /** The well-known LAN discovery broadcast port. */
        const val DISCOVERY_PORT = 7551
    }
}
