package com.nexo.app.ai

import android.content.Context
import android.content.SharedPreferences
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys
import com.google.gson.Gson
import com.google.gson.JsonSyntaxException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * LLM provider selected by [AiBrainConfig.provider].
 */
enum class AiBrainProvider {
    OPENAI,
    GEMINI,
    ANTHROPIC,
    CUSTOM_OPENAI,
    RULE_BASED,
}

/**
 * Configuration for a bot's AI brain.
 *
 * Stored in DataStore Preferences (non-secret fields) with [apiKey] mirrored into
 * EncryptedSharedPreferences so the key survives DataStore clearing and is
 * protected at rest. All disk access runs on [dispatcher] (default IO).
 */
data class AiBrainConfig(
    val provider: AiBrainProvider = AiBrainProvider.RULE_BASED,
    val baseUrl: String = "https://api.openai.com/v1",
    val apiKey: String = "",
    val model: String = "gpt-4o-mini",
    val systemPrompt: String = """
        You are an AI agent controlling a bot in a Minecraft Bedrock world.
        You receive a compact JSON observation of the world state and recent chat.
        Reply with a single JSON object: {"action":"say|walk_to|follow|look_at|jump|attack|interact|idle", ...}.
        Only emit one action per turn. Prefer idle when there is nothing to do.
    """.trimIndent(),
    val decisionIntervalMs: Long = 5000,
    val autoReplyChat: Boolean = true,
)

/** Persisted [AiBrainConfig] per bot id. */
class AiBrainConfigStore(
    private val context: Context,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {

    private val dataStore: DataStore<Preferences> = context.nexoAiBrainDataStore

    private val encryptedPrefs: SharedPreferences? by lazy {
        val masterKeyAlias = MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC)
        EncryptedSharedPreferences.create(
            "nexo_ai_brain_encrypted",
            masterKeyAlias,
            context,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    private val KEY_PROVIDER = stringPreferencesKey("ai_provider")
    private val KEY_BASE_URL = stringPreferencesKey("ai_base_url")
    private val KEY_MODEL = stringPreferencesKey("ai_model")
    private val KEY_SYSTEM_PROMPT = stringPreferencesKey("ai_system_prompt")
    private val KEY_DECISION_INTERVAL_MS = longPreferencesKey("ai_decision_interval_ms")
    private val KEY_AUTO_REPLY_CHAT = booleanPreferencesKey("ai_auto_reply_chat")
    private val KEY_API_KEY = stringPreferencesKey("ai_api_key") // mirrored to encrypted prefs

    private val gson = Gson()

    /** Save config for [botId]; [apiKey] is also written to encrypted prefs. */
    suspend fun saveConfig(botId: String, config: AiBrainConfig) = withContext(dispatcher) {
        val key = "ai_config_$botId"
        dataStore.edit { preferences ->
            preferences[stringPreferencesKey("${key}_provider")] = config.provider.name
            preferences[stringPreferencesKey("${key}_base_url")] = config.baseUrl
            preferences[stringPreferencesKey("${key}_model")] = config.model
            preferences[stringPreferencesKey("${key}_system_prompt")] = config.systemPrompt
            preferences[longPreferencesKey("${key}_decision_interval_ms")] = config.decisionIntervalMs
            preferences[booleanPreferencesKey("${key}_auto_reply_chat")] = config.autoReplyChat
            preferences[stringPreferencesKey("${key}_api_key")] = config.apiKey
        }
        encryptedPrefs?.edit()?.apply {
            putString("ai_apikey_$botId", config.apiKey)
            apply()
        }
    }

    /** Load config for [botId], falling back to defaults if none stored. */
    suspend fun loadConfig(botId: String): AiBrainConfig = withContext(dispatcher) {
        val key = "ai_config_$botId"
        dataStore.data.first().let { prefs ->
            val providerName = prefs[stringPreferencesKey("${key}_provider")] ?: AiBrainProvider.RULE_BASED.name
            val provider = AiBrainProvider.valueOf(providerName)
            val storedKey = prefs[stringPreferencesKey("${key}_api_key")]
            val encryptedKey = encryptedPrefs?.getString("ai_apikey_$botId", "")
            val apiKey = storedKey ?: encryptedKey ?: ""
            AiBrainConfig(
                provider = provider,
                baseUrl = prefs[stringPreferencesKey("${key}_base_url")] ?: configDefaults.baseUrl,
                apiKey = apiKey,
                model = prefs[stringPreferencesKey("${key}_model")] ?: configDefaults.model,
                systemPrompt = prefs[stringPreferencesKey("${key}_system_prompt")] ?: configDefaults.systemPrompt,
                decisionIntervalMs = prefs[longPreferencesKey("${key}_decision_interval_ms")] ?: configDefaults.decisionIntervalMs,
                autoReplyChat = prefs[booleanPreferencesKey("${key}_auto_reply_chat")] ?: configDefaults.autoReplyChat,
            )
        }
    }

    /** Clear config for [botId]. */
    suspend fun clearConfig(botId: String) = withContext(dispatcher) {
        val key = "ai_config_$botId"
        dataStore.edit { preferences ->
            preferences.remove(stringPreferencesKey("${key}_provider"))
            preferences.remove(stringPreferencesKey("${key}_base_url"))
            preferences.remove(stringPreferencesKey("${key}_model"))
            preferences.remove(stringPreferencesKey("${key}_system_prompt"))
            preferences.remove(longPreferencesKey("${key}_decision_interval_ms"))
            preferences.remove(booleanPreferencesKey("${key}_auto_reply_chat"))
            preferences.remove(stringPreferencesKey("${key}_api_key"))
        }
        encryptedPrefs?.edit()?.apply {
            remove("ai_apikey_$botId")
            apply()
        }
    }

    private val configDefaults = AiBrainConfig()
}

/** Top-level delegate exposing a lazily-created DataStore for "nexo_ai_brain". */
private val Context.nexoAiBrainDataStore: DataStore<Preferences> by preferencesDataStore(name = "nexo_ai_brain")
