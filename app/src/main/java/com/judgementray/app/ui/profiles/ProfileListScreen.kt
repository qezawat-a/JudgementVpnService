package com.judgementray.app.ui.profiles

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.judgementray.app.core.model.formatBytes
import com.judgementray.app.ui.MainViewModel

@Composable
fun ProfileListScreen(viewModel: MainViewModel, modifier: Modifier = Modifier) {
    val profiles by viewModel.profiles.collectAsState()
    val subscriptions by viewModel.subscriptions.collectAsState()
    val selectedId by viewModel.selectedProfileId.collectAsState()
    val testing by viewModel.testing.collectAsState()

    var showLinkDialog by remember { mutableStateOf(false) }
    var showSubDialog by remember { mutableStateOf(false) }

    Column(modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { showLinkDialog = true }) {
                Icon(Icons.Filled.Add, contentDescription = null); Spacer(Modifier.width(4.dp)); Text("Paste link")
            }
            Button(onClick = { showSubDialog = true }) {
                Icon(Icons.Filled.Add, contentDescription = null); Spacer(Modifier.width(4.dp)); Text("Subscription")
            }
        }
        val testKind by viewModel.testKind.collectAsState()
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { viewModel.testAll() }, enabled = !testing && profiles.isNotEmpty()) {
                Text(if (testKind == "tcp") "Pinging…" else "TCP ping")
            }
            OutlinedButton(onClick = { viewModel.realDelayAll() }, enabled = !testing && profiles.isNotEmpty()) {
                Text(if (testKind == "real") "Testing…" else "Real delay")
            }
            OutlinedButton(onClick = { viewModel.selectLowestLatency() }, enabled = !testing && profiles.isNotEmpty()) {
                Text("Fastest")
            }
        }

        subscriptions.forEach { sub ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(sub.name, style = MaterialTheme.typography.titleSmall)
                        IconButton(onClick = { viewModel.refreshSubscription(sub) }) {
                            Icon(Icons.Filled.Refresh, contentDescription = "Refresh subscription")
                        }
                    }
                    sub.userInfo?.let { info ->
                        Text("Used ${info.usedBytes.formatBytes()} / ${info.totalBytes.formatBytes()}  •  remaining ${info.remainingBytes.formatBytes()}")
                        LinearProgressIndicator(
                            progress = { info.usedFraction },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (info.expireEpochSec > 0) {
                            Text("Expires epoch ${info.expireEpochSec}")
                        }
                    }
                }
            }
        }

        if (profiles.isEmpty()) {
            Text("No profiles yet. Paste a vless://, trojan://, wg://, hy2:// link or add a subscription.")
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(profiles, key = { it.id }) { profile ->
                    ListItem(
                        modifier = Modifier.clickable { viewModel.selectProfile(profile) },
                        headlineContent = { Text(profile.name) },
                        supportingContent = {
                            Row {
                                Text("${profile.protocol.label} • ${profile.effectiveAddress}:${profile.port}")
                                profile.latencyMs?.let { ms ->
                                    Text(
                                        if (ms < 0) "  timeout" else "  $ms ms",
                                        color = com.judgementray.app.ui.theme.latencyColor(ms),
                                    )
                                }
                            }
                        },
                        trailingContent = {
                            Row {
                                if (profile.id == selectedId) Text("● ", color = MaterialTheme.colorScheme.primary)
                                IconButton(onClick = { viewModel.deleteProfile(profile) }) {
                                    Icon(Icons.Filled.Delete, contentDescription = "Delete ${profile.name}")
                                }
                            }
                        },
                    )
                    HorizontalDivider()
                }
            }
        }
    }

    if (showLinkDialog) {
        var text by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showLinkDialog = false },
            title = { Text("Import links") },
            text = {
                OutlinedTextField(
                    value = text, onValueChange = { text = it },
                    label = { Text("vless://… (one per line, base64 subscriptions work too)") },
                    minLines = 3,
                )
            },
            confirmButton = {
                TextButton(onClick = { viewModel.importLinks(text); showLinkDialog = false }) { Text("Import") }
            },
            dismissButton = { TextButton(onClick = { showLinkDialog = false }) { Text("Cancel") } },
        )
    }

    if (showSubDialog) {
        var name by remember { mutableStateOf("") }
        var url by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showSubDialog = false },
            title = { Text("Add subscription") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(name, { name = it }, label = { Text("Name") })
                    OutlinedTextField(url, { url = it }, label = { Text("https://… subscription URL") })
                }
            },
            confirmButton = {
                TextButton(onClick = { viewModel.importSubscription(name, url); showSubDialog = false }) { Text("Fetch") }
            },
            dismissButton = { TextButton(onClick = { showSubDialog = false }) { Text("Cancel") } },
        )
    }
}
