package com.judgementray.app.ui.home

import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.ripple
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.judgementray.app.R
import com.judgementray.app.core.model.*
import com.judgementray.app.ui.MainViewModel
import com.judgementray.app.ui.qr.rememberQrScanner
import com.judgementray.app.ui.theme.LocalRayColors
import com.judgementray.app.ui.theme.latencyColor
import com.judgementray.app.vpn.ConnectionPhase
import com.judgementray.app.vpn.VpnState
import kotlinx.coroutines.delay
import androidx.compose.ui.res.stringResource

/**
 * Home: status hero with the animated connect button, live speed, the server
 * in use and quick toggles. One tap connects (Smart connect = fastest server
 * + automatic failover by the core).
 */
@Composable
fun HomeScreen(
    viewModel: MainViewModel,
    onOpenServers: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val profiles by viewModel.profiles.collectAsState()
    val selected by viewModel.selectedProfile.collectAsState()
    val smart by viewModel.smartMode.collectAsState()
    val engine by viewModel.engine.collectAsState()
    val phase by VpnState.phase.collectAsState()
    val stats by VpnState.stats.collectAsState()
    val node by VpnState.currentNode.collectAsState()
    val nodeDelay by VpnState.currentDelayMs.collectAsState()
    val since by VpnState.connectedSince.collectAsState()
    val error by VpnState.lastError.collectAsState()
    val context = LocalContext.current
    val ray = LocalRayColors.current

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result -> if (result.resultCode == android.app.Activity.RESULT_OK) viewModel.connect() }
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val scanner = rememberQrScanner { text -> viewModel.addFromText(text) }

    val history = remember { mutableStateListOf<Pair<Long, Long>>() }
    LaunchedEffect(stats, phase) {
        if (phase == ConnectionPhase.CONNECTED) {
            history.add(stats.uploadBps to stats.downloadBps)
            while (history.size > 60) history.removeAt(0)
        } else history.clear()
    }

    fun toggle() {
        if (phase != ConnectionPhase.DISCONNECTED) { viewModel.disconnect(); return }
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) notifLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        val prepare = viewModel.vpnPrepareIntent()
        if (prepare == null) viewModel.connect() else permissionLauncher.launch(prepare)
    }

    Column(
        modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState()),
    ) {
        // ------------------------------------------------------------ hero
        Box(
            Modifier
                .fillMaxWidth()
                .background(ray.heroGradient)
                .statusBarsPadding()
                .padding(bottom = 20.dp),
        ) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Text(
                            "${profiles.size} " + stringResource(R.string.servers_count_suffix),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = { scanner() }) { Icon(Icons.Filled.QrCodeScanner, stringResource(R.string.scan_qr)) }
                    IconButton(onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        val clip = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                        viewModel.addFromText(clip)
                    }) { Icon(Icons.Filled.ContentPaste, stringResource(R.string.import_clipboard)) }
                }

                Spacer(Modifier.height(18.dp))
                ConnectButton(phase = phase, enabled = profiles.isNotEmpty() || phase != ConnectionPhase.DISCONNECTED, onClick = ::toggle)
                Spacer(Modifier.height(18.dp))

                val statusText = when (phase) {
                    ConnectionPhase.CONNECTED -> stringResource(R.string.status_connected)
                    ConnectionPhase.CONNECTING -> stringResource(R.string.status_connecting)
                    ConnectionPhase.DISCONNECTED -> if (profiles.isEmpty()) stringResource(R.string.status_no_servers) else stringResource(R.string.status_tap_to_connect)
                }
                AnimatedContent(targetState = statusText, label = "status") { t ->
                    Text(t, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                }
                if (phase == ConnectionPhase.CONNECTED && since > 0) {
                    ConnectionTimer(since)
                } else {
                    Text(
                        if (smart) stringResource(R.string.smart_subtitle) else (selected?.name ?: ""),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 32.dp),
                    )
                }
            }
        }

        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            error?.let {
                Surface(color = MaterialTheme.colorScheme.errorContainer, shape = RoundedCornerShape(16.dp)) {
                    Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.ErrorOutline, null, tint = MaterialTheme.colorScheme.onErrorContainer)
                        Spacer(Modifier.width(10.dp))
                        Text(it, color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        IconButton(onClick = { VpnState.consumeError() }) { Icon(Icons.Filled.Close, null) }
                    }
                }
            }

            // -------------------------------------------------------- speed
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SpeedTile(
                    stringResource(R.string.download), stats.downloadBps.formatSpeed(),
                    "${stringResource(R.string.total)} ${stats.downloadTotal.formatBytes()}",
                    Icons.Filled.ArrowDownward, Color(0xFF22D3EE), Modifier.weight(1f),
                )
                SpeedTile(
                    stringResource(R.string.upload), stats.uploadBps.formatSpeed(),
                    "${stringResource(R.string.total)} ${stats.uploadTotal.formatBytes()}",
                    Icons.Filled.ArrowUpward, Color(0xFFA78BFA), Modifier.weight(1f),
                )
            }
            AnimatedVisibility(phase == ConnectionPhase.CONNECTED && history.size > 1) { SpeedGraph(history) }

            // -------------------------------------------------------- server card
            ServerCard(
                smart = smart,
                connected = phase == ConnectionPhase.CONNECTED,
                selected = selected,
                liveNode = node,
                liveDelay = nodeDelay,
                profiles = profiles,
                onClick = onOpenServers,
            )

            // -------------------------------------------------------- quick toggles
            Text(stringResource(R.string.quick_settings), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp, top = 4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                QuickToggle(stringResource(R.string.smart_connect), Icons.Filled.Bolt, smart, Modifier.weight(1f)) { viewModel.setSmartMode(it) }
                QuickToggle(stringResource(R.string.anti_filter), Icons.Filled.Shield, engine.tlsFragment, Modifier.weight(1f)) { viewModel.setTlsFragment(it) }
            }
            AnimatedVisibility(smart) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("روش انتخاب سرور", style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.horizontalScroll(rememberScrollState())) {
                        com.judgementray.app.core.model.SmartStrategy.entries.forEach { st ->
                            FilterChip(
                                selected = engine.smartStrategy == st,
                                onClick = { viewModel.updateEngine { it.copy(smartStrategy = st) } },
                                label = { Text(st.label) },
                            )
                        }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                QuickToggle(stringResource(R.string.bypass_iran), Icons.Filled.Flag, engine.bypassIran, Modifier.weight(1f)) { v -> viewModel.updateEngine { it.copy(bypassIran = v) } }
                QuickToggle("FakeIP", Icons.Filled.FlashOn, engine.fakeIp, Modifier.weight(1f)) { v -> viewModel.updateEngine { it.copy(fakeIp = v) } }
            }
            if (phase != ConnectionPhase.DISCONNECTED) {
                Text(stringResource(R.string.apply_next_connect), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp))
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun ConnectButton(phase: ConnectionPhase, enabled: Boolean, onClick: () -> Unit) {
    val ray = LocalRayColors.current
    val target = when (phase) {
        ConnectionPhase.CONNECTED -> ray.connectedGlow
        ConnectionPhase.CONNECTING -> ray.connectingGlow
        ConnectionPhase.DISCONNECTED -> ray.idleGlow
    }
    val glow by animateColorAsState(target, tween(600), label = "glow")
    val infinite = rememberInfiniteTransition(label = "pulse")
    val pulse by infinite.animateFloat(
        initialValue = 0.85f, targetValue = 1.12f,
        animationSpec = infiniteRepeatable(tween(if (phase == ConnectionPhase.CONNECTING) 700 else 1800, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "pulseScale",
    )
    val spin by infinite.animateFloat(0f, 360f, infiniteRepeatable(tween(1200, easing = LinearEasing)), label = "spin")
    val pressScale by animateFloatAsState(if (phase == ConnectionPhase.CONNECTED) 1f else 0.96f, spring(dampingRatio = 0.5f), label = "press")

    Box(Modifier.size(220.dp), contentAlignment = Alignment.Center) {
        // Soft outer glow
        Canvas(Modifier.fillMaxSize().scale(if (phase == ConnectionPhase.DISCONNECTED) 1f else pulse)) {
            drawCircle(
                brush = Brush.radialGradient(listOf(glow.copy(alpha = 0.45f), glow.copy(alpha = 0.12f), Color.Transparent)),
                radius = size.minDimension / 2,
            )
        }
        // Spinning arc while connecting
        if (phase == ConnectionPhase.CONNECTING) {
            Canvas(Modifier.size(176.dp).rotate(spin)) {
                drawArc(
                    brush = Brush.sweepGradient(listOf(Color.Transparent, glow)),
                    startAngle = 0f, sweepAngle = 300f, useCenter = false,
                    style = Stroke(width = 6.dp.toPx(), cap = StrokeCap.Round),
                )
            }
        }
        Box(
            Modifier
                .size(150.dp)
                .scale(pressScale)
                .clip(CircleShape)
                .background(
                    Brush.linearGradient(
                        if (phase == ConnectionPhase.DISCONNECTED)
                            listOf(MaterialTheme.colorScheme.surfaceContainerHighest, MaterialTheme.colorScheme.surfaceContainerHigh)
                        else listOf(glow, glow.copy(alpha = 0.7f))
                    )
                )
                .border(2.dp, glow.copy(alpha = 0.8f), CircleShape)
                .clickable(
                    enabled = enabled,
                    interactionSource = remember { MutableInteractionSource() },
                    indication = ripple(bounded = true),
                    onClick = onClick,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Filled.PowerSettingsNew, contentDescription = "Connect",
                tint = if (phase == ConnectionPhase.DISCONNECTED) glow else Color.White,
                modifier = Modifier.size(64.dp),
            )
        }
    }
}

@Composable
private fun ConnectionTimer(since: Long) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(since) {
        while (true) { now = System.currentTimeMillis(); delay(1000) }
    }
    val s = ((now - since) / 1000).coerceAtLeast(0)
    Text(
        String.format(java.util.Locale.US, "%02d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60),
        style = MaterialTheme.typography.headlineSmall,
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        color = LocalRayColors.current.connectedGlow,
    )
}

@Composable
private fun SpeedTile(label: String, value: String, total: String, icon: ImageVector, accent: Color, modifier: Modifier) {
    Surface(modifier, shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(28.dp).clip(CircleShape).background(accent.copy(alpha = 0.18f)), contentAlignment = Alignment.Center) {
                    Icon(icon, null, tint = accent, modifier = Modifier.size(18.dp))
                }
                Spacer(Modifier.width(8.dp))
                Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(8.dp))
            Text(value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 1)
            Text(total, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
    }
}

@Composable
private fun SpeedGraph(history: List<Pair<Long, Long>>) {
    val down = Color(0xFF22D3EE)
    val up = Color(0xFFA78BFA)
    Surface(Modifier.fillMaxWidth().height(96.dp), shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Canvas(Modifier.fillMaxSize().padding(12.dp)) {
            if (history.size < 2) return@Canvas
            val maxV = history.maxOf { maxOf(it.first, it.second) }.toFloat().coerceAtLeast(1f)
            fun line(get: (Pair<Long, Long>) -> Long): Path = Path().apply {
                history.forEachIndexed { i, sample ->
                    val x = size.width * i / history.lastIndex.toFloat()
                    val y = size.height - (get(sample).toFloat() / maxV) * size.height
                    if (i == 0) moveTo(x, y) else lineTo(x, y)
                }
            }
            val d = line { it.second }
            val fill = Path().apply { addPath(d); lineTo(size.width, size.height); lineTo(0f, size.height); close() }
            drawPath(fill, Brush.verticalGradient(listOf(down.copy(alpha = 0.35f), Color.Transparent)))
            drawPath(d, down, style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round))
            drawPath(line { it.first }, up, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round))
        }
    }
}

@Composable
private fun ServerCard(
    smart: Boolean,
    connected: Boolean,
    selected: ServerProfile?,
    liveNode: String?,
    liveDelay: Int?,
    profiles: List<ServerProfile>,
    onClick: () -> Unit,
) {
    // When connected, show the server the core actually uses.
    val shown = if (connected && liveNode != null) profiles.firstOrNull { it.name == liveNode } ?: selected else if (smart) null else selected
    val title = when {
        connected && liveNode != null -> liveNode
        smart -> stringResource(R.string.smart_connect)
        else -> selected?.name ?: stringResource(R.string.no_server)
    }
    val ping = if (connected) liveDelay else shown?.latencyMs
    Surface(
        Modifier.fillMaxWidth().clickable(onClick = onClick),
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(48.dp).clip(RoundedCornerShape(14.dp))
                    .background(Brush.linearGradient(listOf(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.secondaryContainer))),
                contentAlignment = Alignment.Center,
            ) {
                val flag = (shown?.name ?: title).flagEmoji()
                when {
                    flag != null -> Text(flag, fontSize = 26.sp)
                    shown == null && smart -> Icon(Icons.Filled.Bolt, null, tint = MaterialTheme.colorScheme.primary)
                    else -> Text(
                        (shown?.protocol?.label ?: "?").take(2).uppercase(),
                        fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    (shown?.name ?: title).withoutFlag().ifBlank { title },
                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                val sub = when {
                    shown != null -> buildString {
                        append(shown.protocol.label)
                        if (shown.protocol.supportsTransport && shown.transport != Transport.TCP) append(" · ${shown.transport.label}")
                        if (shown.security == Security.REALITY) append(" · Reality") else if (shown.security == Security.TLS) append(" · TLS")
                        if (smart) append(" · ⚡ auto")
                    }
                    smart -> stringResource(R.string.smart_card_subtitle, profiles.size)
                    else -> stringResource(R.string.pick_server)
                }
                Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
            if (ping != null) {
                Surface(shape = RoundedCornerShape(10.dp), color = latencyColor(ping).copy(alpha = 0.16f)) {
                    Text(
                        if (ping < 0) "timeout" else "$ping ms",
                        color = latencyColor(ping), style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }
            Icon(Icons.Filled.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun QuickToggle(label: String, icon: ImageVector, checked: Boolean, modifier: Modifier, onChange: (Boolean) -> Unit) {
    val bg by animateColorAsState(
        if (checked) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer, label = "qt",
    )
    val fg = if (checked) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
    Surface(modifier.clickable { onChange(!checked) }, shape = RoundedCornerShape(18.dp), color = bg) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = if (checked) MaterialTheme.colorScheme.primary else fg, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            Text(label, color = fg, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Box(
                Modifier.size(10.dp).clip(CircleShape)
                    .background(if (checked) LocalRayColors.current.connectedGlow else MaterialTheme.colorScheme.outline),
            )
        }
    }
}
