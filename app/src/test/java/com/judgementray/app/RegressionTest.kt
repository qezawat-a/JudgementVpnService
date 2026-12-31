package com.judgementray.app

import com.judgementray.app.core.converter.GeneratorOptions
import com.judgementray.app.core.converter.SingBoxGenerator
import com.judgementray.app.core.converter.XrayJsonGenerator
import com.judgementray.app.core.model.Protocol
import com.judgementray.app.core.parser.UriParser
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/** Regression tests for the code-review fixes. */
class RegressionTest {

    private fun vless(host: String, name: String) = UriParser.parse(
        "vless://11111111-2222-3333-4444-555555555555@$host:443?security=tls&sni=$host#$name"
    )

    @Test
    fun `duplicate remarks get unique outbound tags in sing-box`() {
        val json = SingBoxGenerator.generate(
            listOf(vless("a.example.com", "Node"), vless("b.example.com", "Node")),
            GeneratorOptions(tunEnabled = true),
        )
        val tags = Json.parseToJsonElement(json).jsonObject["outbounds"]!!.jsonArray
            .map { it.jsonObject["tag"]!!.jsonPrimitive.content }
        assertEquals(tags.size, tags.toSet().size)
        assertTrue("Node" in tags && "Node (2)" in tags)
    }

    @Test
    fun `xray emits a single fragment outbound for many profiles`() {
        val json = XrayJsonGenerator.generate(
            listOf(vless("a.example.com", "A"), vless("b.example.com", "B")),
            GeneratorOptions(patternihaMask = true),
        )
        val tags = Json.parseToJsonElement(json).jsonObject["outbounds"]!!.jsonArray
            .map { it.jsonObject["tag"]!!.jsonPrimitive.content }
        assertEquals(1, tags.count { it == "fragment" })
        assertEquals(tags.size, tags.toSet().size)
    }

    @Test
    fun `shadowsocks SIP002 plain userinfo with plugin keeps port`() {
        val p = UriParser.parse(
            "ss://2022-blake3-aes-128-gcm:c2VjcmV0c2VjcmV0MTIzNA%3D%3D@1.2.3.4:8443/?plugin=v2ray-plugin#SS"
        )
        assertEquals(Protocol.SHADOWSOCKS, p.protocol)
        assertEquals("2022-blake3-aes-128-gcm", p.method)
        assertEquals("c2VjcmV0c2VjcmV0MTIzNA==", p.secret)
        assertEquals("1.2.3.4", p.address)
        assertEquals(8443, p.port)
    }

    @Test
    fun `wireguard localAddress is not leaked into extra params`() {
        val p = UriParser.parse(
            "wg://PRIV@162.159.1.1:51820?publickey=PEER&localAddress=172.16.0.2%2F32#WARP"
        )
        assertFalse(p.wireGuard!!.extra.keys.any { it.equals("localAddress", true) })
    }

    @Test
    fun `hysteria2 dash port range becomes colon for sing-box`() {
        val p = UriParser.parse("hy2://pw@h.example.com:443?ports=20000-30000#H")
        val json = SingBoxGenerator.generate(listOf(p), GeneratorOptions(tunEnabled = true))
        assertTrue(json.contains("20000:30000"))
    }

    @Test
    fun `engine config hijacks dns, has no legacy block outbound and smart default`() {
        val json = SingBoxGenerator.generate(
            listOf(vless("a.example.com", "A"), vless("b.example.com", "B")),
            GeneratorOptions(tunEnabled = true, clashApiPort = 23456, clashApiSecret = "s"),
        )
        val root = Json.parseToJsonElement(json).jsonObject
        val rules = root["route"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
        assertTrue(rules.any { it["action"]?.jsonPrimitive?.content == "hijack-dns" })
        val outbounds = root["outbounds"]!!.jsonArray.map { it.jsonObject }
        assertFalse(outbounds.any { it["type"]?.jsonPrimitive?.content == "block" })
        val selector = outbounds.first { it["type"]?.jsonPrimitive?.content == "selector" }
        assertEquals("⚡ Auto", selector["default"]!!.jsonPrimitive.content)
        assertTrue(json.contains("127.0.0.1:23456"))
    }

    @Test
    fun `manual mode starts the selector on the chosen server`() {
        val a = vless("a.example.com", "A"); val b = vless("b.example.com", "B")
        val json = SingBoxGenerator.generate(
            listOf(a, b), GeneratorOptions(tunEnabled = true, preferredProfileId = b.id),
        )
        val selector = Json.parseToJsonElement(json).jsonObject["outbounds"]!!.jsonArray
            .map { it.jsonObject }.first { it["type"]?.jsonPrimitive?.content == "selector" }
        assertEquals("B", selector["default"]!!.jsonPrimitive.content)
    }
}
