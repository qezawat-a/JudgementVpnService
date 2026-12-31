package com.judgementray.app.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.judgementray.app.ui.converter.ConverterScreen
import com.judgementray.app.ui.converter.ConverterViewModel
import com.judgementray.app.ui.dashboard.DashboardScreen
import com.judgementray.app.ui.profiles.ProfileListScreen

private data class Dest(val route: String, val label: String, val icon: ImageVector)

@Composable
fun JudgementRayRoot() {
    val nav = rememberNavController()
    val mainVm: MainViewModel = hiltViewModel()
    val backStack by nav.currentBackStackEntryAsState()
    val current = backStack?.destination
    val message by mainVm.message.collectAsState()
    val snackbar = remember { SnackbarHostState() }

    LaunchedEffect(message) {
        message?.let {
            snackbar.showSnackbar(it)
            mainVm.consumeMessage()
        }
    }

    val destinations = listOf(
        Dest("dashboard", "Dashboard", Icons.Filled.Home),
        Dest("profiles", "Profiles", Icons.Filled.List),
        Dest("converter", "Converter", Icons.Filled.SwapHoriz),
    )

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            NavigationBar {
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
        NavHost(nav, startDestination = "dashboard", Modifier.padding(padding)) {
            composable("dashboard") { DashboardScreen(mainVm) }
            composable("profiles") { ProfileListScreen(mainVm) }
            composable("converter") { ConverterScreen(hiltViewModel<ConverterViewModel>()) }
        }
    }
}
