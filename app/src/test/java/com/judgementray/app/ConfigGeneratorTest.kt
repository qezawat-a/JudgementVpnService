package com.judgementray.app

import com.judgementray.app.core.converter.*
import com.judgementray.app.core.model.*
import com.judgementray.app.core.parser.UriParser
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ConfigGeneratorTest {

    private val vless = UriParser.parse(
        "vless://11111111-2222-3333-4444-555555555555@clean.example.com:443" +
            "?encryption=none&flow=xtls-rprx-vision&security=reality&type=tcp" +
            "&sni=www.microsoft.com&fp=firefox&pbk=PUB&sid=ab#Node1"
    )
    private val trojanWs = UriParser.parse(
        "trojan://pw@origin.example.com:443?security=tls&type=ws&host=cdn.example.com&path=%2Fws&sni=cdn.example.com#CFNode"
    )
    private val wg = UriParser.parse(
        "wg://PRIV@162.159.1.1:51820?publickey=PEER&address=172.16.0.2%2F32#WARP"
    )

    @Test
    fun `clash yaml contains proxies groups and dns`() {
        val yaml = ClashYamlGenerator.generate(listOf(vless, trojanWs))
        assertTrue(yaml.contains("type: vless"))
        assertTrue(yaml.contains("type: trojan"))
        assertTrue(yaml.contains("public-key: 'PUB'"))
        assertTrue(yaml.contains("client-fingerprint: firefox"))
        assertTrue(yaml.contains("url-test"))
        assertTrue(yaml.contains("fallback"))
        assertTrue(yaml.contains("nameserver:"))
        assertTrue(yaml.contains("- MATCH,🚀 Proxy"))
    }

    @Test
    fun `clash yaml applies cloudflare clean ip`() {
        val yaml = ClashYamlGenerator.generate(
            listOf(trojanWs),
            GeneratorOptions(cloudflare = CloudflareOverride(address = "104.16.0.1")),
        )
        assertTrue(yaml.contains("server: '104.16.0.1'"))
        assertTrue(yaml.contains("servername: 'cdn.example.com'"))
    }

    @Test
    fun `sing-box json is valid with tun and selector`() {
        val json = SingBoxGenerator.generate(listOf(vless, wg), GeneratorOptions(tunEnabled = true))
        val root = Json.parseToJsonElement(json).jsonObject
        val text = root.toString()
        assertTrue(text.contains("\"type\":\"tun\""))
        assertTrue(text.contains("\"type\":\"selector\""))
        assertTrue(text.contains("\"type\":\"urltest\""))
        assertTrue(text.contains("reality"))
        assertTrue(text.contains("\"type\":\"wireguard\"")) // endpoint
        assertTrue(text.contains("dns.google"))
    }

    @Test
    fun `xray json injects patterniha fragment chain`() {
        val plain = XrayJsonGenerator.generate(listOf(vless))
        assertFalse(plain.contains("fragment"))
        val masked = XrayJsonGenerator.generate(
            listOf(vless),
            GeneratorOptions(patternihaMask = true),
        )
        assertTrue(masked.contains("\"freedom\"")) // pretty JSON has ": " spacing
        assertTrue(masked.contains("tlshello"))
        assertTrue(masked.contains("dialerProxy"))
        assertTrue(masked.contains("100-200"))
    }

    @Test
    fun `xray json rejects hysteria2 instead of emitting invalid outbound`() {
        val hy = UriParser.parse("hy2://pw@hy.example.com:443#Hy")
        assertThrows(IllegalStateException::class.java) {
            XrayJsonGenerator.generate(listOf(hy))
        }
    }

    @Test
    fun `generators require at least one profile`() {
        assertThrows(IllegalArgumentException::class.java) {
            ClashYamlGenerator.generate(emptyList())
        }
    }
}
