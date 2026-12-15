package com.nexo.app.bot

import android.util.Log
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.cloudburstmc.protocol.bedrock.data.PlayerAuthInputData
import org.cloudburstmc.math.vector.Vector2f
import org.cloudburstmc.math.vector.Vector3f
import org.cloudburstmc.protocol.bedrock.packet.InteractPacket
import org.cloudburstmc.protocol.bedrock.packet.InventoryTransactionPacket
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket
import org.cloudburstmc.protocol.bedrock.packet.TextPacket
import org.cloudburstmc.protocol.bedrock.packet.TextPacket.Type
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import com.nexo.app.network.BedrockBotClient

/**
 * Executes bot actions by sending real Bedrock packets through [BedrockBotClient].
 *
 * Movement/follow actions run a 20 Hz (50 ms) [PlayerAuthInputPacket] tick loop
 * on [Dispatchers.IO] — never on the Android main thread. [stop()] cancels the
 * loop. Packet/field usage is verified against
 * org.cloudburstmc.protocol:bedrock-codec:3.0.0.Beta14-SNAPSHOT
 * (docs/DEPENDENCY_REFERENCE.md §3): TextPacket, PlayerAuthInputPacket,
 * InteractPacket, InventoryTransactionPacket.
 *
 * The PlayerAuthInputData enum values (JUMPING / SNEAKING) are used
 * best-effort; verify against the published codec on CI.
 */
class BotActionExecutor private constructor(
    private val botClient: BedrockBotClient,
    private val store: BotWorldStateStore,
    private val sessionId: String,
    private val botId: String,
    private val broadcast: ((String) -> Unit)? = null,
) : CoroutineScope {

    override val coroutineContext: CoroutineContext = SupervisorJob() + Dispatchers.IO

    /** Active 20 Hz movement/follow job, or null when idle. */
    private var movementJob: Job? = null

    private var currentTick: Long = 0

    private var isAttached = false

    /** Start the action executor for a session. Idempotent. */
    fun attach() {
        isAttached = true
    }

    /** Cancel any active movement loop and detach. */
    suspend fun detach() {
        stop()
        isAttached = false
    }

    /** Send a chat message as a real [TextPacket] of type CHAT. */
    suspend fun say(text: String) = withContext(coroutineContext) {
        if (text.isBlank()) return@withContext
        val packet = TextPacket().apply {
            this.type = Type.CHAT
            this.sourceName = "Nexo"
            setMessage(text)
        }
        sendEncoded(packet)
        store.recordDecision(botId, DecisionEntry(source = "action", observation = "say requested", action = "say: $text"))
        Log.d("Nexo", "Bot $botId says: $text")
        broadcastEvent("""{"type":"action","botId":"$botId","action":"say","text":"$text"}""")
    }

    /** Look at world coordinates (x, y, z): compute yaw/pitch and send once. */
    suspend fun lookAt(x: Float, y: Float, z: Float) = withContext(coroutineContext) {
        stopMovement()
        val target = Vec3(x, y, z)
        val state = store.stateFor(botId)
        val rot = BotMovementMath.yawPitchTo(state.position, target)
        sendInput(rotation = Vector3f.from(rot.first, rot.second, 0f), position = Vector3f.from(state.position.x, state.position.y, state.position.z), motion = null)
        store.recordDecision(botId, DecisionEntry(source = "action", observation = "lookAt $x,$y,$z", action = "look_at: yaw=${rot.first}, pitch=${rot.second}"))
        broadcastEvent("""{"type":"action","botId":"$botId","action":"look_at","x":$x,"y":$y,"z":$z}""")
    }

    /** Walk toward world coordinates (x, y, z): starts a 20 Hz input loop. */
    suspend fun walkToward(x: Float, y: Float, z: Float) = withContext(coroutineContext) {
        val target = Vec3(x, y, z)
        startMovementLoop(target = target, followName = null)
        broadcastEvent("""{"type":"action","botId":"$botId","action":"walk_to","x":$x,"y":$y,"z":$z}""")
    }

    /** Follow a nearby player by name: walks toward their position each tick. */
    suspend fun followPlayer(name: String) = withContext(coroutineContext) {
        startMovementLoop(target = null, followName = name)
        broadcastEvent("""{"type":"action","botId":"$botId","action":"follow","name":"$name"}""")
    }

    /** Jump: sends an upward motion vector with the jump flag set. */
    suspend fun jump() = withContext(coroutineContext) {
        stopMovement()
        val state = store.stateFor(botId)
        sendInput(rotation = null, position = Vector3f.from(state.position.x, state.position.y, state.position.z),
            motion = Vector2f.from(0f, 0f), jump = true)
        store.recordDecision(botId, DecisionEntry(source = "action", observation = "jump requested", action = "jump"))
        broadcastEvent("""{"type":"action","botId":"$botId","action":"jump"}""")
    }

    /** Set sneak state on the input loop. */
    suspend fun sneak(enabled: Boolean) = withContext(coroutineContext) {
        stopMovement()
        val state = store.stateFor(botId)
        sendInput(rotation = null, position = Vector3f.from(state.position.x, state.position.y, state.position.z),
            motion = Vector2f.from(0f, 0f), sneak = enabled)
        store.recordDecision(botId, DecisionEntry(source = "action", observation = "sneak $enabled", action = "sneak"))
        broadcastEvent("""{"type":"action","botId":"$botId","action":"sneak","enabled":$enabled}""")
    }

    /** Interact with an entity via a real [InteractPacket] (action INTERACT). */
    suspend fun interact(entityId: Long) = withContext(coroutineContext) {
        val packet = InteractPacket().apply {
            this.action = InteractPacket.Action.INTERACT
            this.runtimeEntityId = entityId
            this.mousePosition = null
        }
        sendEncoded(packet)
        store.recordDecision(botId, DecisionEntry(source = "action", observation = "interact entity $entityId", action = "interact: $entityId"))
        broadcastEvent("""{"type":"action","botId":"$botId","action":"interact","entityId":$entityId}""")
    }

    /** Attack an entity via a real [InteractPacket] (action DAMAGE). */
    suspend fun attack(entityId: Long) = withContext(coroutineContext) {
        val packet = InteractPacket().apply {
            this.action = InteractPacket.Action.DAMAGE
            this.runtimeEntityId = entityId
            this.mousePosition = null
        }
        sendEncoded(packet)
        store.recordDecision(botId, DecisionEntry(source = "action", observation = "attack entity $entityId", action = "attack: $entityId"))
        broadcastEvent("""{"type":"action","botId":"$botId","action":"attack","entityId":$entityId}""")
    }

    /** Use an item / interact with a block via [InventoryTransactionPacket]. */
    suspend fun useItem() = withContext(coroutineContext) {
        val state = store.stateFor(botId)
        val packet = InventoryTransactionPacket()
        packet.runtimeEntityId = state.runtimeEntityId
        packet.playerPosition = Vector3f.from(state.position.x, state.position.y, state.position.z)
        packet.actionType = 0 // INTERACT / use item
        sendEncoded(packet)
        store.recordDecision(botId, DecisionEntry(source = "action", observation = "use item", action = "use_item"))
        broadcastEvent("""{"type":"action","botId":"$botId","action":"use_item"}""")
    }

    /** Stop any active movement/follow loop. */
    suspend fun stop() = withContext(coroutineContext) {
        stopMovement()
        broadcastEvent("""{"type":"action","botId":"$botId","action":"stop"}""")
    }

    // ------------------------------------------------------------------
    // Internal
    // ------------------------------------------------------------------

    private var sneakEnabled: Boolean = false
    private var movementTarget: Vec3? = null
    private var movementFollowName: String? = null

    private suspend fun startMovementLoop(target: Vec3?, followName: String?) {
        stopMovement()
        movementTarget = target
        movementFollowName = followName
        movementJob = launch(start = CoroutineStart.LAZY) {
            while (isActive) {
                val state = store.stateFor(botId)
                val followPos = if (followName != null) {
                    state.nearbyEntities.values.firstOrNull { it.type == "player" && it.entityId.toString() == followName }
                        ?.position ?: state.position
                } else null
                val goal = followPos ?: movementTarget ?: state.position
                if (goal != state.position) {
                    val rot = BotMovementMath.yawPitchTo(state.position, goal)
                    val dir = BotMovementMath.directionTo(state.position, goal)
                    // 20 Hz input: face the goal and move toward it.
                    sendInput(rotation = Vector3f.from(rot.first, rot.second, 0f), position = Vector3f.from(state.position.x, state.position.y, state.position.z),
                        motion = Vector2f.from(dir.first, dir.second), sneak = sneakEnabled)
                    currentTick++
                }
                delay(50)
            }
        }
        movementJob?.start()
    }

    private suspend fun stopMovement() {
        movementJob?.cancelAndJoin()
        movementJob = null
        movementTarget = null
        movementFollowName = null
    }

    private fun sendEncoded(packet: org.cloudburstmc.protocol.bedrock.packet.BedrockPacket) {
        launch {
            val bytes = encodePacket(packet)
            if (bytes.isNotEmpty()) {
                botClient.sendPacket(sessionId, bytes)
            }
        }
    }

    private fun sendInput(
        rotation: Vector3f?,
        position: Vector3f,
        motion: Vector2f?,
        jump: Boolean = false,
        sneak: Boolean = false,
    ) {
        val packet = PlayerAuthInputPacket().apply {
            this.rotation = rotation
            this.position = position
            this.motion = motion
            this.tick = currentTick
            if (jump) this.inputData.add(PlayerAuthInputData.JUMPING)
            if (sneak) this.inputData.add(PlayerAuthInputData.SNEAKING)
        }
        sendEncoded(packet)
    }

    /** Encode a [BedrockPacket] to wire bytes (mirrors BedrockBotClient.sendPacket decode path). */
    private fun encodePacket(packet: org.cloudburstmc.protocol.bedrock.packet.BedrockPacket): ByteArray {
        val codec = org.cloudburstmc.protocol.bedrock.codec.v975.Bedrock_v975.CODEC
        val helper = codec.createHelper()
        val buf = io.netty.buffer.Unpooled.buffer()
        return try {
            val packetClass: Class<BedrockPacket> = packet.javaClass as Class<BedrockPacket>
            val id = codec.getPacketDefinition(packetClass)?.id ?: return ByteArray(0)
            org.cloudburstmc.protocol.common.util.VarInts.writeUnsignedInt(buf, id)
            codec.tryEncode(helper, buf, packet)
            val bytes = ByteArray(buf.readableBytes())
            buf.readBytes(bytes)
            bytes
        } catch (e: Exception) {
            Log.w("Nexo", "Failed to encode packet for sending", e)
            ByteArray(0)
        } finally {
            buf.release()
        }
    }

    private fun broadcastEvent(json: String) {
        broadcast?.invoke(json)
    }

    companion object {
        /** Create and attach an executor for a session. */
        fun attach(
            botClient: BedrockBotClient,
            store: BotWorldStateStore,
            sessionId: String,
            botId: String,
            broadcast: ((String) -> Unit)? = null,
        ): BotActionExecutor {
            val exec = BotActionExecutor(botClient, store, sessionId, botId, broadcast)
            exec.attach()
            return exec
        }
    }
}
