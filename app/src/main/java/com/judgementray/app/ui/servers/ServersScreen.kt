package com.judgementray.app.ui.servers

import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.automirrored.filled.TextSnippet
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.judgementray.app.R
import com.judgementray.app.core.model.*
import com.judgementray.app.ui.MainViewModel
import com.judgementray.app.ui.qr.QrDialog
import com.judgementray.app.ui.qr.rememberQrImagePicker
import com.judgementray.app.ui.qr.rememberQrScanner
import com.judgementray.app.ui.qr.shareText
import com.judgementray.app.ui.theme.latencyColor
import java.text.DateFormat
import java.util.Date

private enum class SortMode { DEFAULT, NAME, PING }

private const val ALL = "__all__"
private const val UNGROUPED = "__none__"

/**
 * Servers: group chips (subscriptions + user groups), search, sort, TCP / real
 * delay tests with per-row colored results, and per-server actions (select,
 * edit, duplicate, share/QR, delete).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ServersScreen(
    viewModel: MainViewModel,
    onEdit: (profileId: String?, groupId: String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val profiles by viewModel.profiles.collectAsState()
    val groups by viewModel.subscriptions.collectAsState()
    val selectedId by viewModel.selectedProfileId.collectAsState()
    val smart by viewModel.smartMode.collectAsState()
    val testing by viewModel.testing.collectAsState()
    val testKind by viewModel.testKind.collectAsState()
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val haptics = LocalHapticFeedback.current

    var group by rememberSaveable { mutableStateOf(viewModel.engine.value.smartGroup) }
    // The chosen group is also the pool smart connect uses.
    LaunchedEffect(group) {
        if (viewModel.engine.value.smartGroup != group) viewModel.updateEngine { it.copy(smartGroup = group) }
    }
    var query by rememberSaveable { mutableStateOf("") }
    var searching by rememberSaveable { mutableStateOf(false) }
    var sort by rememberSaveable { mutableStateOf(SortMode.DEFAULT) }
    var showAdd by remember { mutableStateOf(false) }
    var showSubDialog by remember { mutableStateOf(false) }
    var showNewGroup by remember { mutableStateOf(false) }
    var editGroup by remember { mutableStateOf<SubscriptionGroup?>(null) }
    var confirmDeleteGroup by remember { mutableStateOf<SubscriptionGroup?>(null) }
    var qrFor by remember { mutableStateOf<Pair<String, String>?>(null) }
    var pasteDialog by remember { mutableStateOf(false) }
    var sortMenu by remember { mutableStateOf(false) }
    var moreMenu by remember { mutableStateOf(false) }

    val currentGroup = groups.firstOrNull { it.id == group }
    if (group != ALL && group != UNGROUPED && currentGroup == null) group = ALL
    val targetGroupId = currentGroup?.takeIf { it.isLocal }?.id

    val scanner = rememberQrScanner { viewModel.addFromText(it, targetGroupId) }
    val imagePicker = rememberQrImagePicker { text ->
        if (text == null) viewModel.notify("No QR code found in that image") else viewModel.addFromText(text, targetGroupId)
    }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.importFile(uri)
    }

    val inGroup = when (group) {
        ALL -> profiles
        UNGROUPED -> profiles.filter { p -> p.subscriptionId == null || groups.none { it.id == p.subscriptionId } }
        else -> profiles.filter { it.subscriptionId == group }
    }
    val q = query.trim().lowercase()
    val shown = inGroup
        .filter { q.isEmpty() || it.name.lowercase().contains(q) || it.address.lowercase().contains(q) || it.protocol.label.lowercase().contains(q) }
        .let { list ->
            when (sort) {
                SortMode.DEFAULT -> list
                SortMode.NAME -> list.sortedBy { it.name.lowercase() }
                SortMode.PING -> list.sortedBy { p -> p.latencyMs?.let { if (it < 0) Int.MAX_VALUE - 1 else it } ?: Int.MAX_VALUE }
            }
        }
    val hasUngrouped = profiles.any { p -> p.subscriptionId == null || groups.none { it.id == p.subscriptionId } }

    Scaffold(
        modifier = modifier,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            Column(Modifier.statusBarsPadding()) {
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (searching) {
                        OutlinedTextField(
                            value = query, onValueChange = { query = it }, singleLine = true,
                            placeholder = { Text(stringResource(R.string.search_servers)) },
                            leadingIcon = { Icon(Icons.Filled.Search, null) },
                            trailingIcon = { IconButton(onClick = { query = ""; searching = false }) { Icon(Icons.Filled.Close, null) } },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(16.dp),
                        )
                    } else {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.nav_servers), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                            Text(
                                "${shown.size} / ${profiles.size}" + if (smart) " · ⚡ smart" else "",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(onClick = { searching = true }) { Icon(Icons.Filled.Search, stringResource(R.string.search_servers)) }
                    }
                    Box {
                        IconButton(onClick = { sortMenu = true }) { Icon(Icons.AutoMirrored.Filled.Sort, stringResource(R.string.sort_by)) }
                        DropdownMenu(sortMenu, { sortMenu = false }) {
                            listOf(SortMode.DEFAULT to R.string.sort_default, SortMode.NAME to R.string.sort_name, SortMode.PING to R.string.sort_ping).forEach { (m, label) ->
                                DropdownMenuItem(
                                    text = { Text(stringResource(label)) },
                                    leadingIcon = { RadioButton(selected = sort == m, onClick = null) },
                                    onClick = { sort = m; sortMenu = false },
                                )
                            }
                        }
                    }
                    Box {
                        IconButton(onClick = { moreMenu = true }) { Icon(Icons.Filled.MoreVert, null) }
                        DropdownMenu(moreMenu, { moreMenu = false }) {
                            DropdownMenuItem(text = { Text("Copy all links (this view)") }, leadingIcon = { Icon(Icons.Filled.ContentCopy, null) },
                                onClick = { clipboard.setText(AnnotatedString(viewModel.shareLinks(shown))); viewModel.notify("Copied ${shown.size} link(s)"); moreMenu = false })
                            DropdownMenuItem(text = { Text("Share all links (this view)") }, leadingIcon = { Icon(Icons.Filled.Share, null) },
                                onClick = { shareText(context, "Servers", viewModel.shareLinks(shown)); moreMenu = false })
                            DropdownMenuItem(text = { Text("Delete unreachable (this view)") }, leadingIcon = { Icon(Icons.Filled.DeleteSweep, null) },
                                onClick = { viewModel.deleteUnreachable(shown); moreMenu = false })
                            DropdownMenuItem(text = { Text(stringResource(R.string.new_group)) }, leadingIcon = { Icon(Icons.Filled.CreateNewFolder, null) },
                                onClick = { showNewGroup = true; moreMenu = false })
                        }
                    }
                }

                // Group chips
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(selected = group == ALL, onClick = { group = ALL },
                        label = { Text("${stringResource(R.string.all)} (${profiles.size})") })
                    groups.forEach { g ->
                        val count = profiles.count { it.subscriptionId == g.id }
                        FilterChip(
                            selected = group == g.id, onClick = { group = g.id },
                            leadingIcon = { Icon(if (g.isLocal) Icons.Filled.Folder else Icons.Filled.CloudSync, null, Modifier.size(16.dp)) },
                            label = { Text("${g.name} ($count)", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        )
                    }
                    if (hasUngrouped && groups.isNotEmpty()) {
                        FilterChip(selected = group == UNGROUPED, onClick = { group = UNGROUPED }, label = { Text("Ungrouped") })
                    }
                }

                // Selected group header (usage / actions)
                currentGroup?.let { g ->
                    GroupHeader(
                        g, count = inGroup.size,
                        onUpdate = { viewModel.refreshSubscription(g) },
                        onEdit = { editGroup = g },
                        onDelete = { confirmDeleteGroup = g },
                    )
                }

                // Test bar
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TestButton(stringResource(if (testKind == "tcp") R.string.testing else R.string.tcp_ping), Icons.Filled.NetworkPing,
                        enabled = !testing && shown.isNotEmpty(), modifier = Modifier.weight(1f)) { viewModel.testAll(shown) }
                    TestButton(stringResource(if (testKind == "real") R.string.testing else R.string.real_delay), Icons.Filled.Speed,
                        enabled = !testing && shown.isNotEmpty(), modifier = Modifier.weight(1f)) { viewModel.realDelayAll(shown) }
                    TestButton(stringResource(R.string.fastest), Icons.Filled.Bolt,
                        enabled = !testing && shown.isNotEmpty(), modifier = Modifier.weight(1f)) { viewModel.selectLowestLatency(shown) }
                }
                AnimatedVisibility(testing) {
                    val done = shown.count { it.latencyMs != null }
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                        LinearProgressIndicator(
                            progress = { if (shown.isEmpty()) 0f else done / shown.size.toFloat() },
                            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)),
                        )
                        Text("$done / ${shown.size}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { showAdd = true },
                icon = { Icon(Icons.Filled.Add, null) },
                text = { Text(stringResource(R.string.add)) },
            )
        },
    ) { padding ->
        if (shown.isEmpty()) {
            Box(Modifier.padding(padding).fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Filled.Dns, null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.6f))
                    Text(
                        if (profiles.isEmpty()) stringResource(R.string.empty_servers) else "No servers match.",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (profiles.isEmpty()) Button(onClick = { showAdd = true }) { Text(stringResource(R.string.add)) }
                }
            }
        } else {
            LazyColumn(
                Modifier.padding(padding).fillMaxSize(),
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(shown, key = { it.id }) { p ->
                    ServerRow(
                        profile = p,
                        selected = !smart && p.id == selectedId,
                        groupName = if (group == ALL) groups.firstOrNull { it.id == p.subscriptionId }?.name else null,
                        onClick = { viewModel.selectProfile(p) },
                        onLongClick = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); onEdit(p.id, null) },
                        onEdit = { onEdit(p.id, null) },
                        onDuplicate = { viewModel.duplicateProfile(p) },
                        onQr = { qrFor = p.name to viewModel.shareLink(p) },
                        onCopy = { clipboard.setText(AnnotatedString(viewModel.shareLink(p))); viewModel.notify("Link copied") },
                        onShare = { shareText(context, p.name, viewModel.shareLink(p)) },
                        onTest = { viewModel.realDelayAll(listOf(p)) },
                        onDelete = { viewModel.deleteProfiles(listOf(p)) },
                        groups = groups.filter { it.isLocal },
                        onMove = { gid -> viewModel.moveToGroup(p, gid) },
                    )
                }
            }
        }
    }

    // ---------------------------------------------------------------- sheets & dialogs
    if (showAdd) {
        ModalBottomSheet(onDismissRequest = { showAdd = false }) {
            Column(Modifier.padding(bottom = 24.dp)) {
                Text(stringResource(R.string.add), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
                if (targetGroupId != null) {
                    Text("New servers go into \"${currentGroup?.name}\"", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 24.dp))
                }
                AddItem(Icons.Filled.ContentPaste, stringResource(R.string.import_clipboard), "Links, subscription URL, base64 or WireGuard .conf") {
                    showAdd = false
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    val clip = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                    viewModel.addFromText(clip, targetGroupId)
                }
                AddItem(Icons.Filled.QrCodeScanner, stringResource(R.string.scan_qr), "Use the camera") { showAdd = false; scanner() }
                AddItem(Icons.Filled.Image, stringResource(R.string.scan_image), "Pick a screenshot / photo with a QR code") { showAdd = false; imagePicker() }
                AddItem(Icons.Filled.CloudDownload, stringResource(R.string.add_subscription), "https:// subscription link") { showAdd = false; showSubDialog = true }
                AddItem(Icons.Filled.EditNote, stringResource(R.string.manual_config), "VLESS, VMess, Trojan, SS, SOCKS, HTTP, SSH, WireGuard, Hysteria2, TUIC") {
                    showAdd = false; onEdit(null, targetGroupId)
                }
                AddItem(Icons.AutoMirrored.Filled.TextSnippet, "Paste text", "Type or paste links / .conf text") { showAdd = false; pasteDialog = true }
                AddItem(Icons.Filled.FileOpen, stringResource(R.string.import_file), "WireGuard .conf or a text file of links") {
                    showAdd = false; filePicker.launch(arrayOf("*/*"))
                }
                AddItem(Icons.Filled.CreateNewFolder, stringResource(R.string.new_group), "Organise your own servers") { showAdd = false; showNewGroup = true }
            }
        }
    }

    if (pasteDialog) {
        var text by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { pasteDialog = false },
            title = { Text("Paste links or config") },
            text = {
                OutlinedTextField(text, { text = it }, minLines = 4, maxLines = 10, modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("vless:// vmess:// trojan:// ss:// hy2:// tuic:// wg:// socks:// http:// ssh:// or [Interface]…") })
            },
            confirmButton = { TextButton(onClick = { viewModel.addFromText(text, targetGroupId); pasteDialog = false }, enabled = text.isNotBlank()) { Text(stringResource(R.string.add)) } },
            dismissButton = { TextButton(onClick = { pasteDialog = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    if (showSubDialog) {
        var name by remember { mutableStateOf("") }
        var url by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showSubDialog = false },
            title = { Text(stringResource(R.string.add_subscription)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(name, { name = it }, label = { Text("Name (optional)") }, singleLine = true)
                    OutlinedTextField(url, { url = it }, label = { Text("https://… subscription URL") }, singleLine = true)
                }
            },
            confirmButton = {
                TextButton(enabled = url.isNotBlank(), onClick = { viewModel.importSubscription(name, url.trim()); showSubDialog = false }) { Text(stringResource(R.string.add)) }
            },
            dismissButton = { TextButton(onClick = { showSubDialog = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    if (showNewGroup) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showNewGroup = false },
            title = { Text(stringResource(R.string.new_group)) },
            text = { OutlinedTextField(name, { name = it }, label = { Text("Group name") }, singleLine = true) },
            confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = { viewModel.createGroup(name); showNewGroup = false }) { Text(stringResource(R.string.save)) } },
            dismissButton = { TextButton(onClick = { showNewGroup = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    editGroup?.let { g ->
        var name by remember(g.id) { mutableStateOf(g.name) }
        var url by remember(g.id) { mutableStateOf(g.url) }
        var enabled by remember(g.id) { mutableStateOf(g.enabled) }
        AlertDialog(
            onDismissRequest = { editGroup = null },
            title = { Text(if (g.isLocal) "Edit group" else "Edit subscription") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true)
                    OutlinedTextField(url, { url = it }, label = { Text("Subscription URL (empty = local group)") }, singleLine = true)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Switch(checked = enabled, onCheckedChange = { enabled = it })
                        Spacer(Modifier.width(10.dp))
                        Text("Auto-update")
                    }
                }
            },
            confirmButton = { TextButton(onClick = { viewModel.updateGroup(g, name, url, enabled); editGroup = null }) { Text(stringResource(R.string.save)) } },
            dismissButton = { TextButton(onClick = { editGroup = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    confirmDeleteGroup?.let { g ->
        val count = profiles.count { it.subscriptionId == g.id }
        AlertDialog(
            onDismissRequest = { confirmDeleteGroup = null },
            title = { Text("Delete \"${g.name}\"?") },
            text = { Text("This group has $count server(s).") },
            confirmButton = {
                TextButton(onClick = { viewModel.deleteGroup(g); confirmDeleteGroup = null; group = ALL }) {
                    Text("Delete with servers", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                Row {
                    if (count > 0) TextButton(onClick = { viewModel.deleteGroup(g, keepServers = true); confirmDeleteGroup = null; group = ALL }) { Text("Keep servers") }
                    TextButton(onClick = { confirmDeleteGroup = null }) { Text(stringResource(R.string.cancel)) }
                }
            },
        )
    }

    qrFor?.let { (title, text) -> QrDialog(title, text) { qrFor = null } }
}

@Composable
private fun GroupHeader(g: SubscriptionGroup, count: Int, onUpdate: () -> Unit, onEdit: () -> Unit, onDelete: () -> Unit) {
    Surface(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
        shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(Modifier.padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(g.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val sub = buildString {
                        append("$count servers")
                        if (!g.isLocal) {
                            if (g.lastUpdatedEpochMs > 0) append(" · updated " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(g.lastUpdatedEpochMs)))
                            if (!g.enabled) append(" · auto-update off")
                        } else append(" · local group")
                    }
                    Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (!g.isLocal) IconButton(onClick = onUpdate) { Icon(Icons.Filled.Refresh, stringResource(R.string.update)) }
                IconButton(onClick = onEdit) { Icon(Icons.Filled.Edit, stringResource(R.string.edit)) }
                IconButton(onClick = onDelete) { Icon(Icons.Filled.DeleteOutline, stringResource(R.string.delete)) }
            }
            g.userInfo?.let { info ->
                if (info.totalBytes > 0) {
                    LinearProgressIndicator(progress = { info.usedFraction }, modifier = Modifier.fillMaxWidth().padding(end = 10.dp, top = 2.dp).clip(RoundedCornerShape(4.dp)))
                }
                val parts = mutableListOf<String>()
                if (info.totalBytes > 0) parts += "${info.usedBytes.formatBytes()} / ${info.totalBytes.formatBytes()} used"
                if (info.expireEpochSec > 0) {
                    val days = (info.expireEpochSec * 1000 - System.currentTimeMillis()) / 86_400_000L
                    parts += "expires " + DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(info.expireEpochSec * 1000)) +
                        if (days >= 0) " ($days d left)" else " (expired)"
                }
                if (parts.isNotEmpty()) Text(parts.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun TestButton(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    FilledTonalButton(onClick = onClick, enabled = enabled, modifier = modifier, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)) {
        Icon(icon, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp))
        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun AddItem(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, subtitle: String, onClick: () -> Unit) {
    ListItem(
        modifier = Modifier.clickable(onClick = onClick),
        leadingContent = {
            Box(Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
            }
        },
        headlineContent = { Text(title) },
        supportingContent = { Text(subtitle, style = MaterialTheme.typography.bodySmall) },
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ServerRow(
    profile: ServerProfile,
    selected: Boolean,
    groupName: String?,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onEdit: () -> Unit,
    onDuplicate: () -> Unit,
    onQr: () -> Unit,
    onCopy: () -> Unit,
    onShare: () -> Unit,
    onTest: () -> Unit,
    onDelete: () -> Unit,
    groups: List<SubscriptionGroup>,
    onMove: (String?) -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    var moveMenu by remember { mutableStateOf(false) }
    val border = if (selected) MaterialTheme.colorScheme.primary else Color.Transparent
    val unsupported = !profile.transport.supportedByCore
    Surface(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .border(1.5.dp, border, RoundedCornerShape(18.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
        shape = RoundedCornerShape(18.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f) else MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Row(Modifier.padding(start = 12.dp, top = 10.dp, bottom = 10.dp, end = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
                val flag = profile.name.flagEmoji()
                if (flag != null) Text(flag, fontSize = 22.sp)
                else Text(profile.protocol.label.take(2).uppercase(), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(profile.name.withoutFlag().ifBlank { profile.name }, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium)
                val detail = buildString {
                    append(profile.protocol.label)
                    if (profile.protocol.supportsTransport && profile.transport != Transport.TCP) append("+${profile.transport.label}")
                    if (profile.security == Security.REALITY) append(" · Reality") else if (profile.security == Security.TLS && profile.protocol.supportsTls) append(" · TLS")
                    if (groupName != null) append(" · $groupName")
                    if (unsupported) append(" · not supported by core")
                }
                Text(detail, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = if (unsupported) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            profile.latencyMs?.let { ms ->
                Surface(shape = RoundedCornerShape(10.dp), color = latencyColor(ms).copy(alpha = 0.15f)) {
                    Text(
                        if (ms < 0) stringResource(R.string.timeout) else "$ms ms",
                        color = latencyColor(ms), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, null) }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.edit)) }, leadingIcon = { Icon(Icons.Filled.Edit, null) }, onClick = { menu = false; onEdit() })
                    DropdownMenuItem(text = { Text(stringResource(R.string.real_delay)) }, leadingIcon = { Icon(Icons.Filled.Speed, null) }, onClick = { menu = false; onTest() })
                    DropdownMenuItem(text = { Text(stringResource(R.string.show_qr)) }, leadingIcon = { Icon(Icons.Filled.QrCode2, null) }, onClick = { menu = false; onQr() })
                    DropdownMenuItem(text = { Text(stringResource(R.string.copy_link)) }, leadingIcon = { Icon(Icons.Filled.ContentCopy, null) }, onClick = { menu = false; onCopy() })
                    DropdownMenuItem(text = { Text(stringResource(R.string.share)) }, leadingIcon = { Icon(Icons.Filled.Share, null) }, onClick = { menu = false; onShare() })
                    DropdownMenuItem(text = { Text(stringResource(R.string.duplicate)) }, leadingIcon = { Icon(Icons.Filled.ControlPointDuplicate, null) }, onClick = { menu = false; onDuplicate() })
                    if (groups.isNotEmpty() || profile.subscriptionId != null) {
                        DropdownMenuItem(text = { Text("Move to group…") }, leadingIcon = { Icon(Icons.AutoMirrored.Filled.DriveFileMove, null) }, onClick = { menu = false; moveMenu = true })
                    }
                    HorizontalDivider()
                    DropdownMenuItem(text = { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) },
                        leadingIcon = { Icon(Icons.Filled.Delete, null, tint = MaterialTheme.colorScheme.error) }, onClick = { menu = false; onDelete() })
                }
                DropdownMenu(moveMenu, { moveMenu = false }) {
                    DropdownMenuItem(text = { Text("No group") }, onClick = { moveMenu = false; onMove(null) })
                    groups.forEach { g -> DropdownMenuItem(text = { Text(g.name) }, onClick = { moveMenu = false; onMove(g.id) }) }
                }
            }
        }
    }
}
