package com.judgementray.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.judgementray.app.MainActivity
import com.judgementray.app.ui.converter.ConverterScreen
import com.judgementray.app.ui.converter.ConverterViewModel
import com.judgementray.app.ui.dashboard.DashboardScreen
import com.judgementray.app.ui.logs.LogsScreen
import com.judgementray.app.ui.profiles.ProfileListScreen
import com.judgementray.app.ui.settings.AppPickerScreen
import com.judgementray.app.ui.settings.BackupDialog
import com.judgementray.app.ui.settings.BackupViewModel
import com.judgementray.app.ui.settings.SettingsScreen
import com.judgementray.app.ui.settings.SettingsViewModel
import com.judgementray.app.vpn.ConnectionPhase
import com.judgementray.app.vpn.VpnState
import kotlinx.coroutines.flow.MutableStateFlow

private data class Dest(val route: String, val label: String, val icon: ImageVector)

@Composable
fun JudgementRayRoot(pendingAction: MutableStateFlow<String?> = MutableStateFlow(null)) {
    val nav = rememberNavController()
    val mainVm: MainViewModel = hiltViewModel()
    val backStack by nav.currentBackStackEntryAsState()
    val current = backStack?.destination
    val message by mainVm.message.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    val action by pendingAction.collectAsState()

    LaunchedEffect(message) {
        message?.let {
            snackbar.showSnackbar(it)
            mainVm.consumeMessage()
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) mainVm.connect()
    }
    // Launcher shortcut / tile / share-sheet actions.
    LaunchedEffect(action) {
        val a = action ?: return@LaunchedEffect
        pendingAction.value = null
        when {
            a == MainActivity.ACTION_TOGGLE || a == MainActivity.ACTION_CONNECT -> {
                if (VpnState.phase.value != ConnectionPhase.DISCONNECTED && a == MainActivity.ACTION_TOGGLE) mainVm.disconnect()
                else if (VpnState.phase.value == ConnectionPhase.DISCONNECTED) {
                    val prepare = mainVm.vpnPrepareIntent()
                    if (prepare == null) mainVm.connect() else permissionLauncher.launch(prepare)
                }
            }
            a.startsWith("import:") -> mainVm.addFromText(a.removePrefix("import:"))
        }
    }

    val destinations = listOf(
        Dest("home", "Home", Icons.Filled.Home),
        Dest("servers", "Servers", Icons.AutoMirrored.Filled.List),
        Dest("settings", "Settings", Icons.Filled.Settings),
        Dest("tools", "Tools", Icons.Filled.Build),
    )
    val showBar = destinations.any { d -> current?.hierarchy?.any { it.route == d.route } == true }
    var showBackup by remember { mutableStateOf(false) }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            if (showBar) NavigationBar {
                destinations.forEach { d ->
                    val selected = current?.hierarchy?.any { it.route == d.route } == true
                    NavigationBarItem(
                        selected = selected,
                        onClick = {
                            nav.navigate(d.route) {
                                popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                        icon = { Icon(d.icon, contentDescription = d.label) },
                        label = { Text(d.label) },
                    )
                }
            }
        },
    ) { padding ->
        NavHost(nav, startDestination = "home", Modifier.padding(padding)) {
            composable("home") { DashboardScreen(mainVm) }
            composable("servers") { ProfileListScreen(mainVm) }
            composable("settings") {
                SettingsScreen(
                    hiltViewModel<SettingsViewModel>(),
                    onOpenAppPicker = { nav.navigate("apps") },
                    onOpenLogs = { nav.navigate("logs") },
                    onOpenBackup = { showBackup = true },
                )
            }
            composable("tools") { ConverterScreen(hiltViewModel<ConverterViewModel>()) }
            composable("apps") { AppPickerScreen(hiltViewModel<SettingsViewModel>(), onBack = { nav.popBackStack() }) }
            composable("logs") { LogsScreen(onBack = { nav.popBackStack() }) }
        }
    }
    if (showBackup) BackupDialog(hiltViewModel<BackupViewModel>(), onDismiss = { showBackup = false })
}
