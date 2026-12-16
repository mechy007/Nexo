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
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec
import org.cloudburstmc.protocol.bedrock.data.auth.AuthType
import org.cloudburstmc.protocol.bedrock.data.auth.CertificateChainPayload
import org.cloudburstmc.protocol.bedrock.data.auth.TokenPayload
import org.cloudburstmc.protocol.bedrock.netty.initializer.BedrockClientInitializer
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacketHandler
import org.cloudburstmc.protocol.bedrock.packet.ClientCacheStatusPacket
import org.cloudburstmc.protocol.bedrock.packet.ClientToServerHandshakePacket
import org.cloudburstmc.protocol.bedrock.packet.DisconnectPacket
import org.cloudburstmc.protocol.bedrock.packet.LoginPacket
import org.cloudburstmc.protocol.bedrock.packet.NetworkSettingsPacket
import org.cloudburstmc.protocol.bedrock.packet.PlayStatusPacket
import org.cloudburstmc.protocol.bedrock.packet.RequestChunkRadiusPacket
import org.cloudburstmc.protocol.bedrock.packet.RequestNetworkSettingsPacket
import org.cloudburstmc.protocol.bedrock.packet.ResourcePackClientResponsePacket
import org.cloudburstmc.protocol.bedrock.packet.ResourcePacksInfoPacket
import org.cloudburstmc.protocol.bedrock.packet.ResourcePackStackPacket
import org.cloudburstmc.protocol.bedrock.packet.ServerToClientHandshakePacket
import org.cloudburstmc.protocol.bedrock.packet.SetLocalPlayerAsInitializedPacket
import org.cloudburstmc.protocol.bedrock.packet.StartGamePacket
import org.cloudburstmc.protocol.bedrock.util.EncryptionUtils
import org.cloudburstmc.protocol.common.PacketSignal
import org.cloudburstmc.protocol.common.util.VarInts
import com.nexo.app.network.BedrockCodecRegistry
import java.net.InetSocketAddress
import java.security.KeyPair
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

    private var group: EventLoopGroup? = null
    private var channel: io.netty.channel.Channel? = null
    private var session: BedrockClientSession? = null

    private var packetCallback: ((ByteArray) -> Unit)? = null
    private var disconnectCallback: ((String?) -> Unit)? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Buffered inbound Bedrock packets received from the RakNet session. */
    private val inboundPacketChannel = KafkaChannel<BedrockPacket>(KafkaChannel.UNLIMITED)

    /** Codec resolved for the negotiated protocol version (set during connect). */
    private lateinit var codec: BedrockCodec

    override suspend fun connect(connectInfo: ConnectInfo): BotConnectionResult = withContext(Dispatchers.IO) {
        require(connectInfo.host.isNotEmpty() && connectInfo.port in 1..65535) {
            "Invalid RakNet target ${connectInfo.host}:${connectInfo.port}"
        }

        try {
            group = NioEventLoopGroup(1)

            // Resolve the codec for the negotiated protocol version (instead of hardcoding v975).
            codec = BedrockCodecRegistry.codecFor(connectInfo.protocolVersion)

            // EC keypair for ECDH: reuse the authenticated sessionKeyPair so the LoginPacket
            // clientJwt and the derived encryption key are bound to the real Bedrock session.
            // EncryptionUtils class loading may do a blocking HTTPS GET, so keep it off the main
            // thread (we're already on Dispatchers.IO).
            val keyPair = connectInfo.sessionKeyPair ?: EncryptionUtils.createKeyPair()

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
            performBedrockHandshake(connectInfo, keyPair)

            Log.i("Nexo", "RakNet connected to ${connectInfo.host}:${connectInfo.port}")
            BotConnectionResult.Connected(sessionId = channel!!.id().asLongText())
        } catch (e: Exception) {
            closeInternals()
            BotConnectionResult.Failed(e, retryable = true)
        }
    }

    /**
     * Full Bedrock login state machine:
     *   RequestNetworkSettingsPacket -> NetworkSettingsPacket -> LoginPacket
     *   (CertificateChainPayload / TokenPayload / offline SELF_SIGNED JWT signed by sessionKeyPair)
     *   -> ServerToClientHandshakePacket -> ECDH key derivation -> ClientToServerHandshakePacket
     *   -> (loop) PlayStatus(LOGIN_SUCCESS) / ResourcePacksInfo -> HAVE_ALL_PACKS /
     *      ResourcePackStack -> COMPLETED -> StartGamePacket
     *   -> SetLocalPlayerAsInitializedPacket(runtimeEntityId) + RequestChunkRadiusPacket +
     *      ClientCacheStatusPacket(false)
     */
    private suspend fun performBedrockHandshake(connectInfo: ConnectInfo, keyPair: KeyPair) {
        // 1. RequestNetworkSettingsPacket already sent in initSession.
        // 2. Wait for NetworkSettingsPacket.
        val netSettings = inboundPacketChannel.receive()
        if (netSettings !is NetworkSettingsPacket) {
            throw IllegalStateException("Expected NetworkSettingsPacket, got ${netSettings.javaClass.name}")
        }

        // 3. Send LoginPacket. clientJwt is an ES384 JWT signed by the session key pair
        //    (x5u header = its public key); valid for all auth payload types.
        val clientJwt = BedrockJwtHelpers.buildSelfSignedJwt(keyPair, connectInfo.worldNonce)
        val loginPacket = LoginPacket().apply {
            protocolVersion = codec.protocolVersion
            this.clientJwt = clientJwt
            authPayload = when {
                connectInfo.certificateChain != null -> CertificateChainPayload(
                    listOf(connectInfo.certificateChain!!),
                    AuthType.FULL
                )
                connectInfo.multiplayerToken != null -> TokenPayload(connectInfo.multiplayerToken, AuthType.FULL)
                else -> TokenPayload(clientJwt, AuthType.SELF_SIGNED)
            }
        }
        session?.sendPacketImmediately(loginPacket)

        // 4. Wait for ServerToClientHandshakePacket.
        val handshake = inboundPacketChannel.receive()
        if (handshake !is ServerToClientHandshakePacket) {
            throw IllegalStateException("Expected ServerToClientHandshakePacket, got ${handshake.javaClass.name}")
        }

        // 5. Derive encryption key from the server's ephemeral EC public key (x5u in the JWT
        // header) and the salt from the JWT payload, then enable encryption on the session.
        withContext(Dispatchers.IO) {
            val remotePublicKey = BedrockJwtHelpers.parseRemotePublicKey(handshake.jwt)
            val salt = BedrockJwtHelpers.parseSaltFromJwt(handshake.jwt)
            val secretKey = EncryptionUtils.getSecretKey(keyPair.private, remotePublicKey, salt)
            session?.enableEncryption(secretKey)
        }

        // 6. Send ClientToServerHandshakePacket.
        val clientHandshake = ClientToServerHandshakePacket()
        session?.sendPacketImmediately(clientHandshake)

        // 7. Login state machine: real servers interleave PlayStatus and resource-pack exchanges
        //    before StartGamePacket arrives; handle them until StartGame.
        while (true) {
            val packet = inboundPacketChannel.receive()
            when (packet) {
                is PlayStatusPacket -> {
                    if (packet.status != PlayStatusPacket.Status.LOGIN_SUCCESS) {
                        throw IllegalStateException("Bedrock login failed: ${packet.status}")
                    }
                }
                is ResourcePacksInfoPacket -> {
                    // Accept all server resource packs without downloading them.
                    session?.sendPacketImmediately(ResourcePackClientResponsePacket().apply {
                        status = ResourcePackClientResponsePacket.Status.HAVE_ALL_PACKS
                    })
                }
                is ResourcePackStackPacket -> {
                    session?.sendPacketImmediately(ResourcePackClientResponsePacket().apply {
                        status = ResourcePackClientResponsePacket.Status.COMPLETED
                    })
                }
                is StartGamePacket -> {
                    // Client initialization after spawn.
                    session?.sendPacketImmediately(SetLocalPlayerAsInitializedPacket().apply {
                        runtimeEntityId = packet.runtimeEntityId
                    })
                    session?.sendPacketImmediately(RequestChunkRadiusPacket().apply {
                        radius = 4
                    })
                    session?.sendPacketImmediately(ClientCacheStatusPacket().apply {
                        isSupported = false
                    })
                    return
                }
                is DisconnectPacket -> {
                    throw IllegalStateException("Disconnected during Bedrock handshake: ${packet.reason}")
                }
                else -> { /* ignore unrelated packets during the login sequence */ }
            }
        }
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
