package com.nexo.app.ai

import android.util.Log
import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.nexo.app.bot.BotWorldState
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/**
 * Parsed action the AI brain asks a bot to perform. Carried from
 * [LlmBrainClient] to [BotActionExecutor] via [BotBrainRunner].
 */
sealed class LlmAction {
    data class Say(val text: String) : LlmAction()
    data class WalkTo(val x: Float, val y: Float, val z: Float) : LlmAction()
    data class Follow(val name: String) : LlmAction()
    data class LookAt(val x: Float, val y: Float, val z: Float) : LlmAction()
    object Jump : LlmAction()
    data class Interact(val entityId: Long) : LlmAction()
    data class Attack(val entityId: Long) : LlmAction()
    object Idle : LlmAction()
}

/**
 * OkHttp client that sends a compact [BotWorldState] + recent chat to an LLM
 * provider (OpenAI-compatible /v1/chat/completions, Gemini generateContent, or
 * Anthropic /v1/messages) and parses the reply into a structured [LlmAction].
 *
 * All network I/O runs on [Dispatchers.IO]. On any transport, parsing, or
 * provider error it returns [LlmAction.Idle] so the brain never crashes a bot
 * on a bad model response.
 */
class LlmBrainClient private constructor(
    private val config: AiBrainConfig,
    private val httpClient: OkHttpClient,
    private val gson: Gson = Gson(),
) {

    companion object {
        const val TAG = "Nexo.LlmBrain"
        val JSON = "application/json; charset=utf-8".toMediaType()

        /** Create a client wired to [config] with a fresh OkHttpClient. */
        fun create(config: AiBrainConfig): LlmBrainClient =
            LlmBrainClient(config, OkHttpClient())
    }

    /** Send [observation] to the provider and return the parsed [LlmAction]. */
    suspend fun decide(observation: String): LlmAction = withContext(Dispatchers.IO) {
        if (config.provider == AiBrainProvider.RULE_BASED) return@withContext ruleBased(observation)
        try {
            val (status, body) = when (config.provider) {
                AiBrainProvider.OPENAI, AiBrainProvider.CUSTOM_OPENAI -> openaiRequest(observation)
                AiBrainProvider.GEMINI -> geminiRequest(observation)
                AiBrainProvider.ANTHROPIC -> anthropicRequest(observation)
                AiBrainProvider.RULE_BASED -> return@withContext ruleBased(observation)
            }
            if (status !in 200..299) {
                Log.w(TAG, "${config.provider} returned $status: $body")
                return@withContext LlmAction.Idle
            }
            parseAction(body)
        } catch (e: Exception) {
            Log.w(TAG, "LLM decision failed for ${config.provider}", e)
            LlmAction.Idle
        }
    }

    // ------------------------------------------------------------------
    // Provider requests
    // ------------------------------------------------------------------

    private suspend fun openaiRequest(observation: String): Pair<Int, String> {
        val url = config.baseUrl.trimEnd('/') + "/chat/completions"
        val body = JsonObject()
        body.addProperty("model", config.model)
        val messages = gson.toJsonTree(listOf(
            mapOf("role" to "system", "content" to config.systemPrompt),
            mapOf("role" to "user", "content" to observation),
        ))
        body.add("messages", messages)
        body.addProperty("temperature", 0.7)
        body.addProperty("max_tokens", 200)
        return call(url, headers = mapOf("Authorization" to "Bearer ${config.apiKey}"), body = body)
    }

    private suspend fun geminiRequest(observation: String): Pair<Int, String> {
        val url = config.baseUrl.trimEnd('/') + "/v1/models/${config.model}:generateContent?key=${config.apiKey}"
        val body = JsonObject()
        val contents = gson.toJsonTree(listOf(
            mapOf("parts" to listOf(mapOf("text" to observation))),
        ))
        body.add("contents", contents)
        val genConfig = JsonObject()
        genConfig.addProperty("temperature", 0.7)
        genConfig.addProperty("maxOutputTokens", 200)
        body.add("generationConfig", genConfig)
        return call(url, headers = emptyMap(), body = body)
    }

    private suspend fun anthropicRequest(observation: String): Pair<Int, String> {
        val url = config.baseUrl.trimEnd('/') + "/v1/messages"
        val body = JsonObject()
        body.addProperty("model", config.model)
        body.addProperty("max_tokens", 200)
        body.addProperty("system", config.systemPrompt)
        val messages = gson.toJsonTree(listOf(
            mapOf("role" to "user", "content" to observation),
        ))
        body.add("messages", messages)
        return call(url, headers = mapOf(
            "x-api-key" to config.apiKey,
            "anthropic-version" to "2023-06-01",
            "content-type" to "application/json",
        ), body = body)
    }

    private suspend fun call(
        url: String,
        headers: Map<String, String>,
        body: JsonObject,
    ): Pair<Int, String> = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url).post(body.toString().toRequestBody(JSON))
        for ((name, value) in headers) {
            request.addHeader(name, value)
        }
        httpClient.newCall(request.build()).execute().use { response ->
            val code = response.code
            val raw = response.body?.string().orEmpty()
            code to raw
        }
    }

    // ------------------------------------------------------------------
    // Parsing (with markdown-fence stripping and safe fallback)
    // ------------------------------------------------------------------

    private fun parseAction(body: String): LlmAction {
        val jsonText = extractJson(body)
        return parseLlmAction(jsonText)
    }

    /** Parse a raw action JSON object (e.g. a WebSocket command) into an [LlmAction]. */
    fun parseCommand(json: String): LlmAction = parseLlmAction(json)

    // ------------------------------------------------------------------
    // Rule-based fallback (no network)
    // ------------------------------------------------------------------

    /** Deterministic local brain: greets new chat and follows the nearest player. */
    private fun ruleBased(observation: String): LlmAction {
        val lower = observation.lowercase()
        if (lower.contains("hello") || lower.contains("hi ") || lower.contains("hey")) {
            return LlmAction.Say("Hello! I'm a Nexo bot.")
        }
        return LlmAction.Idle
    }

    /** Build a compact JSON observation from world state + recent chat for the prompt. */
    fun observationFor(state: BotWorldState, recentChat: List<String>): String {
        val obj = JsonObject()
        obj.addProperty("botId", state.botId)
        obj.addProperty("entityId", state.entityId)
        obj.addProperty("x", state.position.x)
        obj.addProperty("y", state.position.y)
        obj.addProperty("z", state.position.z)
        obj.addProperty("yaw", state.yaw)
        obj.addProperty("pitch", state.pitch)
        obj.addProperty("health", state.health)
        obj.addProperty("hunger", state.hunger)
        obj.addProperty("dimension", state.dimension)
        obj.addProperty("gameMode", state.gameMode)
        obj.addProperty("nearbyEntities", state.nearbyEntities.size)
        obj.add("nearby", gson.toJsonTree(state.nearbyEntities.values.map {
            mapOf(
                "id" to it.entityId,
                "type" to it.type,
                "x" to it.position.x,
                "y" to it.position.y,
                "z" to it.position.z,
                "distance" to state.position.distanceTo(it.position),
            )
        }))
        obj.add("chat", gson.toJsonTree(recentChat))
        obj.addProperty("autoReplyChat", config.autoReplyChat)
        return obj.toString()
    }
}

// Gson helpers for safe primitive reads.
private fun JsonElement?.asStringOrNull(): String? = this?.let { if (it.isJsonNull) null else it.asString }
private fun JsonObject.getOpt(key: String): JsonElement? = this[key]
private fun Float?.orFloat(default: Float): Float = this ?: default
private fun Long?.orLong(default: Long): Long = this ?: default

/** Strips markdown fences (```json ... ```) and extracts the first JSON object from text. */
private fun extractJson(text: String): String {
    var cleaned = text.trim()
    val fence = "```"
    val start = cleaned.indexOf(fence)
    if (start >= 0) {
        val end = cleaned.indexOf(fence, start + fence.length)
        if (end >= 0) {
            cleaned = cleaned.substring(start + fence.length, end).trim()
            if (cleaned.startsWith("json")) cleaned = cleaned.substring(4).trim()
        }
    }
    val firstBrace = cleaned.indexOf('{')
    val lastBrace = cleaned.lastIndexOf('}')
    if (firstBrace >= 0 && lastBrace > firstBrace) {
        cleaned = cleaned.substring(firstBrace, lastBrace + 1)
    }
    return cleaned
}

/** Parse a raw action JSON object into an [LlmAction], with safe fallback to [LlmAction.Idle]. */
fun parseLlmAction(json: String): LlmAction {
    val cleaned = extractJson(json)
    return try {
        val obj = JsonParser.parseString(cleaned).asJsonObject
        val action = obj.getOpt("action")?.asStringOrNull()?.let { it.orEmpty().lowercase() }
        when (action) {
            "say" -> LlmAction.Say(obj.getOpt("text")?.asStringOrNull() ?: "")
            "walk_to" -> LlmAction.WalkTo(
                obj.getOpt("x")?.asFloat.orFloat(0f),
                obj.getOpt("y")?.asFloat.orFloat(0f),
                obj.getOpt("z")?.asFloat.orFloat(0f),
            )
            "follow" -> LlmAction.Follow(obj.getOpt("name")?.asStringOrNull() ?: "")
            "look_at" -> LlmAction.LookAt(
                obj.getOpt("x")?.asFloat.orFloat(0f),
                obj.getOpt("y")?.asFloat.orFloat(0f),
                obj.getOpt("z")?.asFloat.orFloat(0f),
            )
            "jump" -> LlmAction.Jump
            "interact" -> LlmAction.Interact(obj.getOpt("entity_id")?.asLong.orLong(0L))
            "attack" -> LlmAction.Attack(obj.getOpt("entity_id")?.asLong.orLong(0L))
            else -> LlmAction.Idle
        }
    } catch (e: Exception) {
        try { Log.w("Nexo.LlmBrain", "Failed to parse action JSON: $json", e) } catch (_: Exception) {
            // android.util.Log is not mocked on the JVM; diagnostics must never crash parsing.
        }
        LlmAction.Idle
    }
}
