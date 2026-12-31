package com.judgementray.app.ui.dashboard

import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.judgementray.app.core.model.formatBytes
import com.judgementray.app.ui.MainViewModel
import com.judgementray.app.vpn.ConnectionPhase
import com.judgementray.app.vpn.VpnState

/**
 * Home: the whole point of the app on one screen.
 * Add a subscription/config (paste) -> one Connect button -> smart mode picks
 * the fastest server and fails over by itself.
 */
@Composable
fun DashboardScreen(viewModel: MainViewModel, modifier: Modifier = Modifier) {
    val profiles by viewModel.profiles.collectAsState()
    val subscriptions by viewModel.subscriptions.collectAsState()
    val selected by viewModel.selectedProfile.collectAsState()
    val smart by viewModel.smartMode.collectAsState()
    val fragment by viewModel.tlsFragment.collectAsState()
    val phase by VpnState.phase.collectAsState()
    val stats by VpnState.stats.collectAsState()
    val node by VpnState.currentNode.collectAsState()
    val nodeDelay by VpnState.currentDelayMs.collectAsState()
    val error by VpnState.lastError.collectAsState()
    val context = LocalContext.current

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) viewModel.connect()
    }
    // Android 13+: the VPN notification (with Disconnect) needs this.
    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    val history = remember { mutableStateListOf<Pair<Long, Long>>() }
    LaunchedEffect(stats, phase) {
        if (phase == ConnectionPhase.CONNECTED) {
            history.add(stats.uploadBps to stats.downloadBps)
            while (history.size > 60) history.removeAt(0)
        } else history.clear()
    }

    var input by remember { mutableStateOf("") }

    Column(
        modifier = modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Judgement Ray", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)

        val statusText = when (phase) {
            ConnectionPhase.CONNECTED -> "Connected"
            ConnectionPhase.CONNECTING -> "Connecting…"
            ConnectionPhase.DISCONNECTED -> "Not connected"
        }
        Text(
            statusText,
            color = if (phase == ConnectionPhase.CONNECTED) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.titleMedium,
        )

        // Big connect button
        val connected = phase == ConnectionPhase.CONNECTED
        FilledIconButton(
            onClick = {
                if (phase != ConnectionPhase.DISCONNECTED) viewModel.disconnect()
                else {
                    if (android.os.Build.VERSION.SDK_INT >= 33 &&
                        context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
                        android.content.pm.PackageManager.PERMISSION_GRANTED
                    ) notifLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                    val prepare = viewModel.vpnPrepareIntent()
                    if (prepare == null) viewModel.connect() else permissionLauncher.launch(prepare)
                }
            },
            enabled = profiles.isNotEmpty() || phase != ConnectionPhase.DISCONNECTED,
            modifier = Modifier.size(150.dp),
            shape = CircleShape,
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = if (connected) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.surfaceVariant,
                contentColor = if (connected) MaterialTheme.colorScheme.onPrimary
                else MaterialTheme.colorScheme.onSurfaceVariant,
            ),
        ) {
            if (phase == ConnectionPhase.CONNECTING) CircularProgressIndicator(Modifier.size(56.dp))
            else Icon(Icons.Filled.PowerSettingsNew, contentDescription = statusText, Modifier.size(72.dp))
        }

        if (connected) {
            Text(
                node?.let { "via $it" + (nodeDelay?.let { d -> "  •  $d ms" } ?: "") } ?: "Choosing the fastest server…",
                style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                Text("↑ ${stats.uploadBps.formatBytes()}/s")
                Text("↓ ${stats.downloadBps.formatBytes()}/s")
            }
            SpeedGraph(history)
        }
        error?.let {
            Text("Couldn't connect: $it", color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
        }

        // Mode
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Smart connect", style = MaterialTheme.typography.titleSmall)
                        Text(
                            if (smart) "Uses the fastest of ${profiles.size} servers and switches automatically if it drops"
                            else "Fixed server: ${selected?.name ?: "none"} (pick one in Servers)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = smart, onCheckedChange = { viewModel.setSmartMode(it) })
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Anti-filter (TLS fragment)", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "Splits the TLS handshake so filtering can't read it. Keep on in Iran.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = fragment, onCheckedChange = { viewModel.setTlsFragment(it) })
                }
                if (phase != ConnectionPhase.DISCONNECTED) {
                    Text(
                        "Changes apply on the next connect.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // Add subscription / config
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Add subscription or config", style = MaterialTheme.typography.titleSmall)
                OutlinedTextField(
                    value = input, onValueChange = { input = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("https://sub… or vless:// vmess:// trojan:// ss:// hy2:// tuic:// wg://") },
                    minLines = 2, maxLines = 5,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        val clip = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                        if (clip.isNotBlank()) { viewModel.addFromText(clip); input = "" }
                    }) {
                        Icon(Icons.Filled.ContentPaste, contentDescription = null)
                        Spacer(Modifier.width(6.dp)); Text("From clipboard")
                    }
                    Button(onClick = { viewModel.addFromText(input); input = "" }, enabled = input.isNotBlank()) {
                        Text("Add")
                    }
                }
                Text(
                    "${subscriptions.size} subscription(s) • ${profiles.size} server(s)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun SpeedGraph(history: List<Pair<Long, Long>>) {
    Card(Modifier.fillMaxWidth().height(120.dp)) {
        val upColor = MaterialTheme.colorScheme.primary
        val downColor = MaterialTheme.colorScheme.secondary
        Canvas(Modifier.fillMaxSize().padding(12.dp)) {
            if (history.size < 2) return@Canvas
            val maxV = (history.maxOf { maxOf(it.first, it.second) }).toFloat().coerceAtLeast(1f)
            fun path(get: (Pair<Long, Long>) -> Long): Path {
                val p = Path()
                history.forEachIndexed { i, sample ->
                    val x = size.width * i / (history.lastIndex).toFloat()
                    val y = size.height - (get(sample).toFloat() / maxV) * size.height
                    if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
                }
                return p
            }
            drawPath(path { it.second }, downColor, style = Stroke(width = 3f, cap = StrokeCap.Round))
            drawPath(path { it.first }, upColor, style = Stroke(width = 3f, cap = StrokeCap.Round))
        }
    }
}
