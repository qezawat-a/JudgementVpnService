package com.judgementray.app.ui.logs

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.VerticalAlignBottom
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.judgementray.app.vpn.LogBuffer
import kotlinx.coroutines.delay

/** Live sing-box log (ring buffer filled by the VPN service). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LogsScreen(onBack: () -> Unit) {
    val version by LogBuffer.version.collectAsState()
    var lines by remember { mutableStateOf(LogBuffer.snapshot()) }
    var follow by remember { mutableStateOf(true) }
    var filter by remember { mutableStateOf("") }
    val clipboard = LocalClipboardManager.current
    val listState = rememberLazyListState()

    // Throttle: at most ~3 refreshes per second even with debug logging.
    LaunchedEffect(version) {
        delay(300)
        lines = LogBuffer.snapshot()
    }
    val shown = remember(lines, filter) {
        if (filter.isBlank()) lines else lines.filter { it.contains(filter, ignoreCase = true) }
    }
    LaunchedEffect(shown.size, follow) {
        if (follow && shown.isNotEmpty()) listState.scrollToItem(shown.lastIndex)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Logs") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = {
                    IconButton(onClick = { follow = !follow }) {
                        Icon(Icons.Filled.VerticalAlignBottom, "Follow",
                            tint = if (follow) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(onClick = { clipboard.setText(AnnotatedString(shown.joinToString("\n"))) }) {
                        Icon(Icons.Filled.ContentCopy, "Copy")
                    }
                    IconButton(onClick = { LogBuffer.clear() }) { Icon(Icons.Filled.DeleteSweep, "Clear") }
                },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            OutlinedTextField(
                value = filter, onValueChange = { filter = it }, singleLine = true,
                placeholder = { Text("Filter (e.g. error, dns, outbound)") },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            )
            if (shown.isEmpty()) {
                Text(
                    "No log lines yet. Connect, or raise the log level in Settings (info/debug) to see more.",
                    modifier = Modifier.padding(16.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            SelectionContainer {
                LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                    itemsIndexed(shown) { _, line ->
                        val color = when {
                            line.contains("ERROR", true) || line.contains("FATAL", true) -> MaterialTheme.colorScheme.error
                            line.contains("WARN", true) -> Color(0xFFE0A030)
                            else -> MaterialTheme.colorScheme.onSurface
                        }
                        Text(
                            line, color = color, fontFamily = FontFamily.Monospace, fontSize = 11.sp,
                            softWrap = true,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 1.dp),
                        )
                    }
                }
            }
        }
    }
}
