package com.nexo.app.ui

import android.Manifest.permission
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Divider
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddToHomeScreen
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.Terminal
import com.nexo.app.R

class NexoActivity : ComponentActivity() {

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (!granted) {
                startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                        putExtra("android.provider.extra.APP_PACKAGE", packageName)
                    }
                )
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val controller = NexoController(applicationContext)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompatCheck.selfPermissionGranted(this)) {
                // already granted
            } else {
                notificationPermissionLauncher.launch(permission.POST_NOTIFICATIONS)
            }
        }
        setContent {
            NexoTheme {
                NexoApp(controller, onRequestNotifications = {
                    notificationPermissionLauncher.launch(permission.POST_NOTIFICATIONS)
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

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(text = "Nexo") },
                colors = TopAppBarDefaults.topAppBarColors(),
            )
        },
        bottomBar = {
            TabRow(
                selectedTabIndex = selectedTab,
                containerColor = MaterialTheme.colorScheme.surface,
            ) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = { Text("Bots") },
                    icon = { Icon(imageVector = Icons.Filled.SmartToy, contentDescription = null) },
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    text = { Text("Deploy") },
                    icon = { Icon(imageVector = Icons.Filled.AddToHomeScreen, contentDescription = null) },
                )
                Tab(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    text = { Text("Console") },
                    icon = { Icon(imageVector = Icons.Filled.Terminal, contentDescription = null) },
                )
                Tab(
                    selected = selectedTab == 3,
                    onClick = { selectedTab = 3 },
                    text = { Text("Settings") },
                    icon = { Icon(imageVector = Icons.Filled.Settings, contentDescription = null) },
                )
            }
        },
        content = { padding ->
            Column(modifier = Modifier.fillMaxSize().padding(padding)) {
                when (selectedTab) {
                    0 -> BotsScreen(controller = controller)
                    1 -> DeployScreen(controller = controller, onRequestNotifications = onRequestNotifications)
                    2 -> ConsoleScreen(controller = controller)
                    3 -> SettingsScreen(controller = controller)
                }
            }
        },
    )
}
