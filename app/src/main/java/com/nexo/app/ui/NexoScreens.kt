package com.nexo.app.ui

import android.content.ClipboardManager
import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Divider
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.Stop
import com.nexo.app.ai.AiBrainConfig
import com.nexo.app.ai.AiBrainProvider
import com.nexo.app.model.FriendSession
import com.nexo.app.model.RealmsWorld
import com.nexo.app.model.XboxLoginInfo
import com.nexo.app.model.XboxTokens
import com.nexo.app.network.BotSession
import com.nexo.app.network.BotState

@Composable
fun BotsScreen(controller: NexoController) {
    val sessions by controller.sessionsState.collectAsState()
    val isLoggedIn by controller.isLoggedIn.collectAsState()

    Column(modifier = Modifier.fillMaxSize()) {
        Text("Bots", style = MaterialTheme.typography.headlineMedium)
        Divider()
        if (!isLoggedIn) {
            Text("Sign in with Xbox Live to deploy bots.", style = MaterialTheme.typography.bodyMedium)
        }
        if (sessions.isEmpty()) {
            Text("No active bots. Go to Deploy to connect a bot to a server or friend world.",
                style = MaterialTheme.typography.bodyMedium)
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
    val state by controller.worldState.flowFor(session.id).collectAsState()
    val isConnected = session.state == BotState.Connected
    val coords = "${state.position.x.toInt()}, ${state.position.y.toInt()}, ${state.position.z.toInt()}"

    Card(
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = if (isConnected) 4.dp else 1.dp),
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row {
                    Text("${session.target}", style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold, overflow = TextOverflow.Ellipsis)
                    Text("  •  ${session.type.name}", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text("Status: ${session.state.name}  ${if (isConnected) "●" else "○"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isConnected) Color(0xFF00C853.toInt()) else MaterialTheme.colorScheme.onSurfaceVariant)
                Text("Entity: ${state.entityId}  |  $coords  |  HP ${state.health.toInt()}/${state.hunger.toInt()}",
                    style = MaterialTheme.typography.bodySmall, overflow = TextOverflow.Ellipsis)
                Text("Dim: ${state.dimension}  |  Mode: ${state.gameMode}  |  Nearby: ${state.nearbyEntities.size}",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row {
                if (isConnected) {
                    IconButton(onClick = { controller.stopBot(session.id) }) {
                        Icon(Icons.Filled.Stop, null, tint = MaterialTheme.colorScheme.error)
                    }
                }
                IconButton(onClick = { controller.refreshSessions() }) {
                    Icon(Icons.Filled.Refresh, null)
                }
                IconButton(onClick = { controller.selectedBotIdState.value = session.id }) {
                    Icon(Icons.Filled.Info, null)
                }
            }
        }
    }
}

@Composable
fun DeployScreen(
    controller: NexoController,
    onRequestNotifications: () -> Unit,
) {
    val isLoggedIn by controller.isLoggedIn.collectAsState()
    val tokens by controller.tokensState.collectAsState()
    val lanServers by controller.lanServersState.collectAsState()
    val isScanning by controller.isLanScanningState.collectAsState()
    val friends by controller.friendSessionsState.collectAsState()
    val realms by controller.realmsWorldsState.collectAsState()

    var host by rememberSaveable { mutableStateOf("") }
    var port by rememberSaveable { mutableStateOf("19132") }
    var botName by rememberSaveable { mutableStateOf("NexoBot") }

    Column(modifier = Modifier.fillMaxSize()) {
        Text("Deploy", style = MaterialTheme.typography.headlineMedium)
        Divider()

        Card(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text("Dedicated Server (RakNet)", style = MaterialTheme.typography.titleMedium)
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = host, onValueChange = { host = it },
                        label = { Text("Host") }, placeholder = { Text("192.168.1.42") },
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = port, onValueChange = { port = it },
                        label = { Text("Port") },
                        keyboardOptions = KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number),
                        modifier = Modifier.width(100.dp),
                    )
                    Button(
                        onClick = {
                            if (host.isNotBlank() && port.toIntOrNull() != null) {
                                controller.startRakNetBot(botName, host, port.toInt())
                            }
                        },
                        enabled = host.isNotBlank() && port.toIntOrNull() != null && isLoggedIn,
                    ) {
                        Text("Connect")
                    }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("LAN Discovery", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.weight(1f))
                    if (isScanning) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp))
                    }
                    Button(onClick = { controller.startLanScan() }, enabled = !isScanning) {
                        Text("Scan")
                    }
                }
                if (lanServers.isEmpty() && !isScanning) {
                    Text("No LAN servers found.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    LazyColumn(modifier = Modifier.fillMaxHeight()) {
                        items(lanServers, key = { it.address }) { server ->
                            ListItem(
                                modifier = Modifier.clickable { controller.startRakNetBot(botName, server.address, server.port) },
                                headlineContent = { Text("${server.address}:${server.port}") },
                                supportingContent = { Text("${server.motd} · ${server.playerCount}/${server.maxPlayers} · v${server.version}") },
                            )
                        }
                    }
                }
            }
        }

        if (isLoggedIn) {
            Card(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("Xbox Live Friends (NetherNet)", style = MaterialTheme.typography.titleMedium)
                        Spacer(modifier = Modifier.weight(1f))
                        Button(onClick = { controller.loadFriends() }) { Text("Refresh") }
                    }
                    if (friends.isEmpty()) {
                        Text("No friends found.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        LazyColumn(modifier = Modifier.fillMaxHeight()) {
                            items(friends, key = { it.xuid }) { friend ->
                                ListItem(
                                    modifier = Modifier.clickable { controller.startNetherNetBot(botName, friend) },
                                    headlineContent = { Text(friend.gamertag) },
                                    supportingContent = { Text("${friend.deviceType} · ${friend.titleId}") },
                                )
                            }
                        }
                    }
                }
            }
        }

        if (isLoggedIn) {
            Card(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("Minecraft Realms", style = MaterialTheme.typography.titleMedium)
                        Spacer(modifier = Modifier.weight(1f))
                        Button(onClick = { controller.loadRealms() }) { Text("Refresh") }
                    }
                    if (realms.isEmpty()) {
                        Text("No Realms worlds.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        LazyColumn(modifier = Modifier.fillMaxHeight()) {
                            items(realms, key = { it.worldId.toString() }) { world ->
                                ListItem(
                                    modifier = Modifier.clickable { if (world.joinEnabled) controller.startRealmsBot(botName, world) },
                                    headlineContent = { Text(world.name) },
                                    supportingContent = { Text("Owner: ${world.owner} · ${world.state}") },
                                    enabled = world.joinEnabled,
                                )
                            }
                        }
                    }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text("Bot Configuration", style = MaterialTheme.typography.titleMedium)
                OutlinedTextField(
                    value = botName, onValueChange = { botName = it },
                    label = { Text("Bot name") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text("Auth: ${if (tokens != null) "Xbox Live (${tokens?.gamertag ?: "?"})" else "Offline account"}",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        if (tokens == null) {
            Button(onClick = onRequestNotifications, modifier = Modifier.fillMaxWidth()) {
                Text("Sign in with Xbox Live")
            }
        }
    }
}

@Composable
fun ConsoleScreen(controller: NexoController) {
    val sessions by controller.sessionsState.collectAsState()
    val selectedBotId by controller.selectedBotIdState.collectAsState()

    var chatText by remember { mutableStateOf("") }
    var selectedSession by remember { mutableStateOf<BotSession?>(null) }

    LaunchedEffect(sessions) {
        if (selectedSession == null && sessions.isNotEmpty()) {
            selectedSession = sessions.first()
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Text("Console", style = MaterialTheme.typography.headlineMedium)
        Divider()

        Row(modifier = Modifier.fillMaxWidth()) {
            Text("Bot", style = MaterialTheme.typography.labelLarge)
            DropdownMenu(
                expanded = true,
                onDismissRequest = {},
                modifier = Modifier.weight(1f),
            ) {
                sessions.forEach { session ->
                    DropdownMenuItem(
                        text = { Text("${session.target} (${session.state.name})") },
                        onClick = { selectedSession = session },
                    )
                }
            }
        }

        selectedSession?.let { session ->
            val state by controller.worldState.flowFor(session.id).collectAsState()

            Card(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                Row(modifier = Modifier.padding(12.dp)) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("${session.target}", style = MaterialTheme.typography.titleMedium)
                        Text("Entity ${state.entityId} · ${state.position.x.toInt()},${state.position.y.toInt()},${state.position.z.toInt()}",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    Row {
                        Button(onClick = { controller.stopBot(session.id) }) { Text("Stop") }
                        Button(onClick = { controller.selectedBotIdState.value = session.id }) {
                            Text("Open AI config")
                        }
                    }
                }
            }

            Column(modifier = Modifier.weight(1f).fillMaxSize()) {
                Text("Chat & AI Feed", style = MaterialTheme.typography.titleMedium)
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    items(state.chatLog, key = { it.timestampMs }) { entry ->
                        ListItem(
                            headlineContent = { Text(entry.source) },
                            supportingContent = { Text(entry.message, maxLines = 2) },
                        )
                    }
                    items(state.decisionLog, key = { it.timestampMs }) { entry ->
                        ListItem(
                            headlineContent = { Text("AI: ${entry.action}") },
                            supportingContent = { Text(entry.observation, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) },
                        )
                    }
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = chatText, onValueChange = { chatText = it },
                    label = { Text("Say / command") },
                    modifier = Modifier.weight(1f),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                )
                IconButton(onClick = {
                    if (chatText.isNotBlank()) {
                        controller.launch {
                            controller.brainRunner.executeExternal(session.id,
                                """{"botId":"${session.id}","action":"say","text":"${chatText}"}""")
                        }
                        chatText = ""
                    }
                }) {
                    Icon(Icons.Filled.Send, null)
                }
            }

            Row(modifier = Modifier.fillMaxWidth()) {
                QuickChip(label = "Follow", onClick = {
                    val target = state.nearbyEntities.values.firstOrNull { it.type == "player" }
                    if (target != null) {
                        controller.launch {
                            controller.brainRunner.executeExternal(session.id,
                                """{"botId":"${session.id}","action":"follow","name":"${target.entityId}"}""")
                        }
                    }
                })
                QuickChip(label = "Stop", onClick = { controller.stopBot(session.id) })
                QuickChip(label = "Wave", onClick = {
                    controller.launch {
                        controller.brainRunner.executeExternal(session.id,
                            """{"botId":"${session.id}","action":"say","text":"*waves*"}""")
                    }
                })
            }
        }
    }
}

@Composable
private fun QuickChip(label: String, onClick: () -> Unit) {
    Button(onClick = onClick, colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Text(label)
    }
}

@Composable
fun SettingsScreen(controller: NexoController) {
    val isLoggedIn by controller.isLoggedIn.collectAsState()
    val tokens by controller.tokensState.collectAsState()
    val loginInfo by controller.loginInfoState.collectAsState()
    val aiConfig by controller.aiConfigState.collectAsState()
    val wsBridge by controller.wsBridgeState.collectAsState()

    var provider by remember { mutableStateOf(aiConfig.provider) }
    var baseUrl by remember { mutableStateOf(aiConfig.baseUrl) }
    var model by remember { mutableStateOf(aiConfig.model) }
    var apiKey by remember { mutableStateOf(aiConfig.apiKey) }
    var systemPrompt by remember { mutableStateOf(aiConfig.systemPrompt) }
    var decisionInterval by remember { mutableStateOf(aiConfig.decisionIntervalMs.toString()) }
    var autoReply by remember { mutableStateOf(aiConfig.autoReplyChat) }
    var wsPort by remember { mutableStateOf(wsBridge.port.toString()) }

    Column(modifier = Modifier.fillMaxSize()) {
        Text("Settings", style = MaterialTheme.typography.headlineMedium)
        Divider()

        Card(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text("Microsoft / Xbox Live", style = MaterialTheme.typography.titleMedium)
                if (!isLoggedIn) {
                    loginInfo?.let { info ->
                        Column {
                            Row(modifier = Modifier.fillMaxWidth()) {
                                Text("User code: ${info.userCode}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                                Spacer(modifier = Modifier.weight(1f))
                                IconButton(onClick = {
                                    val clipboard = LocalContext.current.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    clipboard.setPrimaryClip(ClipData.newPlainText("device_code", info.userCode))
                                }) {
                                    Icon(Icons.Filled.ContentCopy, null, contentDescription = "Copy code")
                                }
                                IconButton(onClick = {
                                    val intent = Intent(Intent.ACTION_VIEW).apply {
                                        data = android.net.Uri.parse(info.verificationUri)
                                    }
                                    LocalContext.current.startActivity(intent)
                                }) {
                                    Icon(Icons.Filled.OpenInBrowser, null, contentDescription = "Open browser")
                                }
                            }
                            Text("Go to: ${info.verificationUri}", style = MaterialTheme.typography.bodySmall)
                            Button(onClick = { controller.completeLogin(info.deviceCode) }) { Text("I approved the code") }
                        }
                    }
                    if (loginInfo == null) {
                        Button(onClick = { controller.beginLogin() }, modifier = Modifier.fillMaxWidth()) {
                            Text("Sign in (device code)")
                        }
                    }
                } else {
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("Signed in as ${tokens?.gamertag ?: "?"} (${tokens?.xuid ?: "?"})",
                            style = MaterialTheme.typography.bodyMedium)
                        Spacer(modifier = Modifier.weight(1f))
                        Button(onClick = { controller.signOut() }) { Text("Sign out") }
                    }
                    Button(onClick = { controller.ensureValidTokens() }) { Text("Refresh tokens") }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text("AI Brain (LLM)", style = MaterialTheme.typography.titleMedium)
                Row(modifier = Modifier.fillMaxWidth()) {
                    Text("Provider", style = MaterialTheme.typography.labelLarge, modifier = Modifier.width(120.dp))
                    DropdownMenu(
                        expanded = true,
                        onDismissRequest = {},
                    ) {
                        AiBrainProvider.values().forEach { p ->
                            DropdownMenuItem(
                                text = { Text(p.name) },
                                selected = provider == p,
                                onClick = { provider = p },
                            )
                        }
                    }
                    androidx.compose.foundation.layout.Box(modifier = Modifier.weight(1f)) {
                        OutlinedTextField(
                            value = provider.name, onValueChange = {},
                            label = { Text(provider.name) },
                            readOnly = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                OutlinedTextField(value = baseUrl, onValueChange = { baseUrl = it }, label = { Text("Base URL") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = model, onValueChange = { model = it }, label = { Text("Model") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = apiKey, onValueChange = { apiKey = it }, label = { Text("API key") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = systemPrompt, onValueChange = { systemPrompt = it }, label = { Text("System prompt") }, modifier = Modifier.fillMaxWidth())
                Row(modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(value = decisionInterval, onValueChange = { decisionInterval = it }, label = { Text("Decision interval (ms)") }, modifier = Modifier.weight(1f))
                    Checkbox(checked = autoReply, onCheckedChange = { autoReply = it })
                    Text("Auto-reply chat", style = MaterialTheme.typography.bodyMedium)
                }
                Button(onClick = {
                    val interval = decisionInterval.toIntOrNull() ?: 5000
                    val config = AiBrainConfig(provider = provider, baseUrl = baseUrl, apiKey = apiKey, model = model, systemPrompt = systemPrompt, decisionIntervalMs = interval, autoReplyChat = autoReply)
                    controller.selectedBotIdState.value?.let { botId ->
                        controller.launch {
                            controller.saveAiConfig(botId, config)
                        }
                    }
                }, modifier = Modifier.fillMaxWidth()) { Text("Save AI config") }
            }
        }

        Card(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text("Local WebSocket Bridge", style = MaterialTheme.typography.titleMedium)
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = wsBridge.enabled, onCheckedChange = { controller.toggleWsBridge(it) })
                    Text("Bridge enabled (ws://127.0.0.1:${wsBridge.port}/ws)", style = MaterialTheme.typography.bodyMedium)
                }
                OutlinedTextField(value = wsPort, onValueChange = { wsPort = it }, label = { Text("Port") },
                    keyboardOptions = KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number),
                    modifier = Modifier.width(120.dp))
                Button(onClick = { wsPort.toIntOrNull()?.let { controller.setWsPort(it) } }, enabled = wsPort.toIntOrNull() != null) {
                    Text("Apply port")
                }
                Text("External agents send JSON actions to ws://127.0.0.1:${wsBridge.port}/ws",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
