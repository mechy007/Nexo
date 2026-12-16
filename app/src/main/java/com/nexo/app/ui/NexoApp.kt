package com.nexo.app.ui

import android.Manifest.permission
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Assignment
import androidx.compose.material.icons.filled.Gamepad
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import com.nexo.app.network.BotState
import com.nexo.app.runtime.NexoApplication

class NexoActivity : ComponentActivity() {

    /** Retained across configuration changes: one NexoController (and its
     *  coroutines/UI state) for the lifetime of the process, so rotation does
     *  not recreate it or leak SupervisorJob coroutines. Uses applicationContext
     *  so the Activity context is never leaked. */
    private val controller: NexoController by lazy {
        (applicationContext as NexoApplication).controller
    }

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            // Denial is respected: never auto-open Settings. The UI offers a
            // "Request notification permission" button the user can tap later.
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            if (!ContextCompatCheck.selfPermissionGranted(this)) {
                notificationPermissionLauncher.launch(permission.POST_NOTIFICATIONS)
            }
        }
        setContent {
            NexoTheme {
                NexoApp(controller, onRequestNotifications = {
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                        notificationPermissionLauncher.launch(permission.POST_NOTIFICATIONS)
                    }
                })
            }
        }
    }
}

/** Simple permission check helper. */
private object ContextCompatCheck {
    fun selfPermissionGranted(activity: android.app.Activity): Boolean {
        return PackageManager.PERMISSION_GRANTED ==
            activity.checkSelfPermission(permission.POST_NOTIFICATIONS)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NexoApp(
    controller: NexoController,
    onRequestNotifications: () -> Unit,
) {
    var selectedTab by remember { mutableStateOf(0) }
    val sessions by controller.sessionsState.collectAsState()
    val hasActiveSession = sessions.any { it.state == BotState.Connected }

    val navColors = NavigationBarItemDefaults.colors(
        selectedIconColor = NexoColors.Background,
        selectedTextColor = NexoColors.Accent,
        indicatorColor = NexoColors.Accent,
        unselectedIconColor = NexoColors.TextSecondary,
        unselectedTextColor = NexoColors.TextSecondary,
    )

    Scaffold(
        containerColor = NexoColors.Background,
        topBar = {
            TopAppBar(
                title = {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = "Nexo",
                            style = MaterialTheme.typography.titleLarge,
                            color = NexoColors.TextPrimary,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = "BEDROCK COMPANION · ANDROID",
                            style = MaterialTheme.typography.labelSmall,
                            color = NexoColors.TextSecondary,
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = NexoColors.Background,
                ),
                actions = {
                    if (hasActiveSession) {
                        IconButton(onClick = { controller.emergencyStopAll() }) {
                            Icon(
                                imageVector = Icons.Filled.Stop,
                                contentDescription = "Emergency stop all bots",
                                tint = NexoColors.Danger,
                            )
                        }
                    }
                },
            )
        },
        bottomBar = {
            NavigationBar(
                modifier = Modifier.fillMaxWidth(),
                containerColor = NexoColors.Surface,
            ) {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Filled.SmartToy, contentDescription = "Home") },
                    label = { Text("Home", maxLines = 1) },
                    colors = navColors,
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Icon(Icons.Filled.Gamepad, contentDescription = "Manual") },
                    label = { Text("Manual", maxLines = 1) },
                    colors = navColors,
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = { Icon(Icons.Filled.People, contentDescription = "Friends") },
                    label = { Text("Friends", maxLines = 1) },
                    colors = navColors,
                )
                NavigationBarItem(
                    selected = selectedTab == 3,
                    onClick = { selectedTab = 3 },
                    icon = { Icon(Icons.Filled.Assignment, contentDescription = "Skills") },
                    label = { Text("Skills", maxLines = 1) },
                    colors = navColors,
                )
                NavigationBarItem(
                    selected = selectedTab == 4,
                    onClick = { selectedTab = 4 },
                    icon = { Icon(Icons.Filled.History, contentDescription = "Activity") },
                    label = { Text("Activity", maxLines = 1) },
                    colors = navColors,
                )
                NavigationBarItem(
                    selected = selectedTab == 5,
                    onClick = { selectedTab = 5 },
                    icon = { Icon(Icons.Filled.Settings, contentDescription = "Settings") },
                    label = { Text("Settings", maxLines = 1) },
                    colors = navColors,
                )
            }
        },
        content = { padding ->
            Column(modifier = Modifier.fillMaxSize().padding(padding)) {
                when (selectedTab) {
                    0 -> BotsScreen(controller = controller)
                    1 -> ManualControlScreen(controller = controller)
                    2 -> FriendsAndDeployScreen(controller = controller, onRequestNotifications = onRequestNotifications)
                    3 -> SkillsScreen(controller = controller)
                    4 -> ActivityScreen(controller = controller)
                    5 -> SettingsScreen(controller = controller)
                }
            }
        },
    )
}
