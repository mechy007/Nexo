package com.nexo.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import com.nexo.app.ai.BotBrainRunner
import com.nexo.app.bot.BotWorldStateStore
import com.nexo.app.model.AppConfig
import com.nexo.app.model.FriendSession
import com.nexo.app.model.RealmsWorld
import com.nexo.app.model.XboxTokens
import com.nexo.app.network.BedrockBotClient
import com.nexo.app.runtime.NexoRuntime
import com.nexo.app.ui.NexoActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext

/**
 * Foreground service (remoteMessaging) that hosts multiple concurrent
 * [BedrockBotClient] sessions and one AI brain loop per active bot.
 *
 * Shares ONE BedrockBotClient.Instance, ONE BotWorldStateStore, and ONE
 * BotBrainRunner with NexoController via [NexoRuntime] — no split-brain.
 *
 * Brain lifecycle is tied to session connection state: the brain starts when
 * [BedrockBotClient.onConnected] fires and stops when [BedrockBotClient.onDisconnected]
 * fires, so bots are never started before a session actually connects.
 *
 * Each session owns its own [BedrockBotClient] transport, so bots run
 * concurrently. A single [BotWorldStateStore] holds the per-bot snapshot, and a
 * [BotBrainRunner] runs the per-bot AI loop (LLM or rule-based). A
 * [LocalWebSocketBridge] exposes bot events + action commands to external AI
 * agents on 127.0.0.1:8765.
 *
 * Actions:
 *   com.nexo.app.action.START_BOT  (extras: sessionId, botId, botType, host, port, friendXuid, accessToken, realmWorldId)
 *   com.nexo.app.action.STOP_BOT   (extra: sessionId)
 *   com.nexo.app.action.STOP_ALL
 *
 * All session/brain lifecycle runs on [Dispatchers.IO]; never blocks the main
 * thread.
 */
class BotForegroundService : Service() {

    private lateinit var notificationManager: NotificationManager
    private lateinit var wakeLock: PowerManager.WakeLock

    // Shared instances — one each across the service and NexoController.
    private val botClient: BedrockBotClient by lazy { NexoRuntime.botClient }
    private val worldState: BotWorldStateStore by lazy { NexoRuntime.worldState }
    private val brainRunner: BotBrainRunner by lazy { NexoRuntime.brainRunner }

    private val serviceScopeJob = SupervisorJob()
    private val serviceScope = CoroutineScope(serviceScopeJob + Dispatchers.IO)

    // sessionId -> botId for brain lifecycle tracking
    private val sessionToBotId = mutableMapOf<String, String>()

    override fun onCreate() {
        super.onCreate()
        NexoRuntime.init(this)
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        createNotificationChannel()
        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = powerManager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK, "Nexo:BotForegroundService:wakeLock"
        ).apply { setReferenceCounted(false) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        when (action) {
            "com.nexo.app.action.START_BOT" -> {
                // Android O+: call startForeground synchronously within 5s of startForegroundService.
                val sessionId = intent.getStringExtra("sessionId") ?: "bot_${sessionToBotId.size}"
                val botId = intent.getStringExtra("botId") ?: sessionId
                startForeground(notificationId, buildNotification("Nexo bot starting ($sessionId)"))
                serviceScope.launch {
                    startBotLocked(sessionId, botId, intent)
                }
            }
            "com.nexo.app.action.STOP_BOT" -> {
                val sessionId = intent.getStringExtra("sessionId")
                sessionId?.let {
                    serviceScope.launch { stopBotLocked(it) }
                }
                if (botClient.getSessions().isEmpty()) {
                    serviceScope.launch { stopSelfIfIdle() }
                }
            }
            "com.nexo.app.action.STOP_ALL" -> {
                serviceScope.launch { stopAllBots() }
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        // Stop all bots (disconnects transports, stops brain runners) before
        // cancelling the service scope, so no shared runtime work survives.
        runBlocking {
            stopAllBots()
            NexoRuntime.stopWsBridge()
        }
        serviceScopeJob.cancel()
        if (wakeLock.isHeld) {
            wakeLock.release()
        }
        stopForeground(Service.STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    // ------------------------------------------------------------------
    // Bot lifecycle
    // ------------------------------------------------------------------

    private suspend fun startBotLocked(
        sessionId: String,
        botId: String,
        intent: Intent,
    ) {
        // Enforce concurrent-bot limit from config.
        if (botClient.getSessions().size >= AppConfig().maxConcurrentBots) {
            Log.w("Nexo", "Max concurrent bots reached; refusing $sessionId")
            return
        }
        val botType = intent.getStringExtra("botType") ?: "raknet"
        val host = intent.getStringExtra("host") ?: ""
        val port = intent.getIntExtra("port", 0)
        val friendXuid = intent.getStringExtra("friendXuid")
        val accessToken = intent.getStringExtra("accessToken")
        val mctoken = intent.getStringExtra("mctoken")
        val multiplayerToken = intent.getStringExtra("multiplayerToken")
        val xboxLiveToken = intent.getStringExtra("xboxLiveToken")
        val userHash = intent.getStringExtra("userHash")
        val xuid = intent.getStringExtra("xuid")
        val gamertag = intent.getStringExtra("gamertag")
        val realmsWorldId = intent.getLongExtra("realmsWorldId", -1)
        val networkId = intent.getStringExtra("networkId")
        val peerId = intent.getStringExtra("peerId")
        val signallingProtocol = intent.getStringExtra("signallingProtocol")
        val connectionType = intent.getIntExtra("connectionType", -1)
        val worldNonce = intent.getStringExtra("worldNonce")

        // Register brain lifecycle callbacks BEFORE connecting so they fire
        // when the session actually connects (onConnected) or disconnects
        // (onDisconnected), not merely when a connect request is issued.
        botClient.onConnected[sessionId] = {
            sessionToBotId[sessionId]?.let { brainRunner.start(it, sessionId) }
        }
        botClient.onDisconnected[sessionId] = { _ ->
            val disconnectedBotId = sessionToBotId.remove(sessionId)
            serviceScope.launch {
                disconnectedBotId?.let { brainRunner.stop(it) }
                stopSelfIfIdle()
            }
        }
        sessionToBotId[sessionId] = botId

        when (botType) {
            "raknet" -> {
                if (host.isNotEmpty() && port > 0) {
                    botClient.connectRakNet(sessionId, host, port)
                    startForeground(notificationId, buildNotification("Nexo bot starting ($sessionId)"))
                    if (!wakeLock.isHeld) wakeLock.acquire()
                }
            }
            "nethernet" -> {
                if (friendXuid != null && (accessToken != null || mctoken != null)) {
                    val route = if (networkId != null && peerId != null && signallingProtocol != null && connectionType >= 0) {
                        com.nexo.app.model.FriendWorldRoute(
                            connectionType = connectionType,
                            networkId = networkId,
                            peerId = peerId,
                            signallingProtocol = signallingProtocol,
                        )
                    } else null
                    val friend = FriendSession(
                        xuid = friendXuid,
                        gamertag = friendXuid,
                        titleId = "Minecraft",
                        deviceType = "Android",
                        joinInfo = friendXuid,
                        route = route,
                        worldNonce = worldNonce,
                    )
                    val tokens = XboxTokens(
                        accessToken = accessToken ?: "",
                        refreshToken = "",
                        expiresAtMs = 0,
                        xboxLiveToken = xboxLiveToken,
                        xboxLiveExpiresAtMs = 0,
                        userHash = userHash,
                        gamertag = gamertag,
                        xuid = xuid,
                        mctoken = mctoken,
                        multiplayerToken = multiplayerToken,
                    )
                    botClient.connectNetherNet(sessionId, friend, tokens)
                    startForeground(notificationId, buildNotification("Nexo bot starting ($sessionId)"))
                    if (!wakeLock.isHeld) wakeLock.acquire()
                }
            }
            "realms" -> {
                if (realmsWorldId >= 0 && (accessToken != null || mctoken != null)) {
                    val world = RealmsWorld(
                        worldId = realmsWorldId,
                        name = "Realm $realmsWorldId",
                        owner = "",
                        state = "open",
                        joinEnabled = true,
                        lastModifiedMs = System.currentTimeMillis(),
                    )
                    val tokens = XboxTokens(
                        accessToken = accessToken ?: "",
                        refreshToken = "",
                        expiresAtMs = 0,
                        xboxLiveToken = xboxLiveToken,
                        xboxLiveExpiresAtMs = 0,
                        userHash = userHash,
                        gamertag = gamertag,
                        xuid = xuid,
                        mctoken = mctoken,
                        multiplayerToken = multiplayerToken,
                    )
                    botClient.connectRealms(sessionId, world, tokens)
                    startForeground(notificationId, buildNotification("Nexo bot starting ($sessionId)"))
                    if (!wakeLock.isHeld) wakeLock.acquire()
                }
            }
        }
    }

    private suspend fun stopBotLocked(sessionId: String) {
        val botId = sessionToBotId.remove(sessionId)
        botId?.let { brainRunner.stop(it) }
        botClient.disconnect(sessionId)
    }

    private suspend fun stopAllBots() {
        botClient.disconnectAll()
        sessionToBotId.keys.toList().forEach { sessionId ->
            val botId = sessionToBotId.remove(sessionId)
            botId?.let { brainRunner.stop(it) }
        }
        stopSelfIfIdle()
    }

    private suspend fun stopSelfIfIdle() = withContext(Dispatchers.IO) {
        if (botClient.getSessions().isEmpty() && !brainRunner.isAnyRunning()) {
            stopSelf()
        }
    }

    /** Handle a JSON action command received from the WebSocket bridge. */
    private fun onExternalCommand(command: String) {
        // Expected JSON: {"botId": "...", "action": "say|walk_to|...", ...}
        serviceScope.launch {
            try {
                val obj = com.google.gson.JsonParser.parseString(command).asJsonObject
                val botId = obj.get("botId")?.asString.orEmpty()
                if (botId.isNotEmpty()) {
                    brainRunner.executeExternal(botId, command)
                } else {
                    Log.w("Nexo", "WebSocket command missing botId: $command")
                }
            } catch (e: Exception) {
                Log.w("Nexo", "Invalid WebSocket command: $command", e)
            }
        }
    }

    // ------------------------------------------------------------------
    // Notification
    // ------------------------------------------------------------------

    private fun createNotificationChannel() {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                "nexo_bots",
                "Nexo Bot Connections",
                NotificationManager.IMPORTANCE_LOW
            )
            notificationManager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(contentText: String): Notification {
        val channelId = "nexo_bots"
        val intent = Intent(this, NexoActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        }
        val pendingIntent = PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, channelId)
            .setContentTitle("Nexo")
            .setContentText(contentText)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .build()
    }

    private val notificationId = 1001
}
