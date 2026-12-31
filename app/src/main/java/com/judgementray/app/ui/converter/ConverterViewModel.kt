package com.judgementray.app.ui.converter

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.judgementray.app.core.converter.*
import com.judgementray.app.core.model.CloudflareOverride
import com.judgementray.app.core.model.FragmentSettings
import com.judgementray.app.core.parser.SubscriptionParser
import com.judgementray.app.core.parser.UriParser
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class ExportFormat(val label: String, val fileName: String) {
    CLASH("Clash Meta / Mihomo", "judgement-ray.yaml"),
    SINGBOX("sing-box JSON", "judgement-ray.json"),
    XRAY("Xray JSON", "judgement-ray-xray.json"),
    URI("Share links", "links.txt"),
    SUBSCRIPTION_B64("Base64 subscription", "subscription.txt"),
}

/** Offline converter: links/subscription body in, Clash/sing-box/Xray/URI out. */
@HiltViewModel
class ConverterViewModel @Inject constructor() : ViewModel() {

    var input by mutableStateOf("")
    var format by mutableStateOf(ExportFormat.CLASH)
    var patterniha by mutableStateOf(false)
    var cfAddress by mutableStateOf("")
    var cfSni by mutableStateOf("")
    var cfHost by mutableStateOf("")

    private val _output = MutableStateFlow("")
    val output: StateFlow<String> = _output
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error
    private val _count = MutableStateFlow(0)
    val count: StateFlow<Int> = _count

    fun convert() = viewModelScope.launch(Dispatchers.Default) {
        _error.value = null; _output.value = ""
        runCatching {
            val raw = input
            require(raw.isNotBlank()) { "Paste links or a subscription body first" }
            val parsed = SubscriptionParser.parse(raw)
            require(parsed.profiles.isNotEmpty()) { "No valid profile links found in input" }
            val cf = CloudflareOverride(
                address = cfAddress.trim().ifBlank { null },
                sni = cfSni.trim().ifBlank { null },
                host = cfHost.trim().ifBlank { null },
            )
            val options = GeneratorOptions(
                patternihaMask = patterniha,
                fragment = FragmentSettings(enabled = patterniha),
                cloudflare = cf.takeIf { it.address != null || it.sni != null || it.host != null },
            )
            val effective = parsed.profiles.map(options::effective)
            val plain = GeneratorOptions()
            val result = when (format) {
                ExportFormat.CLASH -> ClashYamlGenerator.generate(effective, plain)
                ExportFormat.SINGBOX -> SingBoxGenerator.generate(effective, GeneratorOptions(tunEnabled = true))
                ExportFormat.XRAY -> XrayJsonGenerator.generate(effective, plain)
                ExportFormat.URI -> effective.joinToString("\n") { UriParser.toUri(it) }
                ExportFormat.SUBSCRIPTION_B64 -> SubscriptionParser.encodeSubscription(effective)
            }
            _count.value = effective.size
            result
        }.onSuccess { _output.value = it }
            .onFailure { _error.value = it.message }
    }
}
