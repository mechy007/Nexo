package com.nexo.app.bot

import android.util.Log
import io.netty.buffer.ByteBuf
import io.netty.buffer.Unpooled
import io.netty.util.concurrent.FastThreadLocal
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CoroutineScope
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec
import org.cloudburstmc.protocol.bedrock.data.GameType
import org.cloudburstmc.math.vector.Vector3f
import org.cloudburstmc.protocol.bedrock.packet.AddPlayerPacket
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.MovePlayerPacket
import org.cloudburstmc.protocol.bedrock.packet.RemoveEntityPacket
import org.cloudburstmc.protocol.bedrock.packet.StartGamePacket
import org.cloudburstmc.protocol.bedrock.packet.TextPacket
import org.cloudburstmc.protocol.common.util.VarInts
import com.nexo.app.network.BedrockBotClient
import com.nexo.app.network.BedrockCodecRegistry

private fun Vector3f.toVec3(): Vec3 = Vec3(x, y, z)

/**
 * Decodes inbound Bedrock packets for a session and folds them into the
 * per-bot [BotWorldStateStore].
 *
 * The codec used here (Bedrock_v975) must match the codec the transport uses to
 * encode packets, otherwise decoding returns null and the packet is skipped.
 * Packet/field usage is verified against
 * org.cloudburstmc.protocol:bedrock-codec:3.0.0.Beta14-SNAPSHOT (see
 * docs/DEPENDENCY_REFERENCE.md §3); AddPlayerPacket/RemoveEntityPacket field
 * access below targets the universal `runtimeEntityId`/`uniqueEntityId` fields
 * and should be re-verified on CI if the codec version changes.
 */
class BotPacketListener private constructor(
    private val botClient: BedrockBotClient,
    private val store: BotWorldStateStore,
    private val sessionId: String,
    private val botId: String,
    private val broadcast: ((String) -> Unit)? = null,
    /** Codec used to decode inbound packets; must match the transport's codec for the session. */
    private val codec: BedrockCodec = BedrockCodecRegistry.defaultCodec
) : CoroutineScope {

    override val coroutineContext: CoroutineContext = EmptyCoroutineContext

    // Reusable decode buffer to avoid allocations on the hot packet path.
    private val bufThreadLocal: FastThreadLocal<ByteBuf> = object : FastThreadLocal<ByteBuf>() {
        override fun initialValue(): ByteBuf = Unpooled.buffer(1024)
    }

    private var isAttached = false

    /** Attach the listener to [botClient] for [sessionId]. Idempotent. */
    fun attach() {
        if (isAttached) return
        botClient.onPacket[sessionId] = { bytes -> onPacketBytes(bytes) }
        isAttached = true
        Log.i("Nexo", "BotPacketListener attached for session $sessionId (bot $botId)")
    }

    /** Detach the listener and clear the callback. */
    fun detach() {
        if (!isAttached) return
        botClient.onPacket.remove(sessionId)
        isAttached = false
        Log.i("Nexo", "BotPacketListener detached for session $sessionId")
    }

    private fun onPacketBytes(bytes: ByteArray) {
        val packet = decodePacket(bytes) ?: return
        when (packet) {
            is StartGamePacket -> onStartGame(packet)
            is MovePlayerPacket -> onMovePlayer(packet)
            is TextPacket -> onText(packet)
            is AddPlayerPacket -> onAddPlayer(packet)
            is RemoveEntityPacket -> onRemoveEntity(packet)
            else -> { /* ignore other packet types */ }
        }
    }

    private fun decodePacket(bytes: ByteArray): BedrockPacket? {
        if (bytes.isEmpty()) return null
        val buf = bufThreadLocal.get()
        buf.clear()
        buf.writeBytes(bytes)
        try {
            val id = VarInts.readUnsignedInt(buf).toInt()
            return codec.tryDecode(codec.createHelper(), buf, id)
        } catch (e: Exception) {
            Log.w("Nexo", "Failed to decode Bedrock packet", e)
            return null
        }
    }

    private fun onStartGame(packet: StartGamePacket) {
        val pos = packet.playerPosition.toVec3()
        val rotation = packet.rotation
        val now = System.currentTimeMillis()
        store.update(botId) { state ->
            state.copy(
                entityId = packet.uniqueEntityId,
                runtimeEntityId = packet.runtimeEntityId,
                position = pos,
                yaw = if (rotation != null) rotation.x else 0f,
                pitch = if (rotation != null) rotation.y else 0f,
                dimension = packet.dimensionId.toString(),
                gameMode = packet.playerGameType?.name?.lowercase() ?: "survival",
                worldReady = true,
                lastPositionAtMs = now,
                updatedAtMs = now,
            )
        }
        store.recordDecision(botId, DecisionEntry(
            source = "packet",
            observation = "StartGamePacket: level=${packet.levelName}, dim=${packet.dimensionId}",
            action = "spawned at ${pos.x},${pos.y},${pos.z}",
        ))
        broadcastEvent("""{"type":"state","botId":"$botId","event":"start_game","entityId":${packet.uniqueEntityId},"runtimeEntityId":${packet.runtimeEntityId},"x":${pos.x},"y":${pos.y},"z":${pos.z},"dimension":"${packet.dimensionId}"}""")
    }

    private fun onMovePlayer(packet: MovePlayerPacket) {
        val pos = packet.position.toVec3()
        val rotation = packet.rotation
        val now = System.currentTimeMillis()
        val current = store.stateFor(botId)
        if (packet.runtimeEntityId == current.runtimeEntityId) {
            store.update(botId) { state ->
                state.copy(
                    position = pos,
                    yaw = if (rotation != null) rotation.x else state.yaw,
                    pitch = if (rotation != null) rotation.y else state.pitch,
                    lastPositionAtMs = now,
                    updatedAtMs = now,
                )
            }
        } else {
            store.update(botId) { state ->
                val entities = state.nearbyEntities.toMutableMap()
                val existing = entities[packet.runtimeEntityId]
                entities[packet.runtimeEntityId] = (existing ?: EntityInfo(
                    entityId = packet.runtimeEntityId,
                    runtimeEntityId = packet.runtimeEntityId,
                )).copy(
                    position = pos,
                    yaw = if (rotation != null) rotation.x else existing?.yaw ?: 0f,
                    pitch = if (rotation != null) rotation.y else existing?.pitch ?: 0f,
                    lastSeenMs = System.currentTimeMillis(),
                )
                state.copy(nearbyEntities = entities)
            }
        }
    }

    private fun onText(packet: TextPacket) {
        val message = packet.message?.toString().orEmpty()
        if (message.isBlank()) return
        store.recordChat(botId, ChatEntry(
            source = packet.sourceName.orEmpty(),
            message = message,
            type = packet.type?.name?.lowercase() ?: "chat",
        ))
        store.recordDecision(botId, DecisionEntry(
            source = "packet",
            observation = "chat from ${packet.sourceName ?: "?"}: $message",
            action = "logged",
        ))
        broadcastEvent("""{"type":"chat","botId":"$botId","source":"${packet.sourceName ?: "?"}","message":"$message","type":"${packet.type?.name?.lowercase() ?: "chat"}"}""")
    }

    private fun onAddPlayer(packet: AddPlayerPacket) {
        val runtimeId = packet.runtimeEntityId
        if (runtimeId == 0L) return
        val pos = packet.position.toVec3()
        val rotation = packet.rotation
        store.update(botId) { state ->
            val entities = state.nearbyEntities.toMutableMap()
            entities[runtimeId] = EntityInfo(
                entityId = packet.uniqueEntityId,
                runtimeEntityId = runtimeId,
                type = "player",
                position = pos,
                yaw = if (rotation != null) rotation.x else 0f,
                pitch = if (rotation != null) rotation.y else 0f,
                lastSeenMs = System.currentTimeMillis(),
            )
            state.copy(nearbyEntities = entities)
        }
        broadcastEvent("""{"type":"entity","botId":"$botId","action":"add","entityId":${packet.uniqueEntityId},"runtimeEntityId":$runtimeId,"x":${pos.x},"y":${pos.y},"z":${pos.z}}""")
    }

    private fun onRemoveEntity(packet: RemoveEntityPacket) {
        // RemoveEntityPacket only carries the unique entity id, while nearbyEntities is
        // keyed by runtime entity id — match either key or the stored unique id.
        val uniqueId = packet.uniqueEntityId
        if (uniqueId == 0L) return
        store.update(botId) { state ->
            state.copy(nearbyEntities = removeEntityFromMap(state.nearbyEntities, uniqueId))
        }
        broadcastEvent("""{"type":"entity","botId":"$botId","action":"remove","entityId":$uniqueId}""")
    }

    private fun broadcastEvent(json: String) {
        broadcast?.invoke(json)
    }

    /** Latest snapshot for this bot (non-blocking). */
    fun stateFor(): BotWorldState = store.stateFor(botId)

    companion object {
        /**
         * Remove any tracked entity whose map key (runtime id) or stored unique
         * entity id matches [uniqueEntityId].
         */
        internal fun removeEntityFromMap(
            entities: Map<Long, EntityInfo>,
            uniqueEntityId: Long,
        ): Map<Long, EntityInfo> =
            entities.filterNot { (runtimeId, info) ->
                runtimeId == uniqueEntityId || info.entityId == uniqueEntityId
            }

        /** Create and attach a listener for a session. */
        fun attach(
            botClient: BedrockBotClient,
            store: BotWorldStateStore,
            sessionId: String,
            botId: String,
            broadcast: ((String) -> Unit)? = null,
            codec: BedrockCodec = BedrockCodecRegistry.defaultCodec,
        ): BotPacketListener {
            val listener = BotPacketListener(botClient, store, sessionId, botId, broadcast, codec)
            listener.attach()
            return listener
        }
    }
}
