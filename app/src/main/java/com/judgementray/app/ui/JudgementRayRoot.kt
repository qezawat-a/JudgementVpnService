package com.judgementray.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Dns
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
import com.judgementray.app.ui.editor.EditorScreen
import com.judgementray.app.ui.editor.EditorViewModel
import com.judgementray.app.ui.home.HomeScreen
import com.judgementray.app.ui.servers.ServersScreen
import androidx.navigation.NavType
import androidx.navigation.navArgument
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.ui.res.stringResource
import com.judgementray.app.R
import com.judgementray.app.ui.logs.LogsScreen
import com.judgementray.app.ui.settings.AppPickerScreen
import com.judgementray.app.ui.settings.BackupDialog
import com.judgementray.app.ui.settings.BackupViewModel
import com.judgementray.app.ui.settings.SettingsScreen
import com.judgementray.app.ui.settings.SettingsViewModel
import com.judgementray.app.vpn.ConnectionPhase
import com.judgementray.app.vpn.VpnState
import kotlinx.coroutines.flow.MutableStateFlow

private data class Dest(val route: String, val label: Int, val icon: ImageVector)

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
        Dest("home", R.string.nav_home, Icons.Filled.Home),
        Dest("servers", R.string.nav_servers, Icons.Filled.Dns),
        Dest("settings", R.string.nav_settings, Icons.Filled.Settings),
        Dest("tools", R.string.nav_tools, Icons.Filled.Build),
    )
    val showBar = destinations.any { d -> current?.hierarchy?.any { it.route == d.route } == true }
    var showBackup by remember { mutableStateOf(false) }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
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
                        icon = { Icon(d.icon, contentDescription = stringResource(d.label)) },
                        label = { Text(stringResource(d.label)) },
                    )
                }
            }
        },
    ) { padding ->
        NavHost(nav, startDestination = "home", Modifier.padding(padding)) {
            composable("home") {
                HomeScreen(mainVm, onOpenServers = {
                    nav.navigate("servers") {
                        popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                        launchSingleTop = true; restoreState = true
                    }
                })
            }
            composable("servers") {
                ServersScreen(mainVm, onEdit = { id, group ->
                    nav.navigate("editor?id=${id.orEmpty()}&group=${group.orEmpty()}")
                })
            }
            composable(
                "editor?id={id}&group={group}",
                arguments = listOf(
                    navArgument("id") { type = NavType.StringType; defaultValue = "" },
                    navArgument("group") { type = NavType.StringType; defaultValue = "" },
                ),
            ) { EditorScreen(hiltViewModel<EditorViewModel>(), onBack = { nav.popBackStack() }) }
            composable("settings") {
                SettingsScreen(
                    hiltViewModel<SettingsViewModel>(),
                    modifier = Modifier.statusBarsPadding(),
                    onOpenAppPicker = { nav.navigate("apps") },
                    onOpenLogs = { nav.navigate("logs") },
                    onOpenBackup = { showBackup = true },
                )
            }
            composable("tools") { ConverterScreen(hiltViewModel<ConverterViewModel>(), Modifier.statusBarsPadding()) }
            composable("apps") { AppPickerScreen(hiltViewModel<SettingsViewModel>(), onBack = { nav.popBackStack() }) }
            composable("logs") { LogsScreen(onBack = { nav.popBackStack() }) }
        }
    }
    if (showBackup) BackupDialog(hiltViewModel<BackupViewModel>(), onDismiss = { showBackup = false })
}
