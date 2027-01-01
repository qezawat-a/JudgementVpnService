package com.judgementray.app

import com.judgementray.app.core.converter.GeneratorOptions
import com.judgementray.app.core.converter.SingBoxGenerator
import com.judgementray.app.core.model.*
import com.judgementray.app.core.parser.SubscriptionParser
import com.judgementray.app.core.parser.UriParser
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Writes real engine configs to build/singbox-samples/. CI then runs the
 * actual sing-box binary (`sing-box check`) on them, so a config the core
 * would reject can never ship. Every protocol and every Settings option
 * combination that changes the JSON shape gets a sample here.
 */
class EngineConfigSampleTest {

    private val links = listOf(
        "vless://11111111-2222-3333-4444-555555555555@[2a06:98c1:3101::6819:6f6c]:443?encryption=none&flow=xtls-rprx-vision&security=reality&type=tcp&sni=www.microsoft.com&fp=firefox&pbk=jNXHt1yRo0vDuchQlIP6Z0ZvjT3KtzVI-T4E7RoLJS0&sid=ab#Cloady",
        "vless://11111111-2222-3333-4444-555555555555@104.16.1.1:443?security=tls&type=ws&host=a.example.com&path=%2Fws%3Fed%3D2048&sni=a.example.com&fp=ios#Cloady",
        "vless://11111111-2222-3333-4444-555555555555@h2.example.com:443?security=tls&type=http&host=h2.example.com&path=%2Fh2&fp=randomized#H2",
        "vless://11111111-2222-3333-4444-555555555555@hu.example.com:80?security=none&type=httpupgrade&host=hu.example.com&path=%2Fup#HU",
        "trojan://pw@origin.example.com:443?security=tls&type=grpc&serviceName=grpc&sni=cdn.example.com#Trojan",
        "vmess://" + java.util.Base64.getEncoder().encodeToString(
            """{"v":"2","ps":"VM","add":"vm.example.com","port":"443","id":"11111111-2222-3333-4444-555555555555","aid":"0","scy":"auto","net":"ws","host":"vm.example.com","path":"/vm","tls":"tls","sni":"vm.example.com"}""".toByteArray()
        ),
        "ss://YWVzLTEyOC1nY206cGFzcw@1.2.3.4:8388#SS",
        "hy2://pw@h.example.com:443?ports=20000-30000&obfs=salamander&obfs-password=x#HY2",
        "tuic://11111111-2222-3333-4444-555555555555:pw@t.example.com:443?congestion_control=bbr#TUIC",
        "wg://YNXtAzepDqRv9H52osJVDQnznT5AM11eCK3ESpwSt04%3D@162.159.1.1:51820?publickey=Z1XXLsKYkYxuiYjJIkRvtIKFepCYHTgON%2BGwPq7SOV4%3D&address=172.16.0.2%2F32&reserved=1,2,3#WARP",
        "socks://dXNlcjpwYXNz@5.6.7.8:1080#SOCKS",
        "socks5://alice:secret@socks.example.com:1081#SOCKS5",
        "http://bob:pw@8.8.4.4:8080#HTTP",
        "https://carol:pw@proxy.example.com:443#HTTPS",
        "ssh://root:pw@9.9.9.9:22#SSH",
    )

    private val wgConf = """
        [Interface]
        PrivateKey = YNXtAzepDqRv9H52osJVDQnznT5AM11eCK3ESpwSt04=
        Address = 172.16.0.2/32, 2606:4700:110:8a36::2/128
        DNS = 1.1.1.1
        MTU = 1280
        [Peer]
        PublicKey = Z1XXLsKYkYxuiYjJIkRvtIKFepCYHTgON+GwPq7SOV4=
        AllowedIPs = 0.0.0.0/0, ::/0
        Endpoint = engage.cloudflareclient.com:2408
    """.trimIndent()

    private val sshKey = ServerProfile(
        name = "SSH key", protocol = Protocol.SSH, address = "ssh.example.com", port = 2222,
        username = "ubuntu",
        ssh = SshParams(
            // Throwaway test key (unencrypted ed25519), only for `sing-box check`.
            privateKey = "-----BEGIN OPENSSH PRIVATE KEY-----\nb3BlbnNzaC1rZXktdjEAAAAABG5vbmUAAAAEbm9uZQAAAAAAAAABAAAAMwAAAAtz\nc2gtZWQyNTUxOQAAACD7f8Mbp76PlhWVziGtU826gL+o3ulF9QHDzpFh2FGxUgAA\nAIjD/7ZJw/+2SQAAAAtzc2gtZWQyNTUxOQAAACD7f8Mbp76PlhWVziGtU826gL+o\n3ulF9QHDzpFh2FGxUgAAAEBnzcUhW9s/o0aT35v0YWUlKs72cx4AZfK8b6TOBcol\nl/t/wxunvo+WFZXOIa1TzbqAv6je6UX1AcPOkWHYUbFSAAAAAAECAwQF\n-----END OPENSSH PRIVATE KEY-----\n",
            hostKeys = listOf("ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIOMqqnkVzrm0SdG6UOoqKLsabgH5C9okWi0dh2l9GKJl"),
        ),
        mux = MuxSettings(enabled = false),
    )

    private fun profiles(): List<ServerProfile> =
        links.map(UriParser::parse) + SubscriptionParser.parse(wgConf).profiles + sshKey +
            UriParser.parse("trojan://pw@mux.example.com:443?security=tls#MuxTrojan")
                .copy(mux = MuxSettings(enabled = true, protocol = "yamux", concurrency = 2, padding = true))

    private fun write(name: String, profiles: List<ServerProfile>, options: GeneratorOptions) {
        val dir = File("build/singbox-samples").apply { mkdirs() }
        File(dir, "$name.json").writeText(SingBoxGenerator.generate(profiles, options))
    }

    @Test
    fun `write sing-box engine samples`() {
        val ps = profiles()
        assertTrue(ps.any { it.protocol == Protocol.SOCKS })
        assertTrue(ps.any { it.protocol == Protocol.HTTP })
        assertTrue(ps.count { it.protocol == Protocol.SSH } == 2)
        assertTrue(ps.count { it.protocol == Protocol.WIREGUARD } == 2)
        val base = GeneratorOptions(tunEnabled = true, clashApiPort = 23456, clashApiSecret = "s", cacheFile = true)

        write("smart", ps, base)
        write("manual", ps, base.copy(preferredProfileId = ps[4].id))
        write("smart-speed", ps, base.copy(speedTestPort = 34567))
        write("smart-rr", ps, base.copy(speedTestPort = 34567, engine = EngineSettings(smartStrategy = SmartStrategy.ROUND_ROBIN, mixedInbound = true)))
        write("socks", ps, GeneratorOptions())
        write("mixed-only", ps, GeneratorOptions(engine = EngineSettings(mixedInbound = true, mixedPort = 2080, allowLan = true)))

        // TUN stacks
        TunStack.entries.forEach { st ->
            write("stack-${st.value}", ps, base.copy(engine = EngineSettings(stack = st, mtu = 1500)))
        }
        // IP modes (+ TUN IPv6 off)
        IpMode.entries.forEach { m ->
            write("ip-${m.strategy}", ps, base.copy(engine = EngineSettings(ipMode = m, ipv6Tunnel = m != IpMode.PREFER_IPV4)))
        }
        // FakeIP, with and without IPv6
        write("fakeip", ps, base.copy(engine = EngineSettings(fakeIp = true)))
        write("fakeip-v4", ps, base.copy(engine = EngineSettings(fakeIp = true, ipMode = IpMode.IPV4_ONLY)))
        // Split routing: bypass Iran with each rule-set source, LAN off
        write("iran-remote", ps, base.copy(engine = EngineSettings(bypassIran = true, iranRuleSetSource = RuleSetSource.REMOTE)))
        // LOCAL: CI downloads the real .srs files to this path (relative to the repo root) before `sing-box check`.
        write("iran-local", ps, base.copy(engine = EngineSettings(
            bypassIran = true, iranRuleSetSource = RuleSetSource.LOCAL,
            iranGeoipPath = "app/build/singbox-samples/rules/geoip-ir.srs",
            iranGeositePath = "app/build/singbox-samples/rules/geosite-ir.srs",
        )))
        write("iran-none", ps, base.copy(engine = EngineSettings(bypassIran = true, iranRuleSetSource = RuleSetSource.NONE, bypassLan = false)))
        write("iran-fakeip", ps, base.copy(engine = EngineSettings(bypassIran = true, fakeIp = true)))
        // Per-app split tunneling
        write("perapp-include", ps, base.copy(engine = EngineSettings(perAppMode = PerAppMode.PROXY_SELECTED, perAppPackages = setOf("org.telegram.messenger", "com.android.chrome"))))
        write("perapp-exclude", ps, base.copy(engine = EngineSettings(perAppMode = PerAppMode.BYPASS_SELECTED, perAppPackages = setOf("ir.mci.ecareapp"))))
        // Local proxy alongside the TUN
        write("tun-mixed", ps, base.copy(engine = EngineSettings(mixedInbound = true, allowLan = true)))
        // DNS server formats
        listOf(
            "dns-doh-domain" to EngineSettings(remoteDns = "https://dns.google/dns-query", directDns = "1.1.1.1"),
            "dns-dot" to EngineSettings(remoteDns = "tls://1.1.1.1", directDns = "8.8.8.8:53"),
            "dns-quic" to EngineSettings(remoteDns = "quic://dns.adguard-dns.com", directDns = "tcp://9.9.9.9"),
            "dns-h3" to EngineSettings(remoteDns = "h3://dns.cloudflare.com/dns-query", directDns = "https://223.5.5.5/dns-query"),
            "dns-udp" to EngineSettings(remoteDns = "8.8.8.8", directDns = "local"),
            "dns-v6" to EngineSettings(remoteDns = "https://[2606:4700:4700::1111]/dns-query", directDns = "[2001:4860:4860::8888]:53"),
        ).forEach { (n, e) -> write(n, ps, base.copy(engine = e)) }
        // Mux default, fragment off, sniff off, debug log, custom urltest
        write("mux-default", ps, base.copy(engine = EngineSettings(muxDefault = true, muxProtocol = "h2mux", muxMaxConnections = 8)))
        write("tuning", ps, base.copy(engine = EngineSettings(tlsFragment = false, sniffing = false, logLevel = "debug", urlTestUrl = "https://cp.cloudflare.com/", urlTestIntervalMin = 10, urlTestTolerance = 150)))

        // Real-delay test config (no inbounds, Clash API only)
        val (delay, tags) = SingBoxGenerator.generateDelayTest(ps, EngineSettings(), 34567, "t")
        assertTrue(tags.size == ps.size)
        File("build/singbox-samples/delay-test.json").writeText(delay)
    }
}
