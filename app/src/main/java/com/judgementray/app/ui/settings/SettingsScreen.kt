package com.judgementray.app.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.automirrored.filled.CallSplit
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.judgementray.app.core.model.*
import com.judgementray.app.data.local.ThemeMode
import com.judgementray.app.vpn.ConnectionPhase
import com.judgementray.app.vpn.VpnState

private val SUB_INTERVALS = listOf(0, 1, 3, 6, 12, 24, 48)
private val DNS_PRESETS = listOf(
    "https://8.8.8.8/dns-query", "https://dns.google/dns-query", "tls://8.8.8.8",
    "https://dns.quad9.net/dns-query", "https://1.1.1.1/dns-query", "8.8.8.8",
)

@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    onOpenAppPicker: () -> Unit,
    onOpenLogs: () -> Unit,
    onOpenBackup: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val e by viewModel.engine.collectAsState()
    val theme by viewModel.theme.collectAsState()
    val subHours by viewModel.subscriptionHours.collectAsState()
    val ruleSetStatus by viewModel.ruleSetStatus.collectAsState()
    val phase by VpnState.phase.collectAsState()
    val u = viewModel::update

    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("Settings", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        if (phase != ConnectionPhase.DISCONNECTED) {
            AssistChip(onClick = {}, label = { Text("Changes apply on the next connect") },
                leadingIcon = { Icon(Icons.Filled.Info, null, Modifier.size(18.dp)) })
        }

        SettingsSection("Anti-filter & performance") {
            SwitchRow("TLS fragment (anti-filter)", e.tlsFragment, { v -> u { it.copy(tlsFragment = v) } },
                "Splits the TLS handshake so DPI can't read the SNI. Keep on in Iran.", Icons.Filled.Shield)
            SwitchRow("Sniffing", e.sniffing, { v -> u { it.copy(sniffing = v) } },
                "Detect domains (TLS/HTTP/QUIC) for routing rules", Icons.Filled.TravelExplore)
            SwitchRow("Use sniffed domain", e.sniffOverride, { v -> u { it.copy(sniffOverride = v) } },
                "Send the real site name to the server (fixes filtered DNS answers like 10.10.34.x)", Icons.Filled.Public,
                enabled = e.sniffing)
            SwitchRow("Mux by default", e.muxDefault, { v -> u { it.copy(muxDefault = v) } },
                "Multiplex connections on VLESS/VMess/Trojan/SS (not with Vision flow)", Icons.Filled.Merge)
            ChoiceRow("Mux protocol", EngineSettings.MUX_PROTOCOLS, e.muxProtocol, { it }, { v -> u { it.copy(muxProtocol = v) } },
                Icons.Filled.Tune, enabled = e.muxDefault)
            TextRow("Mux max connections", e.muxMaxConnections.toString(), { v -> v.toIntOrNull()?.let { n -> u { it.copy(muxMaxConnections = n.coerceIn(1, 64)) } } },
                Icons.Filled.Numbers, enabled = e.muxDefault, numeric = true,
                validate = { if (it.toIntOrNull() in 1..64) null else "1 – 64" })
        }

        SettingsSection("Routing") {
            SwitchRow("Bypass LAN", e.bypassLan, { v -> u { it.copy(bypassLan = v) } },
                "Private addresses (192.168.x.x, 10.x…) go direct", Icons.Filled.Router)
            SwitchRow("Bypass Iran", e.bypassIran, { v -> u { it.copy(bypassIran = v) } },
                ".ir domains and Iranian IPs go direct (geoip-ir / geosite-ir)", Icons.Filled.Flag)
            if (e.bypassIran) {
                SettingRow("Iran rule-sets", ruleSetStatus, Icons.Filled.CloudDownload,
                    onClick = { viewModel.refreshRuleSets() }) {
                    TextButton(onClick = { viewModel.refreshRuleSets() }) { Text("Update") }
                }
            }
            ChoiceRow("Split tunneling (per app)", PerAppMode.entries, e.perAppMode, { it.label },
                { v -> u { it.copy(perAppMode = v) } }, Icons.AutoMirrored.Filled.CallSplit)
            SettingRow(
                "Choose apps",
                if (e.perAppPackages.isEmpty()) "No apps selected" else "${e.perAppPackages.size} app(s) selected",
                Icons.Filled.Apps, enabled = e.perAppMode != PerAppMode.OFF, onClick = onOpenAppPicker,
            )
        }

        SettingsSection("DNS") {
            TextRow("Remote DNS (through proxy)", e.remoteDns, { v -> u { it.copy(remoteDns = v.ifBlank { EngineSettings().remoteDns }) } },
                Icons.Filled.Dns, hint = "https://8.8.8.8/dns-query, tls://8.8.8.8, 8.8.8.8 (1.1.1.1 fails on Cloudflare Worker servers)",
                validate = { if (it.isBlank() || it.contains(' ')) "Enter a DNS address" else null })
            ChoiceRow("Remote DNS presets", DNS_PRESETS, e.remoteDns.takeIf { it in DNS_PRESETS } ?: "", { it.ifBlank { "Custom" } },
                { v -> u { it.copy(remoteDns = v) } }, Icons.Filled.List, subtitle = "Pick a common resolver")
            TextRow("Direct DNS", e.directDns, { v -> u { it.copy(directDns = v.ifBlank { "local" }) } },
                Icons.Filled.Language, hint = "\"local\" = phone resolver, or an IP / DoH URL",
                display = { if (it == "local") "local (phone resolver)" else it })
            SwitchRow("FakeIP", e.fakeIp, { v -> u { it.copy(fakeIp = v) } },
                "Answer DNS instantly with fake addresses (faster browsing, rare app issues)", Icons.Filled.Bolt)
            ChoiceRow("IP version", IpMode.entries, e.ipMode, { it.label }, { v -> u { it.copy(ipMode = v) } }, Icons.Filled.Public)
        }

        SettingsSection("TUN") {
            ChoiceRow("Network stack", TunStack.entries, e.stack, { it.label }, { v -> u { it.copy(stack = v) } }, Icons.Filled.Layers)
            TextRow("MTU", e.mtu.toString(), { v -> v.toIntOrNull()?.let { n -> u { it.copy(mtu = n) } } },
                Icons.Filled.SettingsEthernet, numeric = true, hint = "1280 – 9000 (default 9000)",
                validate = { if (it.toIntOrNull() in 1280..65535) null else "1280 – 65535" })
            SwitchRow("IPv6 in tunnel", e.effectiveTunIpv6, { v -> u { it.copy(ipv6Tunnel = v) } },
                when (e.ipMode) {
                    IpMode.IPV4_ONLY -> "Off while IP version is IPv4 only"
                    IpMode.PREFER_IPV6, IpMode.IPV6_ONLY -> "Always on when IP version prefers IPv6"
                    IpMode.PREFER_IPV4 -> "Route IPv6 traffic through the VPN (off: apps use IPv4)"
                },
                Icons.Filled.Hub, enabled = e.ipMode == IpMode.PREFER_IPV4)
        }

        SettingsSection("Local proxy") {
            SwitchRow("Mixed SOCKS5/HTTP inbound", e.mixedInbound, { v -> u { it.copy(mixedInbound = v) } },
                "Expose a local proxy for other apps / devices", Icons.Filled.SettingsInputComponent)
            TextRow("Port", e.mixedPort.toString(), { v -> v.toIntOrNull()?.let { n -> u { it.copy(mixedPort = n) } } },
                Icons.Filled.Numbers, enabled = e.mixedInbound, numeric = true,
                validate = { if (it.toIntOrNull() in 1025..65535) null else "1025 – 65535" })
            SwitchRow("Allow LAN connections", e.allowLan, { v -> u { it.copy(allowLan = v) } },
                "Listen on 0.0.0.0 so other devices on your Wi-Fi can use it", Icons.Filled.Wifi, enabled = e.mixedInbound)
        }

        SettingsSection("Testing & smart connect") {
            TextRow("Test URL", e.urlTestUrl, { v -> u { it.copy(urlTestUrl = v.ifBlank { EngineSettings.DEFAULT_TEST_URL }) } },
                Icons.Filled.Link, validate = { if (it.startsWith("https://")) null else "Must start with https://" })
            ChoiceRow("Smart connect: how to pick", com.judgementray.app.core.model.SmartStrategy.entries, e.smartStrategy, { it.label },
                { v -> u { it.copy(smartStrategy = v) } }, Icons.Filled.Bolt)
            ChoiceRow("Smart connect: how to pick", com.judgementray.app.core.model.SmartStrategy.entries, e.smartStrategy, { it.label },
                { v -> u { it.copy(smartStrategy = v) } }, Icons.Filled.Bolt)
            TextRow("Auto-test interval (minutes)", e.urlTestIntervalMin.toString(),
                { v -> v.toIntOrNull()?.let { n -> u { it.copy(urlTestIntervalMin = n) } } },
                Icons.Filled.Timer, numeric = true, validate = { if (it.toIntOrNull() in 1..60) null else "1 – 60" })
            TextRow("Switch tolerance (ms)", e.urlTestTolerance.toString(),
                { v -> v.toIntOrNull()?.let { n -> u { it.copy(urlTestTolerance = n) } } },
                Icons.Filled.Speed, numeric = true, validate = { if (it.toIntOrNull() in 0..2000) null else "0 – 2000" })
        }

        SettingsSection("Subscriptions") {
            ChoiceRow("Auto-update", SUB_INTERVALS, subHours, { if (it == 0) "Off" else if (it == 1) "Every hour" else "Every $it hours" },
                { viewModel.setSubscriptionHours(it) }, Icons.Filled.Update)
        }

        SettingsSection("App") {
            ChoiceRow("Theme", ThemeMode.entries, theme,
                { when (it) { ThemeMode.SYSTEM -> "Follow system"; ThemeMode.LIGHT -> "Light"; ThemeMode.DARK -> "Dark" } },
                { viewModel.setTheme(it) }, Icons.Filled.DarkMode)
            SettingRow("Backup & restore", "Export or import servers and settings as JSON", Icons.Filled.Backup, onClick = onOpenBackup)
            ChoiceRow("Log level", EngineSettings.LOG_LEVELS, e.logLevel, { it }, { v -> u { it.copy(logLevel = v) } }, Icons.Filled.BugReport)
            SettingRow("Logs", "Live sing-box core log", Icons.AutoMirrored.Filled.Article, onClick = onOpenLogs)
            SettingRow("Reset network settings", "Restore recommended defaults (keeps servers & app list)", Icons.Filled.RestartAlt,
                onClick = { u { EngineSettings(perAppMode = it.perAppMode, perAppPackages = it.perAppPackages) } })
            SettingRow("Version", "Judgement Ray ${appVersion()} · sing-box ${coreVersion()}", Icons.Filled.Info)
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun appVersion(): String {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    return remember { runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "?" }
}

private fun coreVersion(): String = runCatching { io.nekohasekai.libbox.Libbox.version() }.getOrDefault("1.12")
