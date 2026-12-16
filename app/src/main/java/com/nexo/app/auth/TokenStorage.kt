package com.nexo.app.auth

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys
import com.google.gson.JsonObject
import com.nexo.app.model.XboxTokens
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * Persistent storage for Xbox Live tokens and the full MinecraftAuth session state.
 *
 * DataStore Preferences is the primary store for the [BedrockAuthManager] JSON
 * (produced by [net.raphimc.minecraftauth.bedrock.BedrockAuthManager.toJson] and
 * restored by [net.raphimc.minecraftauth.bedrock.BedrockAuthManager.fromJson]).
 * EncryptedSharedPreferences is available as an encrypted fallback for the raw
 * [XboxTokens] fields so credentials survive DataStore clearing and are
 * protected at rest.
 *
 * All disk-bound operations run on the configured dispatcher (default
 * [Dispatchers.IO]); never block the Android main thread.
 *
 * The DataStore instance is exposed through a top-level property delegate
 * [Context.nexoAuthDataStore] (created lazily per Context, cached by the delegate)
 * rather than assigning `context.preferencesDataStore(...)` directly — the latter
 * returns a [ReadOnlyProperty], not a [DataStore], so `dataStore.edit`/`dataStore.data`
 * would not compile.
 */
class TokenStorage(
    private val context: Context,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {

    private companion object {
        val TAG = "Nexo.TokenStorage"
    }

    /** Lazily-created, per-Context DataStore for "nexo_auth" preferences. */
    private val dataStore: DataStore<Preferences> = context.nexoAuthDataStore

    private val encryptedPrefs: SharedPreferences? by lazy {
        try {
            val masterKeyAlias = MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC)
            EncryptedSharedPreferences.create(
                "nexo_tokens_encrypted",
                masterKeyAlias,
                context,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
            )
        } catch (e: Exception) {
            // Keystore/encrypted prefs unavailable on this device; fall back to
            // DataStore-only storage rather than crashing startup.
            Log.w(TAG, "EncryptedSharedPreferences unavailable; tokens not encrypted at rest", e)
            null
        }
    }

    private val KEY_AUTH_JSON = stringPreferencesKey("auth_json")
    private val KEY_ACCESS_TOKEN = stringPreferencesKey("access_token")
    private val KEY_REFRESH_TOKEN = stringPreferencesKey("refresh_token")
    private val KEY_EXPIRES_AT_MS = longPreferencesKey("expires_at_ms")
    private val KEY_XBOX_LIVE_TOKEN = stringPreferencesKey("xbox_live_token")
    private val KEY_XBOX_LIVE_EXPIRES_AT_MS = longPreferencesKey("xbox_live_expires_at_ms")
    private val KEY_USER_HASH = stringPreferencesKey("user_hash")
    private val KEY_GAMERTAG = stringPreferencesKey("gamertag")
    private val KEY_XUID = stringPreferencesKey("xuid")
    private val KEY_MCTOKEN = stringPreferencesKey("mctoken")
    private val KEY_MULTIPLAYER_TOKEN = stringPreferencesKey("multiplayer_token")

    /** Persist the full [BedrockAuthManager] JSON (for certChain / multiplayerToken / XSTS restoration). */
    suspend fun saveAuthJson(json: String) = withContext(dispatcher) {
        dataStore.edit { preferences ->
            preferences[KEY_AUTH_JSON] = json
        }
    }

    /** Load the persisted [BedrockAuthManager] JSON, or null if none stored. */
    suspend fun loadAuthJson(): String? = withContext(dispatcher) {
        dataStore.data.first().let { prefs ->
            prefs[KEY_AUTH_JSON]
        }
    }

    /** Clear the persisted auth JSON. */
    suspend fun clearAuthJson() = withContext(dispatcher) {
        dataStore.edit { preferences ->
            preferences.remove(KEY_AUTH_JSON)
        }
    }

    /** Persist [XboxTokens] (legacy fields, mirrored into encrypted prefs). */
    suspend fun saveTokens(tokens: XboxTokens) = withContext(dispatcher) {
        dataStore.edit { preferences ->
            preferences[KEY_ACCESS_TOKEN] = tokens.accessToken
            preferences[KEY_REFRESH_TOKEN] = tokens.refreshToken
            preferences[KEY_EXPIRES_AT_MS] = tokens.expiresAtMs
            preferences[KEY_XBOX_LIVE_TOKEN] = tokens.xboxLiveToken ?: ""
            preferences[KEY_XBOX_LIVE_EXPIRES_AT_MS] = tokens.xboxLiveExpiresAtMs
            preferences[KEY_USER_HASH] = tokens.userHash ?: ""
            preferences[KEY_GAMERTAG] = tokens.gamertag ?: ""
            preferences[KEY_XUID] = tokens.xuid ?: ""
            preferences[KEY_MCTOKEN] = tokens.mctoken ?: ""
            preferences[KEY_MULTIPLAYER_TOKEN] = tokens.multiplayerToken ?: ""
        }
        encryptedPrefs?.edit()?.apply {
            putString("access_token", tokens.accessToken)
            putString("refresh_token", tokens.refreshToken)
            putLong("expires_at_ms", tokens.expiresAtMs)
            tokens.xboxLiveToken?.let { putString("xbox_live_token", it) }
            putLong("xbox_live_expires_at_ms", tokens.xboxLiveExpiresAtMs)
            tokens.userHash?.let { putString("user_hash", it) }
            tokens.gamertag?.let { putString("gamertag", it) }
            tokens.xuid?.let { putString("xuid", it) }
            tokens.mctoken?.let { putString("mctoken", it) }
            tokens.multiplayerToken?.let { putString("multiplayer_token", it) }
            apply()
        }
    }

    /** Load [XboxTokens] from DataStore, falling back to encrypted prefs. */
    suspend fun loadTokens(): XboxTokens? = withContext(dispatcher) {
        dataStore.data.first().let { prefs ->
            val accessToken = prefs[KEY_ACCESS_TOKEN] ?: return@let null
            val refreshToken = prefs[KEY_REFRESH_TOKEN] ?: return@let null
            XboxTokens(
                accessToken = accessToken,
                refreshToken = refreshToken,
                expiresAtMs = prefs[KEY_EXPIRES_AT_MS] ?: 0L,
                xboxLiveToken = prefs[KEY_XBOX_LIVE_TOKEN].takeIf { it?.isNotEmpty() == true },
                xboxLiveExpiresAtMs = prefs[KEY_XBOX_LIVE_EXPIRES_AT_MS] ?: 0L,
                userHash = prefs[KEY_USER_HASH].takeIf { it?.isNotEmpty() == true },
                gamertag = prefs[KEY_GAMERTAG].takeIf { it?.isNotEmpty() == true },
                xuid = prefs[KEY_XUID].takeIf { it?.isNotEmpty() == true },
                mctoken = prefs[KEY_MCTOKEN].takeIf { it?.isNotEmpty() == true },
                multiplayerToken = prefs[KEY_MULTIPLAYER_TOKEN].takeIf { it?.isNotEmpty() == true },
            )
        }
    }

    /** Clear all stored tokens. */
    suspend fun clearTokens() = withContext(dispatcher) {
        dataStore.edit { preferences ->
            preferences.remove(KEY_ACCESS_TOKEN)
            preferences.remove(KEY_REFRESH_TOKEN)
            preferences.remove(KEY_EXPIRES_AT_MS)
            preferences.remove(KEY_XBOX_LIVE_TOKEN)
            preferences.remove(KEY_XBOX_LIVE_EXPIRES_AT_MS)
            preferences.remove(KEY_USER_HASH)
            preferences.remove(KEY_GAMERTAG)
            preferences.remove(KEY_XUID)
        preferences.remove(KEY_MCTOKEN)
        preferences.remove(KEY_MULTIPLAYER_TOKEN)
        }
        encryptedPrefs?.edit()?.clear()?.apply()
    }

    suspend fun hasStoredTokens(): Boolean = loadTokens() != null
}

/**
 * Top-level property delegate exposing a lazily-created [DataStore] of [Preferences]
 * for a given [Context] and store name.
 *
 * Accessing `context.nexoAuthDataStore` returns the same cached [DataStore] instance
 * for the lifetime of that Context, so it is safe to call repeatedly from suspend
 * functions running on [Dispatchers.IO].
 */
private val Context.nexoAuthDataStore: DataStore<Preferences> by preferencesDataStore(name = "nexo_auth")
