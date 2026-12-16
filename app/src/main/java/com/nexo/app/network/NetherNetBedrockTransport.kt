package com.nexo.app.network

import android.util.Log
import io.netty.buffer.ByteBuf
import io.netty.buffer.Unpooled
import io.netty.channel.AbstractChannel
import io.netty.channel.AbstractChannel.AbstractUnsafe
import io.netty.channel.ChannelConfig
import io.netty.channel.ChannelMetadata
import io.netty.channel.ChannelOutboundBuffer
import io.netty.channel.ChannelPromise
import io.netty.channel.DefaultChannelConfig
import io.netty.channel.EventLoop
import io.netty.util.concurrent.ImmediateEventExecutor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel as KotlinChannel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec
import org.cloudburstmc.protocol.bedrock.data.auth.AuthType
import org.cloudburstmc.protocol.bedrock.data.auth.CertificateChainPayload
import org.cloudburstmc.protocol.bedrock.data.auth.TokenPayload
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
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
import com.nexo.app.network.BedrockCodecRegistry
import dev.kastle.netty.channel.nethernet.signaling.NetherNetClientSignaling
import dev.kastle.netty.channel.nethernet.signaling.NetherNetDiscoverySignaling
import dev.kastle.netty.channel.nethernet.signaling.NetherNetXboxRpcSignaling
import dev.kastle.netty.channel.nethernet.signaling.NetherNetXboxSignaling
import tel.schich.libdatachannel.DataChannel
import tel.schich.libdatachannel.DataChannelCallback
import tel.schich.libdatachannel.DataChannelInitSettings
import tel.schich.libdatachannel.DataChannelReliability
import tel.schich.libdatachannel.PeerConnection
import tel.schich.libdatachannel.PeerConnectionConfiguration
import tel.schich.libdatachannel.SessionDescriptionType
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.SocketAddress
import java.net.URI
import java.nio.ByteBuffer
import java.security.KeyPair
import javax.crypto.Cipher
import java.util.zip.Deflater
import java.util.zip.Inflater

/**
 * NetherNet (Xbox Live friend worlds & NetherNet Realms/LAN) transport.
 *
 * Builds a custom Netty [AbstractChannel] over [tel.schich.libdatachannel.PeerConnection]
 * and [tel.schich.libdatachannel.DataChannel] with VarInt-framed Bedrock packets and zlib raw
 * decompression.
 *
 * Signaling uses Kastle's [NetherNetXboxSignaling] (Xbox Live friend worlds) or
 * [NetherNetXboxRpcSignaling] (Realms NETHERNET_JSONRPC), both of which implement
 * [NetherNetClientSignaling]. [NetherNetDiscoverySignaling] is LAN-only and is not used here.
 *
 * All WebRTC/Netty work runs off the Android main thread ([Dispatchers.IO]).
 */
class NetherNetBedrockTransport : BedrockTransport {

    /** Codec resolved for the negotiated protocol version (set during connect). */
    private lateinit var codec: BedrockCodec

    /** Whether outbound/inbound frames are compressed (enabled after NetworkSettingsPacket). */
    private var compressionEnabled = false
    /** Compression threshold from NetworkSettingsPacket (packets smaller than this are sent raw). */
    private var compressionThreshold = 0

    private var peerConnection: PeerConnection? = null
    private var reliableChannel: DataChannel? = null
    private var unreliableChannel: DataChannel? = null

    private var nettyChannel: NetherNetDataChannel? = null

    private var packetCallback: ((ByteArray) -> Unit)? = null
    private var disconnectCallback: ((String?) -> Unit)? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Buffered inbound Bedrock packets received from the WebRTC data channel. */
    private val inboundPacketChannel = KotlinChannel<BedrockPacket>(KotlinChannel.UNLIMITED)

    /** Cipher for encrypting outbound Bedrock frames after the handshake. */
    private var outboundCipher: Cipher? = null
    /** Cipher for decrypting inbound Bedrock frames after the handshake. */
    private var inboundCipher: Cipher? = null
    /** True once encryption has been negotiated (after ClientToServerHandshakePacket). */
    private var encryptionEnabled = false

    /** Accumulator for multi-segment NetherNet messages. */
    private val segmentBuffers = mutableMapOf<Long, ByteArrayOutputStream>()

    override suspend fun connect(connectInfo: ConnectInfo): BotConnectionResult = withContext(Dispatchers.IO) {
        try {
            // Resolve the codec for the negotiated protocol version (instead of hardcoding v975).
            codec = BedrockCodecRegistry.codecFor(connectInfo.protocolVersion)
            // EC keypair for ECDH: reuse the authenticated sessionKeyPair so the LoginPacket clientJwt
            // and the derived encryption key are bound to the real Bedrock session.
            val keyPair = connectInfo.sessionKeyPair ?: EncryptionUtils.createKeyPair()

            val signaling = buildSignaling(connectInfo)
            val networkId = connectInfo.networkId ?: connectInfo.friendXuid ?: connectInfo.realmsWorldId?.toString() ?: "nexo"
            val connectionId = System.currentTimeMillis()
            // peerId (PmsgId) and worldNonce are available on ConnectInfo for
            // JSON-RPC signaling addressing and Bedrock login payload binding.
            Log.d("Nexo", "NetherNet connect: networkId=$networkId peerId=${connectInfo.peerId} nonce=${connectInfo.worldNonce}")

            // Get ICE servers from signaling, using the target network ID.
            val iceFut = signaling.connect(connectInfo.toSocketAddress(networkId))
            val iceServers = iceFut.get()
            val iceUris = iceServers.flatMap { it.urls().map { URI(it) } }

            val pc = PeerConnection.createPeer(
                PeerConnectionConfiguration.DEFAULT.withIceServers(iceUris),
                ImmediateEventExecutor.INSTANCE
            )

            // Register signal handler to receive remote SDP/candidates.
            signaling.setSignalHandler(connectionId) { signalData ->
                handleIncomingSignal(signalData, pc)
            }

            // Register local description callback -> send SDP offer via signaling to the target peer.
            pc.onLocalDescription.register { _, sdp, type ->
                Log.d("Nexo", "Local description: $type")
                signaling.sendSignal(networkId, "CONNECTREQUEST $connectionId $sdp")
            }

            // Register local candidate callback -> send ICE candidate via signaling to the target peer.
            pc.onLocalCandidate.register { _, candidate, _ ->
                Log.d("Nexo", "Local candidate: $candidate")
                signaling.sendSignal(networkId, "CANDIDATEADD $connectionId $candidate")
            }

            pc.onStateChange.register { _, state ->
                Log.d("Nexo", "PeerConnection state: $state")
            }

            reliableChannel = pc.createDataChannel(
                "ReliableDataChannel",
                DataChannelInitSettings.DEFAULT.withProtocol("ReliableDataChannel")
            )
            unreliableChannel = pc.createDataChannel(
                "UnreliableDataChannel",
                DataChannelInitSettings.DEFAULT
                    .withReliability(DataChannelReliability.DEFAULT.withUnordered(true).withUnreliable(true).withMaxRetransmits(0))
            )
            // Use local vals so the mutable properties are not re-read after null-checks.
            val reliable = reliableChannel!!
            val unreliable = unreliableChannel!!

            setupDataChannel(reliable)
            setupDataChannel(unreliable)

            peerConnection = pc

            // Wrap the data channels in a custom Netty AbstractChannel. Framing/compression is
            // handled manually (see encodePacket / decodeFrame / sendNetherNet), not via a Netty pipeline.
            val dataChannel = NetherNetDataChannel(pc, reliable, unreliable)

            nettyChannel = dataChannel

            // Perform the Bedrock handshake over the channel.
            performBedrockHandshake(connectInfo, keyPair)

            Log.i("Nexo", "NetherNet connected to $networkId")
            BotConnectionResult.Connected(dataChannel.id().toString())
        } catch (e: Exception) {
            closeInternals()
            BotConnectionResult.Failed(e, retryable = true)
        }
    }

    private fun buildSignaling(connectInfo: ConnectInfo): NetherNetClientSignaling {
        // NetherNet signaling authenticates with the Minecraft session "MCToken ..." header.
        val mctoken = connectInfo.mctoken ?: connectInfo.accessToken ?: ""
        return when {
            connectInfo.signallingProtocol == "jsonrpc" ->
                // Address JSON-RPC signaling to the host's PmsgId (peerId).
                NetherNetXboxRpcSignaling(connectInfo.peerId ?: connectInfo.networkId ?: "nexo", mctoken)
            connectInfo.realmsWorldId != null ->
                NetherNetXboxRpcSignaling(mctoken)
            else ->
                NetherNetXboxSignaling(mctoken)
        }
    }

    private fun handleIncomingSignal(signalData: String, pc: PeerConnection) {
        val parts = signalData.split(" ", limit = 3)
        if (parts.isEmpty()) return
        when (parts[0]) {
            "CONNECTRESPONSE" -> {
                if (parts.size >= 3) {
                    val sdp = parts[2]
                    Log.d("Nexo", "Received CONNECTRESPONSE SDP")
                    pc.setRemoteDescription(sdp, SessionDescriptionType.ANSWER)
                }
            }
            "CANDIDATEADD" -> {
                if (parts.size >= 3) {
                    val candidate = parts[2]
                    Log.d("Nexo", "Received CANDIDATEADD")
                    pc.addRemoteCandidate(candidate)
                }
            }
            "CONNECTERROR" -> {
                Log.w("Nexo", "Signaling connect error: ${parts.getOrElse(1) { "" }}")
                disconnectCallback?.invoke(parts.getOrElse(1) { "connect error" })
            }
            else -> Log.d("Nexo", "Unknown signal: $signalData")
        }
    }

    private fun setupDataChannel(dc: DataChannel) {
        dc.onMessage.register(DataChannelCallback.Message.handleBinary { channel, buffer ->
            val bytes = bufferToByteArray(buffer)
            onDataChannelMessage(bytes)
        })
        dc.onBufferedAmountLow.register { }
    }

    private fun onDataChannelMessage(bytes: ByteArray) {
        if (bytes.isEmpty()) return

        // Decrypt inbound frames once encryption has been negotiated.
        val decrypted = if (encryptionEnabled) {
            inboundCipher?.let { cipher ->
                try {
                    cipher.doFinal(bytes)
                } catch (e: Exception) {
                    Log.w("Nexo", "Failed to decrypt inbound frame", e)
                    bytes
                }
            } ?: bytes
        } else bytes

        // NetherNet frames each Netty ByteBuf with a 1-byte reverse segment count prefix.
        // Prefix byte: (segments - 1 - i), where 0 = final segment.
        val prefix = (decrypted[0].toInt() and 0xFF)
        val payload = decrypted.copyOfRange(1, decrypted.size)

        // Accumulate multi-segment messages until we see the final segment (prefix == 0).
        val complete = synchronized(this) {
            val baos = segmentBuffers.getOrPut(0L) { ByteArrayOutputStream() }
            baos.write(payload, 0, payload.size)
            if (prefix != 0) {
                null // more segments coming
            } else {
                segmentBuffers.remove(0L)
                baos.toByteArray()
            }
        }

        if (complete == null) return

        // VarInt length-prefixed frame(s) within the reassembled message.
        var offset = 0
        while (offset < complete.size) {
            val frameLength = readVarInt(complete, offset) ?: return
            val headerSize = varIntSize(frameLength)
            offset += headerSize
            if (offset + frameLength > complete.size) return
            val frameBytes = complete.copyOfRange(offset, offset + frameLength)
            offset += frameLength

            // Decompress (zlib raw) then decode the Bedrock packet.
            val decoded = decodeFrame(frameBytes)
            if (decoded != null) {
                scope.launch { inboundPacketChannel.trySend(decoded) }
                packetCallback?.invoke(encodePacket(decoded))
            }
        }
    }

    /**
     * Decode a Bedrock packet from a reassembled frame.
     *
     * Frame layout after segment reassembly (compression enabled):
     *   VarInt uncompressed length | 1-byte compression header | data
     * Compression header: 0xff = raw/uncompressed (NONE), 0x00 = raw deflate (ZLIB).
     * Prior to [NetworkSettingsPacket] frames have no compression header (legacy uncompressed).
     * After [NetworkSettingsPacket] the header is always present; below-threshold packets use 0xff
     * and are sent raw so the decoder knows not to inflate them.
     */
    private fun decodeFrame(frameBytes: ByteArray): BedrockPacket? {
        var payload: ByteArray = frameBytes
        var compressed = false

        if (compressionEnabled) {
            if (payload.isEmpty()) {
                Log.w("Nexo", "Compressed frame with no compression header")
                return null
            }
            val header = payload[0].toInt() and 0xFF
            payload = payload.copyOfRange(1, payload.size)
            when (header) {
                0xFF.toInt() -> { /* raw/uncompressed */ }
                0x00.toInt() -> { compressed = true }
                else -> {
                    Log.w("Nexo", "Unknown compression header: $header")
                    return null
                }
            }
        }

        val data: ByteArray = (if (compressed) {
            val inflater = Inflater(true) // raw deflate (no zlib header)
            inflater.setInput(payload)
            val decompressed = ByteArray(65536)
            try {
                val len = inflater.inflate(decompressed)
                if (len <= 0) {
                    Log.w("Nexo", "Raw deflate decompression produced no data")
                    null
                } else {
                    decompressed.copyOfRange(0, len)
                }
            } catch (e: Exception) {
                Log.w("Nexo", "Failed to raw-deflate decompress Bedrock frame", e)
                null
            } finally {
                inflater.end()
            }
        } else {
            payload
        }) ?: return null

        val packetBuf = Unpooled.wrappedBuffer(data)
        return try {
            val id = org.cloudburstmc.protocol.common.util.VarInts.readUnsignedInt(packetBuf).toInt()
            codec.tryDecode(codec.createHelper(), packetBuf, id)
        } catch (e: Exception) {
            Log.w("Nexo", "Failed to decode Bedrock packet", e)
            null
        } finally {
            packetBuf.release()
        }
    }

    /** Encode a [BedrockPacket] to wire bytes using the real BedrockCodec API (tryEncode + helper). */
    private fun encodePacket(packet: BedrockPacket): ByteArray {
        val helper = codec.createHelper()
        val buf: ByteBuf = Unpooled.buffer()
        return try {
            val packetClass: Class<BedrockPacket> = packet.javaClass as Class<BedrockPacket>
            val id = codec.getPacketDefinition(packetClass)?.id ?: return ByteArray(0)
            org.cloudburstmc.protocol.common.util.VarInts.writeUnsignedInt(buf, id)
            codec.tryEncode(helper, buf, packet)
            val bytes = ByteArray(buf.readableBytes())
            buf.readBytes(bytes)
            bytes
        } finally {
            buf.release()
        }
    }

    /**
     * Frame an already codec-encoded packet for the wire:
     *   1-byte segment prefix (0x00 = final segment) |
     *   VarInt length (header byte + payload) |
     *   [1-byte compression header |] payload   (header only when compression is enabled)
     * Compression header: 0xff = raw/uncompressed (NONE), 0x00 = raw deflate (ZLIB).
     * Below-threshold packets are sent raw with a 0xff header so the decoder can tell them apart.
     * Prior to [NetworkSettingsPacket] (compression disabled) no header byte is written.
     */
    private fun frameOutbound(encoded: ByteArray): ByteArray {
        val payload: ByteArray
        val header: Byte?
        if (compressionEnabled) {
            val (p, h) = if (encoded.size >= compressionThreshold) {
                deflateRaw(encoded) to 0x00.toByte()
            } else {
                encoded to 0xFF.toByte()
            }
            payload = p
            header = h
        } else {
            payload = encoded
            header = null
        }
        val framedPayloadSize = payload.size + (if (header != null) 1 else 0)
        val lengthBuf = ByteArray(varIntSize(framedPayloadSize))
        writeVarInt(lengthBuf, 0, framedPayloadSize)
        val framed = ByteArray(lengthBuf.size + 1 + framedPayloadSize)
        framed[0] = 0x00 // final segment
        System.arraycopy(lengthBuf, 0, framed, 1, lengthBuf.size)
        var offset = 1 + lengthBuf.size
        if (header != null) {
            framed[offset] = header
            offset++
        }
        System.arraycopy(payload, 0, framed, offset, payload.size)
        return framed
    }

    /** Raw-deflate (nowrap) compression, matching Inflater(true) used in decodeFrame. */
    private fun deflateRaw(input: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, true)
        deflater.setInput(input)
        deflater.finish()
        val buffer = ByteArray(65536)
        val len = deflater.deflate(buffer)
        deflater.end()
        return buffer.copyOfRange(0, len)
    }

    /**
     * Perform the Bedrock login state machine over the channel:
     *   RequestNetworkSettingsPacket -> NetworkSettingsPacket -> LoginPacket
     *   (CertificateChainPayload / TokenPayload / offline SELF_SIGNED JWT signed by sessionKeyPair)
     *   -> ServerToClientHandshakePacket -> ECDH key derivation -> ClientToServerHandshakePacket
     *   -> (loop) PlayStatus(LOGIN_SUCCESS) / ResourcePacksInfo -> HAVE_ALL_PACKS /
     *      ResourcePackStack -> COMPLETED -> StartGamePacket
     *   -> SetLocalPlayerAsInitializedPacket(runtimeEntityId) + RequestChunkRadiusPacket +
     *      ClientCacheStatusPacket(false)
     */
    private suspend fun performBedrockHandshake(connectInfo: ConnectInfo, keyPair: KeyPair) {
        // 1. Send RequestNetworkSettingsPacket
        val req = RequestNetworkSettingsPacket().apply {
            protocolVersion = codec.protocolVersion
        }
        sendBedrockPacket(req)

        // 2. Wait for NetworkSettingsPacket.
        val netSettings = inboundPacketChannel.receive()
        if (netSettings !is NetworkSettingsPacket) {
            throw IllegalStateException("Expected NetworkSettingsPacket, got ${netSettings.javaClass.name}")
        }
        // Apply compression settings from NetworkSettingsPacket. Outbound/inbound frames stay
        // uncompressed until this point; after it we use VarInt length framing + raw deflate.
        compressionThreshold = netSettings.compressionThreshold
        compressionEnabled = netSettings.compressionAlgorithm != org.cloudburstmc.protocol.bedrock.data.PacketCompressionAlgorithm.NONE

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
        sendBedrockPacket(loginPacket)

        // 4. Wait for ServerToClientHandshakePacket.
        val handshake = inboundPacketChannel.receive()
        if (handshake !is ServerToClientHandshakePacket) {
            throw IllegalStateException("Expected ServerToClientHandshakePacket, got ${handshake.javaClass.name}")
        }

        // 5. Derive encryption key from the server's ephemeral EC public key (x5u in the JWT
        // header) and the salt from the JWT payload, then prepare AES/CFB8 ciphers.
        withContext(Dispatchers.IO) {
            val remotePublicKey = BedrockJwtHelpers.parseRemotePublicKey(handshake.jwt)
            val salt = BedrockJwtHelpers.parseSaltFromJwt(handshake.jwt)
            val secretKey = EncryptionUtils.getSecretKey(keyPair.private, remotePublicKey, salt)
            outboundCipher = EncryptionUtils.createCipher(false, true, secretKey)   // AES/CFB8 encryption
            inboundCipher = EncryptionUtils.createCipher(false, false, secretKey)  // AES/CFB8 decryption
        }

        // 6. Send ClientToServerHandshakePacket (still unencrypted).
        val clientHandshake = ClientToServerHandshakePacket()
        sendBedrockPacket(clientHandshake)

        // 7. Enable encryption for all subsequent frames.
        encryptionEnabled = true

        // 8. Login state machine: real servers interleave PlayStatus and resource-pack exchanges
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
                    sendBedrockPacket(ResourcePackClientResponsePacket().apply {
                        status = ResourcePackClientResponsePacket.Status.HAVE_ALL_PACKS
                    })
                }
                is ResourcePackStackPacket -> {
                    sendBedrockPacket(ResourcePackClientResponsePacket().apply {
                        status = ResourcePackClientResponsePacket.Status.COMPLETED
                    })
                }
                is StartGamePacket -> {
                    // Client initialization after spawn.
                    sendBedrockPacket(SetLocalPlayerAsInitializedPacket().apply {
                        runtimeEntityId = packet.runtimeEntityId
                    })
                    sendBedrockPacket(RequestChunkRadiusPacket().apply {
                        radius = 4
                    })
                    sendBedrockPacket(ClientCacheStatusPacket().apply {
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

    private suspend fun sendBedrockPacket(packet: org.cloudburstmc.protocol.bedrock.packet.BedrockPacket) {
        val encoded = encodePacket(packet)
        var frame = frameOutbound(encoded)
        if (encryptionEnabled) {
            outboundCipher?.let { cipher ->
                frame = try {
                    cipher.doFinal(frame)
                } catch (e: Exception) {
                    Log.w("Nexo", "Failed to encrypt outbound frame", e)
                    frame
                }
            }
        }
        val direct = ByteBuffer.allocateDirect(frame.size)
        direct.put(frame)
        direct.flip()
        reliableChannel?.sendMessage(direct)
    }

    private fun readVarInt(data: ByteArray, offset: Int): Int? {
        var result = 0
        for (i in 0 until 5) {
            if (offset + i >= data.size) return null
            val b = data[offset + i].toInt() and 0xFF
            result = result or ((b and 0x7F) shl (i * 7))
            if (b and 0x80 == 0) return result
        }
        return null
    }

    private fun varIntSize(value: Int): Int {
        if (value == 0) return 1
        var size = 0
        var v = value
        while (v != 0) {
            v = v ushr 7
            size++
        }
        return size
    }

    private fun writeVarInt(buf: ByteArray, offset: Int, value: Int) {
        var v = value
        var i = offset
        while (true) {
            if ((v and -128) == 0) {
                buf[i] = v.toByte()
                return
            }
            buf[i] = ((v and 0x7F) or 0x80).toByte()
            v = v ushr 7
            i++
        }
    }

    private fun bufferToByteArray(buffer: java.nio.ByteBuffer): ByteArray {
        buffer.rewind()
        val bytes = ByteArray(buffer.remaining())
        buffer.get(bytes)
        return bytes
    }

    override suspend fun disconnect() = withContext(Dispatchers.IO) {
        disconnectCallback?.invoke(null)
        closeInternals()
    }

    override fun isConnected(): Boolean = nettyChannel?.isOpen == true

    override suspend fun sendPacket(packet: ByteArray): Unit = withContext(Dispatchers.IO) {
        val buf = Unpooled.wrappedBuffer(packet)
        try {
            val id = org.cloudburstmc.protocol.common.util.VarInts.readUnsignedInt(buf).toInt()
            val decoded = codec.tryDecode(codec.createHelper(), buf, id)
            if (decoded is BedrockPacket) {
                sendBedrockPacket(decoded)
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

    private fun closeInternals() {
        try { nettyChannel?.close()?.syncUninterruptibly() } catch (_: Exception) {}
        nettyChannel = null
        try { reliableChannel?.close() } catch (_: Exception) {}
        reliableChannel = null
        try { unreliableChannel?.close() } catch (_: Exception) {}
        unreliableChannel = null
        try { peerConnection?.close() } catch (_: Exception) {}
        peerConnection = null
        scope.coroutineContext[Job]?.cancel()
    }

    companion object {
        /** The well-known LAN NetherNet discovery port. */
        const val DISCOVERY_PORT = 7551
    }

    /**
     * Custom Netty [AbstractChannel] wrapping a WebRTC [PeerConnection] + [DataChannel].
     *
     * Outbound writes go through DataChannel.sendMessage(direct ByteBuffer).
     * Inbound messages are delivered via pipeline.fireChannelRead from onDataChannelMessage.
     */
    private inner class NetherNetDataChannel(
        private val peerConnection: PeerConnection,
        private val reliableChannel: DataChannel,
        private val unreliableChannel: DataChannel
    ) : AbstractChannel(null) {

        override fun newUnsafe(): AbstractUnsafe = NetherNetDataChannelUnsafe()

        override fun config(): ChannelConfig = DefaultChannelConfig(this)

        override fun metadata(): ChannelMetadata = ChannelMetadata(false)

        override fun isCompatible(eventLoop: EventLoop): Boolean = true

        override fun isActive(): Boolean = reliableChannel.isOpen

        override fun isOpen(): Boolean = reliableChannel.isOpen

        override fun localAddress0(): SocketAddress = InetSocketAddress(0)

        override fun remoteAddress0(): SocketAddress = InetSocketAddress(0)

        override fun doBind(localAddress: SocketAddress): Unit {}

        override fun doDisconnect(): Unit = doClose()

        override fun doClose(): Unit {
            try { reliableChannel.close() } catch (_: Exception) {}
            try { unreliableChannel.close() } catch (_: Exception) {}
            try { peerConnection.close() } catch (_: Exception) {}
        }

        override fun doBeginRead(): Unit {}

        override fun doWrite(msgs: ChannelOutboundBuffer): Unit {
            while (true) {
                val msg = msgs.current()
                if (msg == null) break
                val buf = msg as ByteBuf
                val bytes = ByteArray(buf.readableBytes())
                buf.readBytes(bytes)
                sendNetherNet(bytes)
                msgs.remove()
            }
        }

        override fun doRegister(): Unit {}
        override fun doDeregister(): Unit {}

        private fun sendNetherNet(bytes: ByteArray) {
            val frame = frameOutbound(bytes)
            val direct = ByteBuffer.allocateDirect(frame.size)
            direct.put(frame)
            direct.flip()
            reliableChannel.sendMessage(direct)
        }

        private inner class NetherNetDataChannelUnsafe : AbstractUnsafe() {
            override fun connect(remoteAddress: SocketAddress, localAddress: SocketAddress, promise: ChannelPromise) {
                // Connection is established via signaling; mark the promise successful.
                promise.setSuccess()
            }
        }
    }

    /** Extension so ConnectInfo can be turned into a SocketAddress for NetherNet signaling. */
    internal fun ConnectInfo.toSocketAddress(networkId: String): SocketAddress {
        return InetSocketAddress("nexo-$networkId", 0)
    }
}
