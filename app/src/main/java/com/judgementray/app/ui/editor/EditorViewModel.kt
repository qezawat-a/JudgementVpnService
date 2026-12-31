package com.judgementray.app.ui.editor

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.judgementray.app.core.model.*
import com.judgementray.app.core.parser.SubscriptionParser
import com.judgementray.app.core.parser.UriParser
import com.judgementray.app.data.local.ProfileDao
import com.judgementray.app.data.local.SubscriptionDao
import com.judgementray.app.data.local.toEntity
import com.judgementray.app.data.local.toGroup
import com.judgementray.app.data.local.toProfile
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Manual create / edit of one server. The draft is a plain [ServerProfile];
 * protocol-specific sub-objects (WireGuard, Hysteria2, TUIC, SSH) are created
 * on demand when the protocol changes.
 */
@HiltViewModel
class EditorViewModel @Inject constructor(
    savedState: SavedStateHandle,
    private val profileDao: ProfileDao,
    subscriptionDao: SubscriptionDao,
) : ViewModel() {

    private val profileId: String? = savedState.get<String>("id")?.takeIf { it.isNotBlank() }
    private val initialGroup: String? = savedState.get<String>("group")?.takeIf { it.isNotBlank() }

    val isNew: Boolean = profileId == null
    var draft by mutableStateOf(
        ServerProfile(name = "", protocol = Protocol.VLESS, address = "", port = 443, subscriptionId = initialGroup)
    )
        private set
    var loaded by mutableStateOf(isNew)
        private set
    var error by mutableStateOf<String?>(null)

    val groups: StateFlow<List<SubscriptionGroup>> = subscriptionDao.observeAll()
        .map { list -> list.map { it.toGroup() } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    init {
        if (profileId != null) viewModelScope.launch {
            profileDao.byId(profileId)?.toProfile()?.let { draft = it }
            loaded = true
        }
    }

    fun update(transform: (ServerProfile) -> ServerProfile) { draft = transform(draft); error = null }

    /** Switching protocol fills sensible defaults for the new one. */
    fun setProtocol(p: Protocol) = update { d ->
        val port = when (p) {
            Protocol.SSH -> 22; Protocol.SOCKS -> 1080; Protocol.HTTP -> 8080
            Protocol.WIREGUARD -> 51820; Protocol.SHADOWSOCKS -> 8388
            else -> if (d.port in listOf(22, 1080, 8080, 51820, 8388)) 443 else d.port
        }
        d.copy(
            protocol = p,
            port = port,
            security = when (p) {
                Protocol.TROJAN, Protocol.HYSTERIA2, Protocol.TUIC -> Security.TLS
                Protocol.VLESS, Protocol.VMESS -> d.security.takeIf { p == Protocol.VLESS || it != Security.REALITY } ?: Security.TLS
                Protocol.HTTP -> if (d.security == Security.REALITY) Security.NONE else d.security
                else -> Security.NONE
            },
            transport = if (p.supportsTransport) d.transport else Transport.TCP,
            method = when (p) {
                Protocol.SHADOWSOCKS -> d.method.takeIf { it in SS_METHODS } ?: "aes-128-gcm"
                Protocol.VMESS -> d.method.takeIf { it in VMESS_SECURITY } ?: "auto"
                else -> ""
            },
            flow = if (p == Protocol.VLESS) d.flow else null,
            wireGuard = if (p == Protocol.WIREGUARD) d.wireGuard ?: WireGuardParams() else d.wireGuard,
            hysteria2 = if (p == Protocol.HYSTERIA2) d.hysteria2 ?: Hysteria2Params() else d.hysteria2,
            tuic = if (p == Protocol.TUIC) d.tuic ?: TuicParams() else d.tuic,
            ssh = if (p == Protocol.SSH) d.ssh ?: SshParams() else d.ssh,
            alpn = if ((p == Protocol.HYSTERIA2 || p == Protocol.TUIC) && d.alpn.isEmpty()) listOf("h3") else d.alpn,
        )
    }

    /** Fill the form from a pasted share link (keeps id and group). */
    fun fillFromLink(text: String): Boolean {
        val parsed = SubscriptionParser.parse(text.trim()).profiles.firstOrNull() ?: return false
        draft = parsed.copy(id = draft.id, subscriptionId = draft.subscriptionId, latencyMs = null)
        return true
    }

    fun shareLink(): String = runCatching { UriParser.toUri(draft) }.getOrDefault("")

    private fun validate(d: ServerProfile): String? {
        if (d.address.isBlank()) return "Server address is required"
        if (d.address.any { it.isWhitespace() }) return "Server address must not contain spaces"
        if (d.port !in 1..65535) return "Port must be 1 – 65535"
        when (d.protocol) {
            Protocol.VLESS, Protocol.VMESS -> if (d.secret.isBlank()) return "UUID is required"
            Protocol.TROJAN, Protocol.HYSTERIA2 -> if (d.secret.isBlank()) return "Password is required"
            Protocol.SHADOWSOCKS -> if (d.secret.isBlank()) return "Password is required"
            Protocol.TUIC -> if (d.uuid.isBlank()) return "UUID is required"
            Protocol.WIREGUARD -> {
                val w = d.wireGuard ?: return "WireGuard keys are required"
                if (w.privateKey.isBlank() || w.peerPublicKey.isBlank()) return "Private key and peer public key are required"
                if (w.localAddresses.isEmpty()) return "At least one local address is required"
            }
            Protocol.SSH -> if (d.secret.isBlank() && d.ssh?.privateKey.isNullOrBlank()) return "Password or private key is required"
            Protocol.SOCKS, Protocol.HTTP -> Unit
        }
        if (d.security == Security.REALITY && d.realityPublicKey.isNullOrBlank()) return "Reality public key is required"
        return null
    }

    fun save(onDone: () -> Unit) {
        val d = draft.copy(
            name = draft.name.trim().ifBlank { "${draft.protocol.label} ${draft.address}" },
            address = draft.address.trim().removePrefix("[").removeSuffix("]"),
        )
        validate(d)?.let { error = it; return }
        viewModelScope.launch {
            profileDao.upsert(d.toEntity())
            onDone()
        }
    }

    companion object {
        val SS_METHODS = listOf(
            "aes-128-gcm", "aes-256-gcm", "chacha20-ietf-poly1305", "xchacha20-ietf-poly1305",
            "2022-blake3-aes-128-gcm", "2022-blake3-aes-256-gcm", "2022-blake3-chacha20-poly1305", "none",
        )
        val VMESS_SECURITY = listOf("auto", "aes-128-gcm", "chacha20-poly1305", "none", "zero")
        val FLOWS = listOf("", "xtls-rprx-vision")
        val TUIC_CC = listOf("bbr", "cubic", "new_reno")
        val TUIC_UDP = listOf("native", "quic")
    }
}
