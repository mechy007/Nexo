package com.nexo.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.ActivityNotFoundException
import android.util.Log
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nexo.app.ai.AiBrainConfig
import com.nexo.app.ai.AiBrainProvider
import com.nexo.app.ai.LlmAction
import com.nexo.app.bot.CodecSelfTest
import com.nexo.app.model.XboxLoginPhase
import com.nexo.app.network.BotSession
import com.nexo.app.network.BotState
import com.nexo.app.ui.NexoColors.Accent
import com.nexo.app.ui.NexoColors.Background
import com.nexo.app.ui.NexoColors.Danger
import com.nexo.app.ui.NexoColors.Surface
import com.nexo.app.ui.NexoColors.SurfaceVariant
import com.nexo.app.ui.NexoColors.TextPrimary
import com.nexo.app.ui.NexoColors.TextSecondary
import com.nexo.app.ui.NexoColors.Warning
import kotlinx.coroutines.launch

/** Start [intent] safely, logging and swallowing ActivityNotFoundException so a
 *  missing browser/settings activity never crashes the UI. */
private fun safeStartActivity(context: Context, intent: Intent) {
    try {
        context.startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        Log.w("Nexo.Screens", "No activity to handle intent: $intent", e)
    }
}

@Composable
fun BotsScreen(controller: NexoController) {
    val sessions by controller.sessionsState.collectAsState()
    val isLoggedIn by controller.isLoggedIn.collectAsState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
    ) {
        Text("Bots", style = MaterialTheme.typography.headlineMedium, color = TextPrimary)
        Spacer(modifier = Modifier.height(8.dp))
        if (!isLoggedIn) {
            Text(
                "Sign in with Xbox Live in Friends to join friend worlds, or connect via RakNet/LAN.",
                style = MaterialTheme.typography.bodyMedium,
                color = TextSecondary,
                modifier = Modifier.padding(bottom = 8.dp),
            )
        }
        if (sessions.isEmpty()) {
            NexoCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("No active bots", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        "Open the Friends tab to join a friend's world, scan LAN, or connect to a Bedrock server.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary,
                    )
                }
            }
        } else {
            LazyColumn(modifier = Modifier.fillMaxSize()) {
                items(sessions, key = { it.id }) { session ->
                    BotCard(session = session, controller = controller)
                }
            }
        }
    }
}

@Composable
private fun BotCard(session: BotSession, controller: NexoController) {
    val botId = controller.botIdForSession(session.id)
    val state by controller.worldState.flowFor(botId).collectAsState()
    val isConnected = session.state == BotState.Connected
    val coords = "${state.position.x.toInt()}, ${state.position.y.toInt()}, ${state.position.z.toInt()}"

    NexoCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = session.target,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = TextPrimary,
                            overflow = TextOverflow.Ellipsis,
                            maxLines = 1,
                        )
                        Text(
                            text = "  •  ${session.type.name}",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary,
                        )
                    }
                    Text(
                        text = "Status: ${session.state.name}  ${if (isConnected) "●" else "○"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isConnected) Accent else TextSecondary,
                    )
                    Text(
                        text = "Bot: $botId  |  $coords  |  HP ${state.health.toInt()}/${state.hunger.toInt()}",
                        style = MaterialTheme.typography.bodySmall,
                        overflow = TextOverflow.Ellipsis,
                        color = TextPrimary,
                    )
                    Text(
                        text = "Dim: ${state.dimension.ifBlank { "—" }}  |  Mode: ${state.gameMode}  |  Nearby: ${state.nearbyEntities.size}",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary,
                    )
                }
                Row {
                    if (isConnected) {
                        IconButton(onClick = { controller.stopBot(session.id) }) {
                            Icon(Icons.Filled.Stop, contentDescription = "Stop bot", tint = Danger)
                        }
                    }
                    IconButton(onClick = { controller.refreshSessions() }) {
                        Icon(Icons.Filled.Refresh, contentDescription = "Refresh", tint = TextSecondary)
                    }
                    IconButton(onClick = { controller.selectedBotIdState.value = botId }) {
                        Icon(Icons.Filled.Info, contentDescription = "Select bot", tint = Accent)
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Live health card + radar.
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                LiveSystemHealthCard(
                    session = session,
                    worldState = state,
                    controller = controller,
                    botId = botId,
                    modifier = Modifier.weight(1.3f),
                )
                TacticalEntityRadar(
                    worldState = state,
                    modifier = Modifier
                        .weight(1f)
                        .height(160.dp),
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Emergency stop / clear stop / disconnect.
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = { controller.emergencyStop(botId) },
                    enabled = isConnected,
                    colors = ButtonDefaults.buttonColors(containerColor = Danger, contentColor = Background),
                    modifier = Modifier.weight(1f),
                ) { Text("E-Stop", maxLines = 1) }
                Button(
                    onClick = { controller.clearEmergencyStop(botId) },
                    enabled = state.emergencyStopped,
                    colors = ButtonDefaults.buttonColors(containerColor = Warning, contentColor = Background),
                    modifier = Modifier.weight(1f),
                ) { Text("Clear", maxLines = 1) }
                Button(
                    onClick = { controller.stopBot(session.id) },
                    enabled = isConnected,
                    colors = ButtonDefaults.buttonColors(containerColor = SurfaceVariant, contentColor = TextPrimary),
                    modifier = Modifier.weight(1f),
                ) { Text("Leave", maxLines = 1) }
            }
        }
    }
}

/** Friends tab: Xbox login, friends list with join, plus RakNet / LAN / Realms deploy panels. */
@Composable
fun FriendsAndDeployScreen(
    controller: NexoController,
    onRequestNotifications: () -> Unit,
) {
    val context = LocalContext.current
    val isLoggedIn by controller.isLoggedIn.collectAsState()
    val tokens by controller.tokensState.collectAsState()
    val loginPhase by controller.loginPhase.collectAsState()
    val loginError by controller.loginError.collectAsState()
    val loginInfo by controller.loginInfoState.collectAsState()
    val friends by controller.friendSessionsState.collectAsState()
    val isLoadingFriends by controller.isLoadingFriendsState.collectAsState()
    val isJoining by controller.isJoiningFriendState.collectAsState()
    val joinStatus by controller.friendJoinStatusState.collectAsState()
    val lanServers by controller.lanServersState.collectAsState()
    val isScanning by controller.isLanScanningState.collectAsState()
    val realms by controller.realmsWorldsState.collectAsState()

    var host by rememberSaveable { mutableStateOf("") }
    var port by rememberSaveable { mutableStateOf("19132") }
    var botName by rememberSaveable { mutableStateOf("NexoBot") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
    ) {
        Text("Friends & Deploy", style = MaterialTheme.typography.headlineMedium, color = TextPrimary)
        Spacer(modifier = Modifier.height(10.dp))

        // ---- Xbox Login Card ----
        NexoCard(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Xbox Live Sign-In", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                    Spacer(modifier = Modifier.weight(1f))
                    if (loginPhase == XboxLoginPhase.SigningIn) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), color = Accent)
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))

                when (loginPhase) {
                    XboxLoginPhase.SignedOut, XboxLoginPhase.Failed -> {
                        loginError?.let { error ->
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.Filled.Warning, contentDescription = null, tint = Warning)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = error.friendlyMessage,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Warning,
                                )
                            }
                        }
                        if (loginInfo == null) {
                            Button(
                                onClick = { controller.beginLogin() },
                                modifier = Modifier.fillMaxWidth(),
                                colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Background),
                            ) { Text(if (loginPhase == XboxLoginPhase.Failed) "Retry Xbox sign-in" else "Sign in with Xbox (device code)") }
                        }
                    }
                    XboxLoginPhase.AwaitingCode -> {
                        loginInfo?.let { info ->
                            Column {
                                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = "User code: ${info.userCode}",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = Accent,
                                    )
                                    Spacer(modifier = Modifier.weight(1f))
                                    IconButton(onClick = {
                                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        clipboard.setPrimaryClip(ClipData.newPlainText("device_code", info.userCode))
                                    }) {
                                        Icon(Icons.Filled.ContentCopy, contentDescription = "Copy code", tint = TextPrimary)
                                    }
                                    IconButton(onClick = {
                                        safeStartActivity(
                                            context,
                                            Intent(Intent.ACTION_VIEW, android.net.Uri.parse(info.verificationUri)),
                                        )
                                    }) {
                                        Icon(Icons.Filled.OpenInBrowser, contentDescription = "Open browser", tint = Accent)
                                    }
                                }
                                Text("Go to: ${info.verificationUri}", style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                                Spacer(modifier = Modifier.height(8.dp))
                                Button(
                                    onClick = { controller.completeLogin(info.deviceCode) },
                                    modifier = Modifier.fillMaxWidth(),
                                    colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Background),
                                ) { Text("I approved the code") }
                            }
                        }
                    }
                    XboxLoginPhase.SigningIn -> {
                        Text("Contacting Microsoft / Xbox Live…", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
                    }
                    XboxLoginPhase.SignedIn -> {
                        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "Signed in: ${tokens?.gamertag ?: "?"} (${tokens?.xuid ?: "?"})",
                                style = MaterialTheme.typography.bodyMedium,
                                color = Accent,
                                modifier = Modifier.weight(1f),
                            )
                            Button(
                                onClick = { controller.signOut() },
                                colors = ButtonDefaults.buttonColors(containerColor = SurfaceVariant, contentColor = TextPrimary),
                            ) { Text("Sign out") }
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Button(
                            onClick = { controller.ensureValidTokens() },
                            colors = ButtonDefaults.buttonColors(containerColor = SurfaceVariant, contentColor = TextPrimary),
                        ) { Text("Refresh tokens") }
                    }
                }
            }
        }

        // ---- Friends list with one-tap Join World ----
        if (isLoggedIn) {
            NexoCard(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("Xbox Live Friends (NetherNet)", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                        Spacer(modifier = Modifier.weight(1f))
                        Button(
                            onClick = { controller.loadJoinableSessions() },
                            enabled = !isLoadingFriends && !isJoining,
                            colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Background),
                        ) {
                            Text(if (isLoadingFriends) "Loading…" else "Refresh")
                        }
                    }
                    if (isLoadingFriends || isJoining) {
                        Spacer(modifier = Modifier.height(6.dp))
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), color = Accent)
                    }
                    joinStatus?.let { status ->
                        Text(
                            text = status,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (status.startsWith("Join failed") || status.startsWith("No ")) Danger else Accent,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    if (friends.isEmpty() && !isLoadingFriends) {
                        Text("No joinable friends found. Tap Refresh to query Xbox Live.", style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                    } else {
                        friends.forEach { friend ->
                            val playing = friend.minecraftActive
                            val presenceBadge = when {
                                playing -> "Playing Minecraft"
                                friend.presence == "Online" -> "Online"
                                friend.presence == "Away" -> "Away"
                                else -> "Offline"
                            }
                            val badgeColor = when {
                                playing -> Accent
                                friend.presence == "Online" -> Accent
                                friend.presence == "Away" -> Warning
                                else -> TextSecondary
                            }
                            ListItem(
                                colors = ListItemDefaults.colors(containerColor = Surface),
                                modifier = Modifier.clickable(enabled = !isJoining) {
                                    controller.joinAndStartFriendWorld(botName.ifBlank { "NexoBot" }, friend)
                                },
                                headlineContent = {
                                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        Text(friend.gamertag.ifBlank { friend.xuid }, style = MaterialTheme.typography.bodyMedium, color = TextPrimary)
                                        Spacer(modifier = Modifier.weight(1f))
                                        NexoPillBadge(text = presenceBadge, color = badgeColor, textColor = Background)
                                    }
                                },
                                supportingContent = {
                                    Text("${friend.deviceType} · ${friend.titleId}", style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                                },
                            )
                        }
                    }
                }
            }
        }

        // ---- RakNet Server panel ----
        NexoCard(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text("Dedicated Server (RakNet)", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = host,
                        onValueChange = { host = it },
                        label = { Text("Host") },
                        placeholder = { Text("192.168.1.42") },
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = port,
                        onValueChange = { port = it },
                        label = { Text("Port") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.width(96.dp),
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                Button(
                    onClick = {
                        val p = port.toIntOrNull()
                        if (host.isNotBlank() && p != null) {
                            controller.startRakNetBot(botName.ifBlank { "NexoBot" }, host.trim(), p)
                        }
                    },
                    enabled = host.isNotBlank() && port.toIntOrNull() != null,
                    colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Background),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Connect RakNet")
                }
            }
        }

        // ---- LAN Scan panel ----
        NexoCard(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("LAN Discovery", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                    Spacer(modifier = Modifier.weight(1f))
                    if (isScanning) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), color = Accent)
                        Spacer(modifier = Modifier.width(8.dp))
                    }
                    Button(
                        onClick = { if (isScanning) controller.stopLanScan() else controller.startLanScan() },
                        colors = ButtonDefaults.buttonColors(containerColor = SurfaceVariant, contentColor = TextPrimary),
                    ) {
                        Text(if (isScanning) "Stop" else "Scan")
                    }
                }
                if (lanServers.isEmpty() && !isScanning) {
                    Text("No LAN servers found.", style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                } else {
                    lanServers.forEach { server ->
                        ListItem(
                            colors = ListItemDefaults.colors(containerColor = Surface),
                            modifier = Modifier.clickable { controller.startRakNetBot(botName.ifBlank { "NexoBot" }, server.address, server.port) },
                            headlineContent = { Text("${server.address}:${server.port}", color = TextPrimary) },
                            supportingContent = { Text("${server.motd} · ${server.playerCount}/${server.maxPlayers} · v${server.version}", color = TextSecondary) },
                        )
                    }
                }
            }
        }

        // ---- Realms panel ----
        if (isLoggedIn) {
            NexoCard(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("Minecraft Realms", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                        Spacer(modifier = Modifier.weight(1f))
                        Button(
                            onClick = { controller.loadRealms() },
                            colors = ButtonDefaults.buttonColors(containerColor = SurfaceVariant, contentColor = TextPrimary),
                        ) { Text("Refresh") }
                    }
                    if (realms.isEmpty()) {
                        Text("No Realms worlds.", style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                    } else {
                        realms.forEach { world ->
                            ListItem(
                                colors = ListItemDefaults.colors(containerColor = Surface),
                                modifier = Modifier.clickable {
                                    if (world.joinEnabled) controller.startRealmsBot(botName.ifBlank { "NexoBot" }, world)
                                },
                                headlineContent = { Text(world.name, color = TextPrimary) },
                                supportingContent = { Text("Owner: ${world.owner} · ${world.state}", color = TextSecondary) },
                            )
                        }
                    }
                }
            }
        }

        // ---- Bot name config ----
        NexoCard(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text("Bot Configuration", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                Spacer(modifier = Modifier.height(6.dp))
                OutlinedTextField(
                    value = botName,
                    onValueChange = { botName = it },
                    label = { Text("Bot ID / Name") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Auth: ${if (tokens != null) "Xbox Live (${tokens?.gamertag ?: "?"})" else "Offline account"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                )
                Spacer(modifier = Modifier.height(6.dp))
                Button(
                    onClick = onRequestNotifications,
                    colors = ButtonDefaults.buttonColors(containerColor = SurfaceVariant, contentColor = TextPrimary),
                ) { Text("Request notification permission") }
            }
        }
    }
}

/** Skills tab: bot selector, pending confirmation banner, AI brain config, quick skill buttons. */
@Composable
fun SkillsScreen(controller: NexoController) {
    val sessions by controller.sessionsState.collectAsState()
    val selectedBotId by controller.selectedBotIdState.collectAsState()
    val aiConfig by controller.aiConfigState.collectAsState()
    val connectedSessions = sessions.filter { it.state == BotState.Connected }

    var selectedBotForSkill by remember { mutableStateOf<String?>(selectedBotId) }
    var providerMenuExpanded by remember { mutableStateOf(false) }
    var provider by remember { mutableStateOf(aiConfig.provider) }
    var baseUrl by remember { mutableStateOf(aiConfig.baseUrl) }
    var model by remember { mutableStateOf(aiConfig.model) }
    var apiKey by remember { mutableStateOf(aiConfig.apiKey) }
    var systemPrompt by remember { mutableStateOf(aiConfig.systemPrompt) }
    var decisionInterval by remember { mutableStateOf(aiConfig.decisionIntervalMs.toString()) }
    var autoReply by remember { mutableStateOf(aiConfig.autoReplyChat) }

    LaunchedEffect(selectedBotId, sessions) {
        val target = selectedBotId ?: connectedSessions.firstOrNull()?.let { controller.botIdForSession(it.id) }
        selectedBotForSkill = target
        target?.let { controller.loadAiConfig(it) }
    }

    LaunchedEffect(aiConfig) {
        provider = aiConfig.provider
        baseUrl = aiConfig.baseUrl
        model = aiConfig.model
        apiKey = aiConfig.apiKey
        systemPrompt = aiConfig.systemPrompt
        decisionInterval = aiConfig.decisionIntervalMs.toString()
        autoReply = aiConfig.autoReplyChat
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
    ) {
        Text("Skills & AI", style = MaterialTheme.typography.headlineMedium, color = TextPrimary)
        Spacer(modifier = Modifier.height(10.dp))

        // Bot selector.
        NexoCard(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text("Bot", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (connectedSessions.isEmpty()) {
                        Text("No connected bots. Join a world first.", style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                    } else {
                        connectedSessions.forEach { session ->
                            val botId = controller.botIdForSession(session.id)
                            val selected = selectedBotForSkill == botId
                            Button(
                                onClick = {
                                    selectedBotForSkill = botId
                                    controller.selectedBotIdState.value = botId
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (selected) Accent else SurfaceVariant,
                                    contentColor = if (selected) Background else TextPrimary,
                                ),
                            ) { Text(session.target) }
                        }
                    }
                }
            }
        }

        // Pending confirmation banner.
        val activeBotId = selectedBotForSkill
        val state = activeBotId?.let { controller.worldState.flowFor(it).collectAsState().value }
        state?.pendingConfirmationAction?.let { pending ->
            NexoCard(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Warning, contentDescription = null, tint = Warning)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Pending confirmation: $pending",
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextPrimary,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { activeBotId.let { controller.confirmPendingAction(it) } },
                            colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Background),
                        ) { Text("Approve") }
                        Button(
                            onClick = { activeBotId.let { controller.rejectPendingAction(it) } },
                            colors = ButtonDefaults.buttonColors(containerColor = SurfaceVariant, contentColor = TextPrimary),
                        ) { Text("Reject") }
                    }
                }
            }
        }

        // Quick skills.
        NexoCard(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text("Quick Skills", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                Text(
                    "Routed through GameplayActionGate + SafetyMonitor.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    QuickSkillButton(label = "Follow", action = LlmAction.Follow("Player"), controller = controller, botId = activeBotId)
                    QuickSkillButton(label = "Look", action = LlmAction.LookAt(0f, 64f, 0f), controller = controller, botId = activeBotId)
                    QuickSkillButton(label = "Say", action = LlmAction.Say("Hello from Nexo"), controller = controller, botId = activeBotId)
                    QuickSkillButton(label = "Jump", action = LlmAction.Jump, controller = controller, botId = activeBotId)
                    QuickSkillButton(label = "Stop", action = LlmAction.Idle, controller = controller, botId = activeBotId)
                }
            }
        }

        // AI Brain config.
        NexoCard(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text("AI Brain (LLM)", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                Spacer(modifier = Modifier.height(8.dp))
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Provider", style = MaterialTheme.typography.labelLarge, modifier = Modifier.width(100.dp), color = TextSecondary)
                    Box(modifier = Modifier.weight(1f)) {
                        Button(
                            onClick = { providerMenuExpanded = true },
                            colors = ButtonDefaults.buttonColors(containerColor = SurfaceVariant, contentColor = TextPrimary),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(provider.name)
                        }
                        DropdownMenu(
                            expanded = providerMenuExpanded,
                            onDismissRequest = { providerMenuExpanded = false },
                        ) {
                            AiBrainProvider.entries.forEach { p ->
                                DropdownMenuItem(
                                    text = { Text(p.name) },
                                    onClick = {
                                        provider = p
                                        providerMenuExpanded = false
                                    },
                                )
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                OutlinedTextField(value = baseUrl, onValueChange = { baseUrl = it }, label = { Text("Base URL") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = model, onValueChange = { model = it }, label = { Text("Model") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = apiKey, onValueChange = { apiKey = it }, label = { Text("API key") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = systemPrompt, onValueChange = { systemPrompt = it }, label = { Text("System prompt") }, modifier = Modifier.fillMaxWidth())
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = decisionInterval,
                        onValueChange = { decisionInterval = it },
                        label = { Text("Interval (ms)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f),
                    )
                    Checkbox(checked = autoReply, onCheckedChange = { autoReply = it })
                    Text("Auto-reply", style = MaterialTheme.typography.bodyMedium, color = TextPrimary)
                }
                Spacer(modifier = Modifier.height(8.dp))
                Button(
                    onClick = {
                        val interval = decisionInterval.toLongOrNull() ?: 5000L
                        val config = AiBrainConfig(
                            provider = provider,
                            baseUrl = baseUrl,
                            apiKey = apiKey,
                            model = model,
                            systemPrompt = systemPrompt,
                            decisionIntervalMs = interval,
                            autoReplyChat = autoReply,
                        )
                        activeBotId?.let { botId -> controller.saveAiConfig(botId, config) }
                    },
                    enabled = activeBotId != null,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Background),
                ) { Text("Save AI config") }
            }
        }
    }
}

@Composable
private fun QuickSkillButton(
    label: String,
    action: LlmAction,
    controller: NexoController,
    botId: String?,
) {
    Button(
        onClick = {
            botId?.let { id ->
                controller.launch {
                    controller.brainRunner.executeAction(id, action)
                }
            }
        },
        enabled = botId != null,
        colors = ButtonDefaults.buttonColors(containerColor = SurfaceVariant, contentColor = TextPrimary),
    ) {
        Text(label, style = MaterialTheme.typography.labelSmall)
    }
}

/** Activity tab: decision log + chat log + offline codec self-test. */
@Composable
fun ActivityScreen(controller: NexoController) {
    val sessions by controller.sessionsState.collectAsState()
    val selectedBotId by controller.selectedBotIdState.collectAsState()
    val codecReport by controller.codecDiagnosticState.collectAsState()

    val resolvedBotId = selectedBotId ?: sessions.firstOrNull()?.let { controller.botIdForSession(it.id) }
    val state = resolvedBotId?.let { controller.worldState.flowFor(it).collectAsState().value }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
    ) {
        Text("Activity", style = MaterialTheme.typography.headlineMedium, color = TextPrimary)
        Spacer(modifier = Modifier.height(10.dp))

        // Offline codec self-test.
        NexoCard(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text("Offline Codec Self-Test", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                Text(
                    "Zero network I/O: verifies Bedrock v975 packet round-trips and LAN beacon parsing.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                )
                Spacer(modifier = Modifier.height(8.dp))
                Button(
                    onClick = { controller.runCodecSelfTest() },
                    colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Background),
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Run Offline Codec Self-Test") }
                codecReport?.let { report ->
                    Column(modifier = Modifier.padding(top = 12.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = if (report.overallOk) Icons.Filled.CheckCircle else Icons.Filled.Close,
                                contentDescription = null,
                                tint = if (report.overallOk) Accent else Danger,
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = if (report.overallOk) "All checks passed" else "Self-test failed",
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (report.overallOk) Accent else Danger,
                            )
                        }
                        if (report.errors.isNotEmpty()) {
                            Text(
                                text = "Errors: ${report.errors.joinToString(", ")}",
                                style = MaterialTheme.typography.bodySmall,
                                color = Danger,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                        if (report.details.isNotEmpty()) {
                            Column(modifier = Modifier.padding(top = 4.dp)) {
                                report.details.forEach { detail ->
                                    Text(detail, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                                }
                            }
                        }
                    }
                }
            }
        }

        // Decision log.
        NexoCard(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text("Decision Log", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                if (state == null || state.decisionLog.isEmpty()) {
                    Text("No decisions yet.", style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                } else {
                    state.decisionLog.takeLast(20).reversed().forEach { entry ->
                        ListItem(
                            colors = ListItemDefaults.colors(containerColor = Surface),
                            headlineContent = { Text(entry.action, style = MaterialTheme.typography.bodyMedium, color = TextPrimary) },
                            supportingContent = { Text("[${entry.source}] ${entry.observation}", style = MaterialTheme.typography.bodySmall, color = TextSecondary) },
                        )
                    }
                }
            }
        }

        // Chat log.
        NexoCard(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text("Chat Log", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                if (state == null || state.chatLog.isEmpty()) {
                    Text("No chat yet.", style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                } else {
                    state.chatLog.takeLast(20).reversed().forEach { entry ->
                        ListItem(
                            colors = ListItemDefaults.colors(containerColor = Surface),
                            headlineContent = { Text(entry.source, style = MaterialTheme.typography.bodyMedium, color = TextPrimary) },
                            supportingContent = { Text(entry.message, style = MaterialTheme.typography.bodySmall, color = TextSecondary) },
                        )
                    }
                }
            }
        }
    }
}

/** Settings tab: account identity, WS bridge, notifications. */
@Composable
fun SettingsScreen(controller: NexoController) {
    val context = LocalContext.current
    val isLoggedIn by controller.isLoggedIn.collectAsState()
    val tokens by controller.tokensState.collectAsState()
    val loginInfo by controller.loginInfoState.collectAsState()
    val wsBridge by controller.wsBridgeState.collectAsState()

    var wsPort by remember { mutableStateOf(wsBridge.port.toString()) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
    ) {
        Text("Settings", style = MaterialTheme.typography.headlineMedium, color = TextPrimary)
        Spacer(modifier = Modifier.height(10.dp))

        // Account identity.
        NexoCard(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text("Microsoft / Xbox Live", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                Spacer(modifier = Modifier.height(6.dp))
                if (!isLoggedIn) {
                    if (loginInfo == null) {
                        Button(
                            onClick = { controller.beginLogin() },
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Background),
                        ) { Text("Sign in (device code)") }
                    } else {
                        loginInfo?.let { info ->
                            Column {
                                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text("User code: ${info.userCode}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, color = Accent)
                                    Spacer(modifier = Modifier.weight(1f))
                                    IconButton(onClick = {
                                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        clipboard.setPrimaryClip(ClipData.newPlainText("device_code", info.userCode))
                                    }) {
                                        Icon(Icons.Filled.ContentCopy, contentDescription = "Copy code")
                                    }
                                    IconButton(onClick = {
                                        safeStartActivity(
                                            context,
                                            Intent(Intent.ACTION_VIEW, android.net.Uri.parse(info.verificationUri)),
                                        )
                                    }) {
                                        Icon(Icons.Filled.OpenInBrowser, contentDescription = "Open browser")
                                    }
                                }
                                Text("Go to: ${info.verificationUri}", style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                                Spacer(modifier = Modifier.height(6.dp))
                                Button(
                                    onClick = { controller.completeLogin(info.deviceCode) },
                                    colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Background),
                                ) { Text("I approved the code") }
                            }
                        }
                    }
                } else {
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "Signed in as ${tokens?.gamertag ?: "?"} (${tokens?.xuid ?: "?"})",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Accent,
                            modifier = Modifier.weight(1f),
                        )
                        Button(
                            onClick = { controller.signOut() },
                            colors = ButtonDefaults.buttonColors(containerColor = SurfaceVariant, contentColor = TextPrimary),
                        ) { Text("Sign out") }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Button(
                        onClick = { controller.ensureValidTokens() },
                        colors = ButtonDefaults.buttonColors(containerColor = SurfaceVariant, contentColor = TextPrimary),
                    ) { Text("Refresh tokens") }
                }
            }
        }

        // Local WebSocket Bridge.
        NexoCard(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text("Local WebSocket Bridge", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = wsBridge.enabled, onCheckedChange = { controller.toggleWsBridge(it) })
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Bridge enabled (ws://127.0.0.1:${wsBridge.port}/ws)", style = MaterialTheme.typography.bodyMedium, color = TextPrimary)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = wsPort,
                        onValueChange = { wsPort = it },
                        label = { Text("Port") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.width(120.dp),
                    )
                    Button(
                        onClick = { wsPort.toIntOrNull()?.let { controller.setWsPort(it) } },
                        enabled = wsPort.toIntOrNull() != null,
                        colors = ButtonDefaults.buttonColors(containerColor = SurfaceVariant, contentColor = TextPrimary),
                    ) { Text("Apply port") }
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "External agents send JSON actions to ws://127.0.0.1:${wsBridge.port}/ws",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                )
            }
        }

        // Notifications.
        NexoCard(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text("Notifications", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                Spacer(modifier = Modifier.height(6.dp))
                Button(
                    onClick = {
                        safeStartActivity(
                            context,
                            Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                putExtra("android.provider.extra.APP_PACKAGE", context.packageName)
                            },
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = SurfaceVariant, contentColor = TextPrimary),
                ) { Text("Open notification settings") }
            }
        }
    }
}
