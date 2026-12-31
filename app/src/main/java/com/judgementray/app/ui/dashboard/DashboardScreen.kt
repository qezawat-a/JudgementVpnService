package com.judgementray.app.ui.dashboard

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.judgementray.app.core.model.formatBytes
import com.judgementray.app.ui.MainViewModel
import com.judgementray.app.vpn.VpnState
import kotlinx.coroutines.delay

@Composable
fun DashboardScreen(viewModel: MainViewModel, modifier: Modifier = Modifier) {
    val profile by viewModel.selectedProfile.collectAsState()
    val connected by VpnState.connected.collectAsState()
    val stats by VpnState.stats.collectAsState()
    val patterniha by viewModel.patternihaMask.collectAsState()
    val perApp by viewModel.perAppProxy.collectAsState()
    val context = LocalContext.current

    val vpnError by VpnState.error.collectAsState()
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) viewModel.connectSmart()
    }

    // Live speed history (1 sample/s feed from the service via VpnState).
    val history = remember { mutableStateListOf<Pair<Long, Long>>() }
    LaunchedEffect(stats) {
        if (connected) {
            history.add(stats.uploadBps to stats.downloadBps)
            while (history.size > 60) history.removeAt(0)
        } else history.clear()
    }

    Column(
        modifier = modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("Judgement Ray", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Text(
            if (connected) "Connected" else "Disconnected",
            color = if (connected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.titleMedium,
        )

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Current profile", style = MaterialTheme.typography.labelLarge)
                Text(
                    profile?.let { "${it.name}  •  ${it.effectiveAddress}:${it.port}" } ?: "None — import one in Profiles",
                    style = MaterialTheme.typography.bodyLarge,
                )
                profile?.latencyMs?.let { Text("Ping: $it ms") }
                Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    Text("↑ ${stats.uploadBps.formatBytes()}/s")
                    Text("↓ ${stats.downloadBps.formatBytes()}/s")
                }
            }
        }

        SpeedGraph(history = history)

        vpnError?.let {
            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        }

        Button(
            onClick = {
                if (connected) viewModel.disconnect()
                else {
                    val prepare = viewModel.vpnPrepareIntent()
                    if (prepare == null) viewModel.connectSmart() else permissionLauncher.launch(prepare)
                }
            },
            modifier = Modifier.fillMaxWidth().height(56.dp),
            colors = if (connected) ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
            else ButtonDefaults.buttonColors(),
        ) {
            Text(if (connected) "Disconnect" else "Smart Connect", style = MaterialTheme.typography.titleMedium)
        }
        if (!connected) {
            Text(
                "Smart Connect probes all your servers and connects to the fastest reachable one.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        HorizontalDivider()
        SwitchRow("Patterniha Mask (TLS Fragment, Xray engine)", patterniha) { viewModel.setPatterniha(it) }
        SwitchRow("Per-app proxy (bypass list)", perApp) { viewModel.setPerAppProxy(it) }
        Text(
            "Per-app bypass packages and DNS servers are configured in Settings (Phase 4). " +
                "Patterniha applies to the Xray engine; sing-box has no fragment outbound.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        // Referenced to keep the Context import meaningful for future intents.
        LaunchedEffect(Unit) { delay(1); context.packageName }
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun SpeedGraph(history: List<Pair<Long, Long>>) {
    Card(Modifier.fillMaxWidth().height(160.dp)) {
        Column(Modifier.padding(12.dp)) {
            Text("Live traffic (B/s)", style = MaterialTheme.typography.labelLarge)
            val upColor = MaterialTheme.colorScheme.primary
            val downColor = MaterialTheme.colorScheme.secondary
            Canvas(Modifier.fillMaxSize().padding(top = 8.dp)) {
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
}
