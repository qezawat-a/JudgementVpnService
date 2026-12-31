package com.judgementray.app.ui.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import com.judgementray.app.core.model.PerAppMode

/** Searchable installed-app picker for per-app split tunneling. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppPickerScreen(viewModel: SettingsViewModel, onBack: () -> Unit) {
    val apps by viewModel.apps.collectAsState()
    val engine by viewModel.engine.collectAsState()
    var query by remember { mutableStateOf("") }
    var showSystem by remember { mutableStateOf(false) }
    var selectedFirst by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) { viewModel.loadApps() }

    val selected = engine.perAppPackages
    val filtered = remember(apps, query, showSystem, selected, selectedFirst) {
        val q = query.trim().lowercase()
        (apps ?: emptyList())
            .filter { showSystem || !it.isSystem || it.packageName in selected }
            .filter { q.isEmpty() || it.label.lowercase().contains(q) || it.packageName.lowercase().contains(q) }
            .let { list -> if (selectedFirst) list.sortedByDescending { it.packageName in selected } else list }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Choose apps")
                        Text(
                            when (engine.perAppMode) {
                                PerAppMode.PROXY_SELECTED -> "Only checked apps use the VPN"
                                PerAppMode.BYPASS_SELECTED -> "Checked apps bypass the VPN"
                                PerAppMode.OFF -> "Split tunneling is off"
                            } + " · ${selected.size} selected",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            OutlinedTextField(
                value = query, onValueChange = { query = it },
                leadingIcon = { Icon(Icons.Filled.Search, null) },
                placeholder = { Text("Search apps") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            )
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilterChip(selected = showSystem, onClick = { showSystem = !showSystem }, label = { Text("System apps") })
                FilterChip(selected = selectedFirst, onClick = { selectedFirst = !selectedFirst }, label = { Text("Selected first") })
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { viewModel.setPackages(emptySet()) }, enabled = selected.isNotEmpty()) { Text("Clear") }
            }
            if (apps == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            } else {
                LazyColumn(Modifier.fillMaxSize()) {
                    items(filtered, key = { it.packageName }) { app ->
                        val checked = app.packageName in selected
                        ListItem(
                            modifier = Modifier.clickable { viewModel.togglePackage(app.packageName, !checked) },
                            leadingContent = {
                                val bmp = remember(app.packageName) {
                                    runCatching { app.icon?.toBitmap(96, 96)?.asImageBitmap() }.getOrNull()
                                }
                                if (bmp != null) Image(bmp, null, Modifier.size(40.dp))
                                else Box(Modifier.size(40.dp))
                            },
                            headlineContent = { Text(app.label) },
                            supportingContent = {
                                Text(app.packageName + if (app.isSystem) " · system" else "", style = MaterialTheme.typography.bodySmall)
                            },
                            trailingContent = {
                                Checkbox(checked = checked, onCheckedChange = { viewModel.togglePackage(app.packageName, it) })
                            },
                        )
                    }
                }
            }
        }
    }
}
