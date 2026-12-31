package com.judgementray.app.ui.editor

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.judgementray.app.core.model.*
import com.judgementray.app.ui.qr.QrDialog

/** Full manual editor for every protocol, transport and TLS/Reality option. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(viewModel: EditorViewModel, onBack: () -> Unit) {
    val d = viewModel.draft
    val groups by viewModel.groups.collectAsState()
    val context = LocalContext.current
    var showQr by remember { mutableStateOf(false) }
    val u = viewModel::update

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (viewModel.isNew) "New server" else "Edit server") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = {
                    IconButton(onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        val clip = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                        if (!viewModel.fillFromLink(clip)) viewModel.error = "Clipboard has no valid link"
                    }) { Icon(Icons.Filled.ContentPaste, "Fill from clipboard link") }
                    IconButton(onClick = { showQr = true }, enabled = d.address.isNotBlank()) { Icon(Icons.Filled.QrCode2, "QR") }
                    TextButton(onClick = { viewModel.save(onBack) }) { Text("Save") }
                },
            )
        },
    ) { padding ->
        if (!viewModel.loaded) {
            Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            return@Scaffold
        }
        Column(
            Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).imePadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            viewModel.error?.let {
                Surface(color = MaterialTheme.colorScheme.errorContainer, shape = RoundedCornerShape(12.dp)) {
                    Text(it, color = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.fillMaxWidth().padding(12.dp))
                }
            }

            Section("General") {
                Field("Name", d.name) { v -> u { it.copy(name = v) } }
                Dropdown("Protocol", Protocol.entries, d.protocol, { it.label }, enabled = true) { viewModel.setProtocol(it) }
                val groupOptions = listOf<SubscriptionGroup?>(null) + groups
                Dropdown("Group", groupOptions, groups.firstOrNull { it.id == d.subscriptionId }, { it?.name ?: "No group" }) { g ->
                    u { it.copy(subscriptionId = g?.id) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Field("Address", d.address, Modifier.weight(2f)) { v -> u { it.copy(address = v.trim()) } }
                    Field("Port", d.port.takeIf { it > 0 }?.toString() ?: "", Modifier.weight(1f), number = true) { v ->
                        u { it.copy(port = v.filter(Char::isDigit).take(5).toIntOrNull() ?: 0) }
                    }
                }
            }

            Section("Authentication") {
                when (d.protocol) {
                    Protocol.VLESS -> {
                        Field("UUID", d.secret) { v -> u { it.copy(secret = v.trim()) } }
                        Dropdown("Flow", EditorViewModel.FLOWS, d.flow ?: "", { it.ifBlank { "none" } }) { v -> u { it.copy(flow = v.ifBlank { null }) } }
                    }
                    Protocol.VMESS -> {
                        Field("UUID", d.secret) { v -> u { it.copy(secret = v.trim()) } }
                        Dropdown("Security", EditorViewModel.VMESS_SECURITY, d.method.ifBlank { "auto" }, { it }) { v -> u { it.copy(method = v) } }
                    }
                    Protocol.TROJAN -> Secret("Password", d.secret) { v -> u { it.copy(secret = v) } }
                    Protocol.SHADOWSOCKS -> {
                        Dropdown("Method", EditorViewModel.SS_METHODS, d.method.ifBlank { "aes-128-gcm" }, { it }) { v -> u { it.copy(method = v) } }
                        Secret("Password", d.secret) { v -> u { it.copy(secret = v) } }
                    }
                    Protocol.SOCKS, Protocol.HTTP -> {
                        Field("Username (optional)", d.username) { v -> u { it.copy(username = v) } }
                        Secret("Password (optional)", d.secret) { v -> u { it.copy(secret = v) } }
                        if (d.protocol == Protocol.HTTP) {
                            Field("Path (optional)", d.path.orEmpty()) { v -> u { it.copy(path = v.ifBlank { null }) } }
                        }
                    }
                    Protocol.SSH -> {
                        val s = d.ssh ?: SshParams()
                        Field("User", d.username) { v -> u { it.copy(username = v) } }
                        Secret("Password", d.secret) { v -> u { it.copy(secret = v) } }
                        Field("Private key (PEM / OpenSSH, optional)", s.privateKey, singleLine = false, mono = true) { v -> u { it.copy(ssh = s.copy(privateKey = v)) } }
                        Secret("Key passphrase (optional)", s.privateKeyPassphrase) { v -> u { it.copy(ssh = s.copy(privateKeyPassphrase = v)) } }
                        Field("Host key (optional, e.g. ssh-ed25519 AAAA…)", s.hostKeys.joinToString("\n"), singleLine = false, mono = true) { v ->
                            u { it.copy(ssh = s.copy(hostKeys = v.lines().map(String::trim).filter(String::isNotEmpty))) }
                        }
                    }
                    Protocol.WIREGUARD -> {
                        val w = d.wireGuard ?: WireGuardParams()
                        Secret("Private key", w.privateKey) { v -> u { it.copy(wireGuard = w.copy(privateKey = v.trim())) } }
                        Field("Peer public key", w.peerPublicKey, mono = true) { v -> u { it.copy(wireGuard = w.copy(peerPublicKey = v.trim())) } }
                        Secret("Pre-shared key (optional)", w.preSharedKey.orEmpty()) { v -> u { it.copy(wireGuard = w.copy(preSharedKey = v.trim().ifBlank { null })) } }
                        Field("Local addresses (comma separated)", w.localAddresses.joinToString(", ")) { v ->
                            u { it.copy(wireGuard = w.copy(localAddresses = v.split(",").map(String::trim).filter(String::isNotEmpty))) }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Field("MTU", w.mtu.toString(), Modifier.weight(1f), number = true) { v -> u { it.copy(wireGuard = w.copy(mtu = v.toIntOrNull() ?: 1280)) } }
                            Field("Reserved (e.g. 1,2,3)", w.reserved.joinToString(","), Modifier.weight(2f)) { v ->
                                u { it.copy(wireGuard = w.copy(reserved = v.split(",").mapNotNull { s -> s.trim().toIntOrNull() })) }
                            }
                        }
                    }
                    Protocol.HYSTERIA2 -> {
                        val h = d.hysteria2 ?: Hysteria2Params()
                        Secret("Password", d.secret) { v -> u { it.copy(secret = v) } }
                        Secret("Obfs password (salamander, optional)", h.obfsPassword.orEmpty()) { v -> u { it.copy(hysteria2 = h.copy(obfsPassword = v.ifBlank { null })) } }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Field("Up Mbps", h.upMbps?.toString().orEmpty(), Modifier.weight(1f), number = true) { v -> u { it.copy(hysteria2 = h.copy(upMbps = v.toIntOrNull())) } }
                            Field("Down Mbps", h.downMbps?.toString().orEmpty(), Modifier.weight(1f), number = true) { v -> u { it.copy(hysteria2 = h.copy(downMbps = v.toIntOrNull())) } }
                        }
                        Field("Port hopping (e.g. 20000-30000)", h.serverPorts.orEmpty()) { v -> u { it.copy(hysteria2 = h.copy(serverPorts = v.ifBlank { null })) } }
                    }
                    Protocol.TUIC -> {
                        val t = d.tuic ?: TuicParams()
                        Field("UUID", d.uuid) { v -> u { it.copy(uuid = v.trim()) } }
                        Secret("Password", d.secret) { v -> u { it.copy(secret = v) } }
                        Dropdown("Congestion control", EditorViewModel.TUIC_CC, t.congestionControl, { it }) { v -> u { it.copy(tuic = t.copy(congestionControl = v)) } }
                        Dropdown("UDP relay mode", EditorViewModel.TUIC_UDP, t.udpRelayMode, { it }) { v -> u { it.copy(tuic = t.copy(udpRelayMode = v)) } }
                    }
                }
            }

            if (d.protocol.supportsTransport) {
                Section("Transport") {
                    val transports = Transport.entries.filter { it.supportedByCore || it == d.transport }
                    Dropdown("Network", transports, d.transport, { it.label + if (!it.supportedByCore) " (not supported by sing-box)" else "" }) { v -> u { it.copy(transport = v) } }
                    when (d.transport) {
                        Transport.WS, Transport.HTTP_UPGRADE, Transport.H2, Transport.XHTTP -> {
                            Field("Host", d.host.orEmpty()) { v -> u { it.copy(host = v.ifBlank { null }) } }
                            Field("Path", d.path.orEmpty()) { v -> u { it.copy(path = v.ifBlank { null }) } }
                        }
                        Transport.GRPC -> Field("Service name", d.serviceName.orEmpty()) { v -> u { it.copy(serviceName = v.ifBlank { null }) } }
                        else -> Text("Raw TCP has no extra options.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }

            val quic = d.protocol == Protocol.HYSTERIA2 || d.protocol == Protocol.TUIC
            if (d.protocol.supportsTls || quic) {
                Section("TLS") {
                    if (!quic) {
                        val options = if (d.protocol == Protocol.VLESS) Security.entries else listOf(Security.NONE, Security.TLS)
                        Dropdown("Security", options, d.security, { it.name.lowercase() }) { v -> u { it.copy(security = v) } }
                    }
                    if (d.security != Security.NONE || quic) {
                        Field("SNI (server name)", d.sni.orEmpty()) { v -> u { it.copy(sni = v.trim().ifBlank { null }) } }
                        Field("ALPN (comma separated, e.g. h2,http/1.1)", d.alpn.joinToString(",")) { v ->
                            u { it.copy(alpn = v.split(",").map(String::trim).filter(String::isNotEmpty)) }
                        }
                        if (!quic) {
                            Dropdown("Fingerprint (uTLS)", UtlsFingerprint.entries, d.fingerprint, { it.name.lowercase() }) { v -> u { it.copy(fingerprint = v) } }
                        }
                        if (d.security != Security.REALITY) {
                            SwitchLine("Allow insecure (skip certificate check)", d.allowInsecure) { v -> u { it.copy(allowInsecure = v) } }
                        }
                    }
                    if (d.security == Security.REALITY) {
                        Field("Reality public key", d.realityPublicKey.orEmpty(), mono = true) { v -> u { it.copy(realityPublicKey = v.trim()) } }
                        Field("Short ID", d.realityShortId.orEmpty()) { v -> u { it.copy(realityShortId = v.trim().ifBlank { null }) } }
                        Field("SpiderX (optional)", d.realitySpiderX.orEmpty()) { v -> u { it.copy(realitySpiderX = v.ifBlank { null }) } }
                    }
                }
            }

            Section("Advanced") {
                if (d.security == Security.TLS && !quic) {
                    SwitchLine("TLS fragment for this server", d.fragment.enabled, "Always on when the global anti-filter switch is on") { v ->
                        u { it.copy(fragment = it.fragment.copy(enabled = v)) }
                    }
                }
                if (d.protocol.supportsMux) {
                    SwitchLine("Mux (multiplex)", d.mux.enabled, if (!d.flow.isNullOrBlank()) "Not used with Vision flow" else null) { v -> u { it.copy(mux = it.mux.copy(enabled = v)) } }
                    if (d.mux.enabled) {
                        Dropdown("Mux protocol", EngineSettings.MUX_PROTOCOLS, d.mux.protocol, { it }) { v -> u { it.copy(mux = it.mux.copy(protocol = v)) } }
                        Field("Max connections", d.mux.concurrency.toString(), number = true) { v -> u { it.copy(mux = it.mux.copy(concurrency = v.toIntOrNull() ?: 4)) } }
                        SwitchLine("Padding", d.mux.padding) { v -> u { it.copy(mux = it.mux.copy(padding = v)) } }
                    }
                }
                Field("Dial address override (clean IP, optional)", d.cloudflare.address.orEmpty()) { v ->
                    u { it.copy(cloudflare = it.cloudflare.copy(address = v.trim().ifBlank { null })) }
                }
            }

            Button(onClick = { viewModel.save(onBack) }, modifier = Modifier.fillMaxWidth().height(52.dp)) {
                Icon(Icons.Filled.Save, null); Spacer(Modifier.width(8.dp)); Text("Save server")
            }
            Spacer(Modifier.height(24.dp))
        }
    }
    if (showQr) {
        val link = viewModel.shareLink()
        QrDialog(d.name.ifBlank { d.address }, link) { showQr = false }
    }
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            content()
        }
    }
}

@Composable
private fun Field(
    label: String,
    value: String,
    modifier: Modifier = Modifier.fillMaxWidth(),
    number: Boolean = false,
    singleLine: Boolean = true,
    mono: Boolean = false,
    onChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value, onValueChange = onChange, label = { Text(label) },
        singleLine = singleLine, minLines = if (singleLine) 1 else 3, maxLines = if (singleLine) 1 else 8,
        keyboardOptions = if (number) KeyboardOptions(keyboardType = KeyboardType.Number) else KeyboardOptions.Default,
        textStyle = if (mono) LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace) else LocalTextStyle.current,
        modifier = modifier,
    )
}

@Composable
private fun Secret(label: String, value: String, onChange: (String) -> Unit) {
    var visible by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value, onValueChange = onChange, label = { Text(label) }, singleLine = true,
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        trailingIcon = {
            IconButton(onClick = { visible = !visible }) {
                Icon(if (visible) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, null)
            }
        },
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun SwitchLine(title: String, checked: Boolean, subtitle: String? = null, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> Dropdown(
    label: String,
    options: List<T>,
    selected: T,
    text: (T) -> String,
    enabled: Boolean = true,
    onSelect: (T) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { if (enabled) expanded = it }) {
        OutlinedTextField(
            value = text(selected), onValueChange = {}, readOnly = true, enabled = enabled,
            label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
            modifier = Modifier.fillMaxWidth().menuAnchor(MenuAnchorType.PrimaryNotEditable, enabled),
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { opt ->
                DropdownMenuItem(text = { Text(text(opt)) }, onClick = { onSelect(opt); expanded = false })
            }
        }
    }
}
