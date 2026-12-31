package com.judgementray.app

import com.judgementray.app.core.converter.GeneratorOptions
import com.judgementray.app.core.model.*
import com.judgementray.app.core.parser.SubscriptionParser
import com.judgementray.app.core.parser.UriParser
import org.junit.Assert.*
import org.junit.Test

class UriParserTest {

    @Test
    fun `vless reality vision parses`() {
        val p = UriParser.parse(
            "vless://11111111-2222-3333-4444-555555555555@example.com:443" +
                "?encryption=none&flow=xtls-rprx-vision&security=reality&type=tcp" +
                "&sni=www.microsoft.com&fp=chrome&pbk=PUBKEY&sid=ab12#Reality%20NL"
        )
        assertEquals(Protocol.VLESS, p.protocol)
        assertEquals("example.com", p.address)
        assertEquals(443, p.port)
        assertEquals("Reality NL", p.name)
        assertEquals(Security.REALITY, p.security)
        assertEquals("xtls-rprx-vision", p.flow)
        assertEquals("PUBKEY", p.realityPublicKey)
        assertEquals("ab12", p.realityShortId)
    }

    @Test
    fun `trojan ws with cloudflare host parses and round-trips overrides`() {
        val p = UriParser.parse(
            "trojan://secret@origin.example.com:443?security=tls&type=ws" +
                "&host=cdn.example.com&path=%2Fws%3Fed%3D2048&sni=cdn.example.com#CF"
        )
        assertEquals(Transport.WS, p.transport)
        assertEquals("/ws?ed=2048", p.path)
        val overridden = p.withOverrides(cf = CloudflareOverride(address = "104.16.0.1"))
        assertEquals("104.16.0.1", overridden.effectiveAddress)
        assertEquals("origin.example.com", overridden.address) // original preserved
        assertEquals("cdn.example.com", overridden.effectiveSni)
        assertTrue(UriParser.toUri(overridden).startsWith("trojan://"))
    }

    @Test
    fun `wireguard parses keys and addresses`() {
        val p = UriParser.parse(
            "wg://PRIVATEKEY==@162.159.1.1:51820?publickey=PUBKEY==&address=172.16.0.2%2F32%2Cfd00%3A%3A2%2F128&mtu=1280#WARP"
        )
        assertEquals(Protocol.WIREGUARD, p.protocol)
        assertEquals("PRIVATEKEY==", p.wireGuard!!.privateKey)
        assertEquals("PUBKEY==", p.wireGuard!!.peerPublicKey)
        assertEquals(listOf("172.16.0.2/32", "fd00::2/128"), p.wireGuard!!.localAddresses)
    }

    @Test
    fun `hysteria2 and tuic parse`() {
        val hy = UriParser.parse("hy2://pass@hy.example.com:443?sni=hy.example.com&obfs=salamander&obfs-password=ob1&upmbps=50#Hy2")
        assertEquals(Protocol.HYSTERIA2, hy.protocol)
        assertEquals("ob1", hy.hysteria2!!.obfsPassword)
        assertEquals(50, hy.hysteria2!!.upMbps)

        val tu = UriParser.parse("tuic://11111111-2222-3333-4444-555555555555:pw@tu.example.com:443?sni=tu.example.com&congestion_control=bbr#Tuic")
        assertEquals(Protocol.TUIC, tu.protocol)
        assertEquals("11111111-2222-3333-4444-555555555555", tu.uuid)
        assertEquals("pw", tu.secret)
    }

    @Test
    fun `vmess base64 json parses`() {
        val json = """{"v":"2","ps":"VMess NL","add":"vm.example.com","port":"443",""" +
            """"id":"11111111-2222-3333-4444-555555555555","aid":0,"net":"ws","host":"cdn.example.com","path":"/vm","tls":"tls"}"""
        val b64 = java.util.Base64.getEncoder().encodeToString(json.toByteArray())
        val p = UriParser.parse("vmess://$b64")
        assertEquals("vm.example.com", p.address)
        assertEquals(Transport.WS, p.transport)
        assertEquals(Security.TLS, p.security)
    }

    @Test
    fun `subscription userinfo header parses`() {
        val info = SubscriptionParser.parseUserInfo("upload=100; download=200; total=1000; expire=1893456000")
        assertNotNull(info)
        assertEquals(300, info!!.usedBytes)
        assertEquals(700, info.remainingBytes)
        assertEquals(1893456000L, info.expireEpochSec)
    }

    @Test
    fun `base64 subscription body parses all lines`() {
        val body = "vless://11111111-2222-3333-4444-555555555555@a.example.com:443?security=tls# A\n" +
            "trojan://pw@b.example.com:443# B\nnot-a-link\n"
        val encoded = java.util.Base64.getEncoder().encodeToString(body.toByteArray())
        val result = SubscriptionParser.parse(encoded, subscriptionId = "sub-1")
        assertEquals(2, result.profiles.size)
        assertTrue(result.wasBase64)
        assertEquals("sub-1", result.profiles[0].subscriptionId)
    }

    @Test
    fun `patterniha options enable fragment on effective profile`() {
        val p = UriParser.parse("vless://11111111-2222-3333-4444-555555555555@a.example.com:443?security=tls#A")
        val opts = GeneratorOptions(patternihaMask = true)
        assertTrue(opts.effective(p).fragment.enabled)
        assertFalse(p.fragment.enabled)
    }

    @Test
    fun `socks ssh and http proxy links parse`() {
        val s1 = UriParser.parse("socks://dXNlcjpwYXNz@5.6.7.8:1080#S1")
        assertEquals(Protocol.SOCKS, s1.protocol); assertEquals("user", s1.username); assertEquals("pass", s1.secret)
        val s2 = UriParser.parse("socks5://alice:p%40ss@h.example.com:1081")
        assertEquals("alice", s2.username); assertEquals("p@ss", s2.secret); assertEquals(1081, s2.port)
        val noAuth = UriParser.parse("socks://1.1.1.1:1080#x")
        assertEquals("", noAuth.username)
        val ssh = UriParser.parse("ssh://root:pw@9.9.9.9:2222#SSH")
        assertEquals(Protocol.SSH, ssh.protocol); assertEquals("root", ssh.username); assertEquals("pw", ssh.secret); assertEquals(2222, ssh.port)
        val http = UriParser.parse("http://bob:pw@8.8.4.4:8080#HTTP")
        assertEquals(Protocol.HTTP, http.protocol); assertEquals(Security.NONE, http.security)
        val https = UriParser.parse("https://carol:pw@proxy.example.com:443#HTTPS")
        assertEquals(Security.TLS, https.security)
        // round trips
        listOf(s1, s2, ssh, http, https).forEach { p ->
            val back = UriParser.parse(UriParser.toUri(p))
            assertEquals(p.protocol, back.protocol); assertEquals(p.username, back.username)
            assertEquals(p.secret, back.secret); assertEquals(p.port, back.port)
        }
    }

    @Test
    fun `subscription urls are not mistaken for http proxies`() {
        assertFalse(UriParser.isHttpProxyLink("https://panel.example.com/sub/abc?token=1"))
        assertFalse(UriParser.isHttpProxyLink("https://panel.example.com/api/v1/client/subscribe"))
        assertFalse(UriParser.isHttpProxyLink("https://raw.githubusercontent.com/a/b/main/sub.txt"))
        assertTrue(UriParser.isHttpProxyLink("http://u:p@1.2.3.4:8080"))
        assertTrue(UriParser.isHttpProxyLink("http://1.2.3.4:8080#Office"))
        assertFalse(SubscriptionParser.isShareLink("https://example.com/sub"))
    }

    @Test
    fun `wireguard conf text imports`() {
        val conf = """
            [Interface]
            PrivateKey = cHJpdmF0ZQ==
            Address = 10.0.0.2/32, fd00::2
            MTU = 1420
            [Peer]
            PublicKey = cHVibGlj
            PresharedKey = cHNr
            Endpoint = [2001:db8::1]:51820
            Reserved = 1, 2, 3
        """.trimIndent()
        val r = SubscriptionParser.parse(conf)
        assertEquals(1, r.profiles.size)
        val p = r.profiles[0]
        assertEquals(Protocol.WIREGUARD, p.protocol)
        assertEquals("2001:db8::1", p.address); assertEquals(51820, p.port)
        assertEquals(listOf("10.0.0.2/32", "fd00::2/128"), p.wireGuard!!.localAddresses)
        assertEquals(1420, p.wireGuard!!.mtu); assertEquals("cHNr", p.wireGuard!!.preSharedKey)
        assertEquals(listOf(1, 2, 3), p.wireGuard!!.reserved)
    }
}
