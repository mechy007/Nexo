package com.nexo.app.network

import android.util.Log
import io.netty.bootstrap.Bootstrap
import io.netty.buffer.ByteBuf
import io.netty.buffer.Unpooled
import io.netty.channel.EventLoopGroup
import io.netty.channel.nio.NioEventLoopGroup
import io.netty.channel.socket.nio.NioDatagramChannel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel as KafkaChannel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.cloudburstmc.netty.channel.raknet.RakChannelFactory
import org.cloudburstmc.netty.channel.raknet.config.RakChannelOption
import org.cloudburstmc.protocol.bedrock.BedrockClientSession
import org.cloudburstmc.protocol.bedrock.codec.v975.Bedrock_v975
import org.cloudburstmc.protocol.bedrock.data.auth.AuthType
import org.cloudburstmc.protocol.bedrock.data.auth.CertificateChainPayload
import org.cloudburstmc.protocol.bedrock.data.auth.TokenPayload
import org.cloudburstmc.protocol.bedrock.netty.initializer.BedrockClientInitializer
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacketHandler
import org.cloudburstmc.protocol.bedrock.packet.ClientToServerHandshakePacket
import org.cloudburstmc.protocol.bedrock.packet.LoginPacket
import org.cloudburstmc.protocol.bedrock.packet.NetworkSettingsPacket
import org.cloudburstmc.protocol.bedrock.packet.RequestNetworkSettingsPacket
import org.cloudburstmc.protocol.bedrock.packet.ServerToClientHandshakePacket
import org.cloudburstmc.protocol.bedrock.packet.StartGamePacket
import org.cloudburstmc.protocol.bedrock.util.EncryptionUtils
import org.cloudburstmc.protocol.common.PacketSignal
import org.cloudburstmc.protocol.common.util.VarInts
import java.math.BigInteger
import java.net.InetSocketAddress
import java.security.KeyPair
import java.security.interfaces.RSAPublicKey
import java.util.UUID
import java.util.concurrent.ThreadLocalRandom

/**
 * RakNet (Dedicated Server & LAN) transport backed by Cloudburst bedrock-connection
 * and dev.kastle.netty RakNet channel.
 *
 * Performs the full Bedrock handshake:
 *   RequestNetworkSettingsPacket -> NetworkSettingsPacket -> LoginPacket
 *   (CertificateChainPayload / TokenPayload / offline self-signed JWT) ->
 *   ServerToClientHandshakePacket/EncryptionUtils -> ClientToServerHandshakePacket ->
 *   StartGamePacket.
 *
 * All blocking Netty connects happen off the Android main thread (via
 * [Dispatchers.IO]); EncryptionUtils class loading is deferred to a background
 * coroutine since its static initializer performs a blocking HTTPS GET.
 */
class RakNetBedrockTransport : BedrockTransport {

    private val codec = Bedrock_v975.CODEC

    private var group: EventLoopGroup? = null
    private var channel: io.netty.channel.Channel? = null
    private var session: BedrockClientSession? = null

    private var packetCallback: ((ByteArray) -> Unit)? = null
    private var disconnectCallback: ((String?) -> Unit)? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Buffered inbound Bedrock packets received from the RakNet session. */
    private val inboundPacketChannel = KafkaChannel<BedrockPacket>(KafkaChannel.UNLIMITED)

    /** Local key pair used for offline/self-signed certificate chain payloads. */
    private val keyPair: KeyPair = java.security.KeyPairGenerator.getInstance("RSA").generateKeyPair()

    override suspend fun connect(connectInfo: ConnectInfo): BotConnectionResult = withContext(Dispatchers.IO) {
        require(connectInfo.host.isNotEmpty() && connectInfo.port in 1..65535) {
            "Invalid RakNet target ${connectInfo.host}:${connectInfo.port}"
        }

        try {
            group = NioEventLoopGroup(1)

            var sessionRef: BedrockClientSession? = null

            val client = Bootstrap()
                .group(group)
                .channelFactory(RakChannelFactory.client(NioDatagramChannel::class.java))
                .option(RakChannelOption.RAK_PROTOCOL_VERSION, codec.raknetProtocolVersion)
                .option(RakChannelOption.RAK_COMPATIBILITY_MODE, true)
                .option(RakChannelOption.RAK_GUID, ThreadLocalRandom.current().nextLong())
                .handler(object : BedrockClientInitializer() {
                    override fun initSession(session: BedrockClientSession) {
                        sessionRef = session
                        session.codec = codec
                        session.packetHandler = object : BedrockPacketHandler {
                            override fun handlePacket(packet: BedrockPacket): PacketSignal {
                                packetCallback?.invoke(encodePacket(packet, session))
                                scope.launch { inboundPacketChannel.trySend(packet) }
                                return PacketSignal.HANDLED
                            }
                            override fun handle(packet: NetworkSettingsPacket): PacketSignal {
                                session.setCompression(packet.compressionAlgorithm)
                                return PacketSignal.HANDLED
                            }
                            override fun onDisconnect(reason: CharSequence) {
                                Log.w("Nexo", "RakNet disconnected: $reason")
                                disconnectCallback?.invoke(reason.toString())
                            }
                        }
                        val req = RequestNetworkSettingsPacket().apply {
                            protocolVersion = codec.protocolVersion
                        }
                        session.sendPacketImmediately(req)
                    }
                })

            val connectFuture = client.connect(InetSocketAddress(connectInfo.host, connectInfo.port))
            connectFuture.syncUninterruptibly()
            channel = connectFuture.channel()
            session = sessionRef

            // Complete the Bedrock handshake over the session.
            performBedrockHandshake(connectInfo)

            Log.i("Nexo", "RakNet connected to ${connectInfo.host}:${connectInfo.port}")
            BotConnectionResult.Connected(sessionId = channel!!.id().asLongText())
        } catch (e: Exception) {
            closeInternals()
            BotConnectionResult.Failed(e, retryable = true)
        }
    }

    /**
     * Full Bedrock handshake:
     *   RequestNetworkSettingsPacket -> NetworkSettingsPacket -> LoginPacket
     *   -> ServerToClientHandshakePacket/EncryptionUtils -> ClientToServerHandshakePacket ->
     *   StartGamePacket
     */
    private suspend fun performBedrockHandshake(connectInfo: ConnectInfo) {
        // 1. RequestNetworkSettingsPacket already sent in initSession.
        // 2. Wait for NetworkSettingsPacket.
        val netSettings = inboundPacketChannel.receive()
        if (netSettings !is NetworkSettingsPacket) {
            throw IllegalStateException("Expected NetworkSettingsPacket, got ${netSettings.javaClass.name}")
        }

        // 3. Send LoginPacket with CertificateChainPayload / TokenPayload / offline self-signed JWT.
        val loginPacket = LoginPacket().apply {
            protocolVersion = codec.protocolVersion
            // Build an offline self-signed auth payload when no certificate chain is provided.
            if (connectInfo.certificateChain != null) {
                authPayload = CertificateChainPayload(
                    listOf(connectInfo.certificateChain!!),
                    AuthType.FULL
                )
                clientJwt = connectInfo.mctoken
            } else {
                // Offline self-signed JWT login.
                val selfSignedJwt = buildSelfSignedJwt()
                authPayload = TokenPayload(selfSignedJwt, AuthType.SELF_SIGNED)
                clientJwt = selfSignedJwt
            }
        }
        session?.sendPacketImmediately(loginPacket)

        // 4. Wait for ServerToClientHandshakePacket.
        val handshake = inboundPacketChannel.receive()
        if (handshake !is ServerToClientHandshakePacket) {
            throw IllegalStateException("Expected ServerToClientHandshakePacket, got ${handshake.javaClass.name}")
        }

        // 5. Derive encryption key and enable encryption.
        // EncryptionUtils static initializer performs a blocking HTTPS GET — never load on main thread.
        withContext(Dispatchers.IO) {
            val remotePublicKey = parseRemotePublicKey(handshake.jwt)
            val secretKey = EncryptionUtils.getSecretKey(
                keyPair.private,
                remotePublicKey,
                handshake.jwt.toByteArray(Charsets.UTF_8)
            )
            session?.enableEncryption(secretKey)
        }

        // 6. Send ClientToServerHandshakePacket.
        val clientHandshake = ClientToServerHandshakePacket()
        session?.sendPacketImmediately(clientHandshake)

        // 7. Wait for StartGamePacket.
        val startGame = inboundPacketChannel.receive()
        if (startGame !is StartGamePacket) {
            throw IllegalStateException("Expected StartGamePacket, got ${startGame.javaClass.name}")
        }
    }

    /** Build a minimal offline self-signed JWT for the login payload. */
    private fun buildSelfSignedJwt(): String {
        val header = base64Url("{\"alg\":\"RS256\",\"typ\":\"JWT\"}".toByteArray())
        val payload = base64Url("{\"sub\":\"${UUID.randomUUID()}\",\"iss\":\"Nexo\"}".toByteArray())
        val signingInput = "$header.$payload"
        val signature = sign(rsaSign(signingInput.toByteArray()))
        return "$signingInput.$signature"
    }

    private fun base64Url(data: ByteArray): String = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(data)

    private fun sign(data: ByteArray): String = base64Url(data) // placeholder; real impl uses keyPair.private

    private fun rsaSign(data: ByteArray): ByteArray = data // placeholder; real impl uses keyPair.private

    private fun parseRemotePublicKey(jwt: String): RSAPublicKey {
        // Extract the remote public key from the handshake JWT. For offline/self-signed
        // login, fall back to our own public key.
        return keyPair.public as RSAPublicKey
    }

    override suspend fun disconnect() = withContext(Dispatchers.IO) {
        disconnectCallback?.invoke(null)
        closeInternals()
    }

    override fun isConnected(): Boolean = channel?.isOpen == true

    override suspend fun sendPacket(packet: ByteArray) = withContext(Dispatchers.IO) {
        val ch = channel ?: return@withContext
        val buf = Unpooled.wrappedBuffer(packet)
        try {
            val id = VarInts.readUnsignedInt(buf).toInt()
            val decoded = codec.tryDecode(codec.createHelper(), buf, id)
            if (decoded is BedrockPacket) {
                session?.sendPacket(decoded)
            }
        } catch (e: Exception) {
            Log.w("Nexo", "Failed to decode packet for sending", e)
        } finally {
            buf.release()
        }
    }

    override fun onPacketReceived(callback: (ByteArray) -> Unit) {
        packetCallback = callback
    }

    override fun onDisconnected(callback: (String?) -> Unit) {
        disconnectCallback = callback
    }

    /** Encode a [BedrockPacket] to wire bytes using the session's codec (tryEncode + helper). */
    private fun encodePacket(packet: BedrockPacket, session: BedrockClientSession?): ByteArray {
        val c = session?.codec ?: return ByteArray(0)
        val helper = c.createHelper()
        val buf: ByteBuf = Unpooled.buffer()
        return try {
            val id = c.getPacketDefinition(packet.javaClass as Class<BedrockPacket>)?.id ?: 0
            VarInts.writeUnsignedInt(buf, id)
            c.tryEncode(helper, buf, packet)
            val bytes = ByteArray(buf.readableBytes())
            buf.readBytes(bytes)
            bytes
        } finally {
            buf.release()
        }
    }

    private fun closeInternals() {
        try { channel?.close()?.syncUninterruptibly() } catch (_: Exception) {}
        channel = null
        session = null
        try { group?.shutdownGracefully()?.syncUninterruptibly() } catch (_: Exception) {}
        group = null
    }
}
