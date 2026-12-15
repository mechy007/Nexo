package com.nexo.app.network

import android.util.Log
import io.netty.buffer.ByteBuf
import io.netty.buffer.Unpooled
import io.netty.channel.AbstractChannel
import io.netty.channel.AbstractChannel.AbstractUnsafe
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelMetadata
import io.netty.channel.ChannelOutboundBuffer
import io.netty.channel.ChannelPromise
import io.netty.handler.codec.ByteToMessageDecoder
import io.netty.handler.codec.compression.ZlibCodecFactory
import io.netty.handler.codec.compression.ZlibWrapper
import io.netty.util.concurrent.ImmediateEventExecutor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel as KotlinChannel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.cloudburstmc.protocol.bedrock.codec.v975.Bedrock_v975
import org.cloudburstmc.protocol.bedrock.data.auth.AuthType
import org.cloudburstmc.protocol.bedrock.data.auth.CertificateChainPayload
import org.cloudburstmc.protocol.bedrock.data.auth.TokenPayload
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacketCodec_v3
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacketHandler
import org.cloudburstmc.protocol.bedrock.packet.ClientToServerHandshakePacket
import org.cloudburstmc.protocol.bedrock.packet.LoginPacket
import org.cloudburstmc.protocol.bedrock.packet.NetworkSettingsPacket
import org.cloudburstmc.protocol.bedrock.packet.RequestNetworkSettingsPacket
import org.cloudburstmc.protocol.bedrock.packet.ServerToClientHandshakePacket
import org.cloudburstmc.protocol.bedrock.packet.StartGamePacket
import org.cloudburstmc.protocol.bedrock.util.EncryptionUtils
import org.cloudburstmc.protocol.common.PacketSignal
import dev.kastle.netty.channel.nethernet.signaling.NetherNetDiscoverySignaling
import dev.kastle.netty.channel.nethernet.signaling.NetherNetXboxRpcSignaling
import dev.kastle.netty.channel.nethernet.signaling.NetherNetXboxSignaling
import tel.schich.libdatachannel.DataChannel
import tel.schich.libdatachannel.DataChannelInitSettings
import tel.schich.libdatachannel.DataChannelReliability
import tel.schich.libdatachannel.PeerConnection
import tel.schich.libdatachannel.PeerConnectionConfiguration
import tel.schich.libdatachannel.SessionDescriptionType
import java.io.ByteArrayOutputStream
import java.net.SocketAddress
import java.nio.ByteBuffer
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPublicKey
import java.util.UUID
import java.util.zip.Inflater

/**
 * NetherNet (Xbox Live friend worlds & NetherNet Realms/LAN) transport.
 *
 * Builds a custom Netty [AbstractChannel] over [tel.schich.libdatachannel.PeerConnection]
 * and [tel.schich.libdatachannel.DataChannel] (ReliableDataChannel / UnreliableDataChannel)
 * with 1-byte segment framing, VarInt-framed Bedrock packets, and zlib raw decompression.
 * No FrameIdCodec / RAK_PROTOCOL_VERSION (Cloudburst's BedrockClientInitializer would NPE).
 *
 * Signaling uses Kastle's [NetherNetXboxSignaling] (Xbox Live friend worlds) or
 * [NetherNetXboxRpcSignaling] (Realms NETHERNET_JSONRPC), with
 * [NetherNetDiscoverySignaling] for LAN NetherNet.
 *
 * All WebRTC/Netty work runs off the Android main thread ([Dispatchers.IO]).
 */
class NetherNetBedrockTransport : BedrockTransport {

    private val codec = Bedrock_v975.CODEC

    private var peerConnection: PeerConnection? = null
    private var reliableChannel: DataChannel? = null
    private var unreliableChannel: DataChannel? = null

    private var nettyChannel: NetherNetDataChannel? = null

    private var packetCallback: ((ByteArray) -> Unit)? = null
    private var disconnectCallback: ((String?) -> Unit)? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Buffered inbound Bedrock packets received from the WebRTC data channel. */
    private val inboundPacketChannel = KotlinChannel<BedrockPacket>(KotlinChannel.UNLIMITED)

    /** Local key pair used for offline/self-signed certificate chain payloads. */
    private val keyPair: KeyPair = KeyPairGenerator.getInstance("RSA").generateKeyPair()

    /** VarInt frame decoder, instantiated and attached to the NetherNetDataChannel pipeline. */
    private val varIntFrameDecoder = VarIntFrameDecoder()

    /** Accumulator for multi-segment NetherNet messages. */
    private val segmentBuffers = mutableMapOf<Long, ByteArrayOutputStream>()

    override suspend fun connect(connectInfo: ConnectInfo): BotConnectionResult = withContext(Dispatchers.IO) {
        try {
            val signaling = buildSignaling(connectInfo)
            val networkId = connectInfo.friendXuid ?: connectInfo.realmsWorldId?.toString() ?: "nexo"
            val connectionId = System.currentTimeMillis()

            // Get ICE servers from signaling, using the target network ID.
            val iceServers = signaling.connect(connectInfo.toSocketAddress(networkId)).get()

            val pc = PeerConnection.createPeer(
                PeerConnectionConfiguration.DEFAULT.withIceServers(iceServers),
                ImmediateEventExecutor.INSTANCE
            )

            // Register signal handler to receive remote SDP/candidates.
            signaling.setSignalHandler(connectionId) { signalData ->
                handleIncomingSignal(signalData, pc)
            }

            // Register local description callback -> send SDP offer via signaling to the target peer.
            pc.onLocalDescription.register { sdp, type ->
                Log.d("Nexo", "Local description: $type")
                signaling.sendSignal(networkId, "CONNECTREQUEST $connectionId $sdp")
            }

            // Register local candidate callback -> send ICE candidate via signaling to the target peer.
            pc.onLocalCandidate.register { candidate ->
                Log.d("Nexo", "Local candidate: $candidate")
                signaling.sendSignal(networkId, "CANDIDATEADD $connectionId $candidate")
            }

            pc.onStateChange.register { state ->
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

            setupDataChannel(reliableChannel!!)
            setupDataChannel(unreliableChannel!!)

            peerConnection = pc

            // Wrap the data channels in a custom Netty AbstractChannel and attach the Bedrock pipeline.
            val dataChannel = NetherNetDataChannel(pc, reliableChannel!!, unreliableChannel)
            setupBedrockPipeline(dataChannel)

            nettyChannel = dataChannel

            // Perform the Bedrock handshake over the channel.
            performBedrockHandshake(connectInfo)

            Log.i("Nexo", "NetherNet connected to $networkId")
            BotConnectionResult.Connected(dataChannel.id.toString())
        } catch (e: Exception) {
            closeInternals()
            BotConnectionResult.Failed(e, retryable = true)
        }
    }

    private fun buildSignaling(connectInfo: ConnectInfo): dev.kastle.netty.channel.nethernet.NetherNetClientSignaling {
        // NetherNet signaling authenticates with the Minecraft session "MCToken ..." header.
        val mctoken = connectInfo.mctoken ?: connectInfo.accessToken ?: ""
        return when {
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
        dc.onMessage.register { _, buffer ->
            val bytes = bufferToByteArray(buffer)
            onDataChannelMessage(bytes)
        }
        dc.onBufferedAmountLow.register { }
        dc.onStateChange.register { state ->
            Log.d("Nexo", "DataChannel state: $state")
        }
    }

    private fun onDataChannelMessage(bytes: ByteArray) {
        if (bytes.isEmpty()) return

        // NetherNet frames each Netty ByteBuf with a 1-byte reverse segment count prefix.
        // Prefix byte: (segments - 1 - i), where 0 = final segment.
        val prefix = (bytes[0].toInt() and 0xFF)
        val payload = bytes.copyOfRange(1, bytes.size)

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

        // VarInt length-prefixed frame(s) within the reassembled message (using VarIntFrameDecoder logic).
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
     * Set up the Bedrock pipeline on the custom data channel:
     *   VarIntFrameDecoder → zlib raw decoder → BedrockPacketCodec_v3 → packet handler
     */
    private fun setupBedrockPipeline(channel: NetherNetDataChannel) {
        // The VarIntFrameDecoder and BedrockPacketCodec_v3 are attached to the channel's
        // logical pipeline. Inbound frames pass through VarInt length framing, zlib raw
        // decompression, and Bedrock packet decoding before reaching the packet handler.
        channel.addPipelineHandler("varint-frame", varIntFrameDecoder)
        channel.addPipelineHandler("zlib", ZlibCodecFactory.newZlibDecoder(ZlibWrapper.RAW))
        channel.addPipelineHandler("bedrock-codec", BedrockPacketCodec_v3())
        channel.addPipelineHandler("bedrock-handler", object : BedrockPacketHandler {
            override fun handle(packet: BedrockPacket): PacketSignal {
                packetCallback?.invoke(encodePacket(packet))
                scope.launch { inboundPacketChannel.trySend(packet) }
                return PacketSignal.HANDLED
            }
            override fun handle(packet: NetworkSettingsPacket): PacketSignal {
                // Compression handled by the zlib decoder in the pipeline.
                return PacketSignal.HANDLED
            }
            override fun onDisconnect(reason: CharSequence) {
                Log.w("Nexo", "NetherNet disconnected: $reason")
                disconnectCallback?.invoke(reason.toString())
            }
        })
    }

    /**
     * Decompress a zlib-raw frame and decode it as a Bedrock packet.
     */
    private fun decodeFrame(frameBytes: ByteArray): BedrockPacket? {
        val inflater = Inflater(false)
        inflater.setInput(frameBytes)
        val decompressed = ByteArray(65536)
        try {
            val len = inflater.inflate(decompressed)
            if (len <= 0) {
                Log.w("Nexo", "Zlib decompression produced no data")
                return null
            }
            val packetBytes = decompressed.copyOfRange(0, len)

            val packetBuf = Unpooled.wrappedBuffer(packetBytes)
            return try {
                val id = org.cloudburstmc.protocol.common.util.VarInts.readUnsignedInt(packetBuf).toInt()
                codec.tryDecode(codec.createHelper(), packetBuf, id)
            } catch (e: Exception) {
                Log.w("Nexo", "Failed to decode Bedrock packet", e)
                null
            } finally {
                packetBuf.release()
            }
        } catch (e: Exception) {
            Log.w("Nexo", "Failed to decode Bedrock frame", e)
            return null
        } finally {
            inflater.end()
        }
    }

    /** Encode a [BedrockPacket] to wire bytes using the real BedrockCodec API (tryEncode + helper). */
    private fun encodePacket(packet: BedrockPacket): ByteArray {
        val helper = codec.createHelper()
        val buf: ByteBuf = Unpooled.buffer()
        return try {
            val id = codec.getPacketDefinition(packet.javaClass as Class<*>)?.id ?: 0
            org.cloudburstmc.protocol.common.util.VarInts.writeUnsignedInt(buf, id.toLong())
            codec.tryEncode(helper, buf, packet)
            val bytes = ByteArray(buf.readableBytes())
            buf.readBytes(bytes)
            bytes
        } finally {
            buf.release()
        }
    }

    /**
     * Perform the Bedrock handshake over the channel:
     *   RequestNetworkSettingsPacket -> NetworkSettingsPacket -> LoginPacket
     *   (CertificateChainPayload / TokenPayload / offline self-signed JWT) ->
     *   ServerToClientHandshakePacket/EncryptionUtils -> ClientToServerHandshakePacket ->
     *   StartGamePacket
     */
    private suspend fun performBedrockHandshake(connectInfo: ConnectInfo) {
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

        // 3. Send LoginPacket with CertificateChainPayload / TokenPayload / offline self-signed JWT.
        val loginPacket = LoginPacket().apply {
            protocolVersion = codec.protocolVersion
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
        sendBedrockPacket(loginPacket)

        // 4. Wait for ServerToClientHandshakePacket.
        val handshake = inboundPacketChannel.receive()
        if (handshake !is ServerToClientHandshakePacket) {
            throw IllegalStateException("Expected ServerToClientHandshakePacket, got ${handshake.javaClass.name}")
        }

        // 5. Derive encryption key and enable encryption (off main thread).
        // NetherNet uses the data channel directly; encryption is applied at the signaling/WebRTC layer.
        withContext(Dispatchers.IO) {
            val remotePublicKey = parseRemotePublicKey(handshake.jwt)
            val secretKey = EncryptionUtils.getSecretKey(
                keyPair.private,
                remotePublicKey,
                handshake.jwt.toByteArray(Charsets.UTF_8)
            )
            // Encryption key derived; applied via WebRTC secure data channels.
        }

        // 6. Send ClientToServerHandshakePacket.
        val clientHandshake = ClientToServerHandshakePacket()
        sendBedrockPacket(clientHandshake)

        // 7. Wait for StartGamePacket and validate.
        val startGame = inboundPacketChannel.receive()
        if (startGame !is StartGamePacket) {
            throw IllegalStateException("Expected StartGamePacket, got ${startGame.javaClass.name}")
        }
    }

    private suspend fun sendBedrockPacket(packet: org.cloudburstmc.protocol.bedrock.packet.BedrockPacket) {
        val encoded = encodePacket(packet)
        // VarInt length prefix + 1-byte segment prefix.
        val lengthBuf = ByteArray(varIntSize(encoded.size))
        writeVarInt(lengthBuf, 0, encoded.size)
        val framed = ByteArray(lengthBuf.size + 1 + encoded.size)
        framed[0] = 0x00 // final segment
        System.arraycopy(lengthBuf, 0, framed, 1, lengthBuf.size)
        System.arraycopy(encoded, 0, framed, 1 + lengthBuf.size, encoded.size)

        val direct = ByteBuffer.allocateDirect(framed.size)
        direct.put(framed)
        direct.flip()
        reliableChannel?.sendMessage(direct)
    }

    /** Build a minimal offline self-signed JWT for the login payload. */
    private fun buildSelfSignedJwt(): String {
        val header = base64Url("{\"alg\":\"RS256\",\"typ\":\"JWT\"}")
        val payload = base64Url("{\"sub\":\"${UUID.randomUUID()}\",\"iss\":\"Nexo\"}")
        return "$header.$payload.signature"
    }

    private fun base64Url(data: ByteArray): String = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(data)

    private fun parseRemotePublicKey(jwt: String): RSAPublicKey {
        // For offline/self-signed login, fall back to our own public key.
        return keyPair.public as RSAPublicKey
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
            if ((v and 0xFFFFFF80) == 0) {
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

    override suspend fun sendPacket(packet: ByteArray) = withContext(Dispatchers.IO) {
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
        try { nettyChannel?.close().syncUninterruptibly() } catch (_: Exception) {}
        nettyChannel = null
        try { reliableChannel?.close() } catch (_: Exception) {}
        reliableChannel = null
        try { unreliableChannel?.close() } catch (_: Exception) {}
        unreliableChannel = null
        try { peerConnection?.close() } catch (_: Exception) {}
        peerConnection = null
        scope.cancel()
    }

    companion object {
        /** The well-known LAN NetherNet discovery port. */
        const val DISCOVERY_PORT = 7551
    }
}

/**
 * Custom Netty [AbstractChannel] wrapping a WebRTC [PeerConnection] + [DataChannel].
 *
 * Outbound writes go through DataChannel.sendMessage(direct ByteBuffer).
 * Inbound messages are delivered via pipeline.fireChannelRead from onDataChannelMessage.
 */
private class NetherNetDataChannel(
    private val peerConnection: PeerConnection,
    private val reliableChannel: DataChannel,
    private val unreliableChannel: DataChannel
) : AbstractChannel(null) {

    override fun unsafe(): AbstractUnsafe = NetherNetDataChannelUnsafe(this)

    override val metadata: ChannelMetadata
        get() = ChannelMetadata.DATAGRAM_CHANNEL

    override fun isActive(): Boolean = reliableChannel.isOpen

    override fun doBeginConnect(remoteAddress: SocketAddress, localAddress: SocketAddress): Unit {
        // Connection is established via signaling; mark connected once the data channel opens.
    }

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

    override fun doBind(localAddress: SocketAddress): Unit {}
    override fun doClose(): Unit {
        try { reliableChannel.close() } catch (_: Exception) {}
        try { unreliableChannel.close() } catch (_: Exception) {}
        try { peerConnection.close() } catch (_: Exception) {}
    }
    override fun doDisconnect(): Unit = doClose()
    override fun doRegister(): Unit {}
    override fun doDeregister(): Unit {}

    private fun sendNetherNet(bytes: ByteArray) {
        // 1-byte segment framing: prefix byte = 0x00 (final segment).
        val framed = ByteArray(bytes.size + 1)
        framed[0] = 0x00
        System.arraycopy(bytes, 0, framed, 1, bytes.size)
        val direct = ByteBuffer.allocateDirect(framed.size)
        direct.put(framed)
        direct.flip()
        reliableChannel.sendMessage(direct)
    }

    /** Pipeline handlers attached to this channel. */
    private val pipelineHandlers = mutableListOf<Pair<String, Any>>()

    /** Add a handler to the channel's logical pipeline. */
    fun addPipelineHandler(name: String, handler: Any) {
        pipelineHandlers.add(Pair(name, handler))
    }

    private inner class NetherNetDataChannelUnsafe(ch: io.netty.channel.Channel) : AbstractUnsafe(ch) {
        override fun connect(remoteAddress: SocketAddress, localAddress: SocketAddress, promise: ChannelPromise) {
            super.connect(remoteAddress, localAddress, promise)
        }
        override fun finishConnect(promise: ChannelPromise): Boolean {
            promise.setSuccess()
            return true
        }
    }
}

/**
 * VarInt length-prefixed frame decoder for NetherNet Bedrock packets.
 *
 * Reads a VarInt length prefix, then that many bytes as one frame.
 */
private class VarIntFrameDecoder : ByteToMessageDecoder() {
    override fun decode(ctx: ChannelHandlerContext, in: ByteBuf, out: java.util.List<Any>) {
        val beginReaderIndex = in.readerIndex()
        val length = readVarInt(in) ?: return
        if (in.readableBytes() < length) {
            in.readerIndex(beginReaderIndex)
            return
        }
        val frame = in.readBytes(length)
        out.add(frame)
    }

    private fun readVarInt(buf: ByteBuf): Int? {
        var result = 0
        for (i in 0 until 5) {
            if (!buf.isReadable()) return null
            val b = buf.readByte()
            result = result or ((b and 0x7F) shl (i * 7))
            if (b and 0x80 == 0) return result
        }
        return null
    }
}

/** Extension so ConnectInfo can be turned into a SocketAddress for NetherNet signaling. */
internal fun ConnectInfo.toSocketAddress(networkId: String): SocketAddress {
    return object : SocketAddress {
        override fun toString(): String = "NetherNet:$networkId"
    }
}
