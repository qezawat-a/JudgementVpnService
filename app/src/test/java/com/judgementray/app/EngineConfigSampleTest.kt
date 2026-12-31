package com.judgementray.app

import com.judgementray.app.core.converter.GeneratorOptions
import com.judgementray.app.core.converter.SingBoxGenerator
import com.judgementray.app.core.parser.UriParser
import org.junit.Test
import java.io.File

/**
 * Writes real engine configs to build/singbox-samples/. CI then runs the
 * actual sing-box binary (`sing-box check`) on them, so a config the core
 * would reject can never ship again.
 */
class EngineConfigSampleTest {

    private val links = listOf(
        "vless://11111111-2222-3333-4444-555555555555@[2a06:98c1:3101::6819:6f6c]:443?encryption=none&flow=xtls-rprx-vision&security=reality&type=tcp&sni=www.microsoft.com&fp=firefox&pbk=jNXHt1yRo0vDuchQlIP6Z0ZvjT3KtzVI-T4E7RoLJS0&sid=ab#Cloady",
        "vless://11111111-2222-3333-4444-555555555555@104.16.1.1:443?security=tls&type=ws&host=a.example.com&path=%2Fws&sni=a.example.com#Cloady",
        "trojan://pw@origin.example.com:443?security=tls&type=grpc&serviceName=grpc&sni=cdn.example.com#Trojan",
        "ss://YWVzLTEyOC1nY206cGFzcw@1.2.3.4:8388#SS",
        "hy2://pw@h.example.com:443?ports=20000-30000&obfs=salamander&obfs-password=x#HY2",
        "tuic://11111111-2222-3333-4444-555555555555:pw@t.example.com:443?congestion_control=bbr#TUIC",
        "wg://YNXtAzepDqRv9H52osJVDQnznT5AM11eCK3ESpwSt04%3D@162.159.1.1:51820?publickey=Z1XXLsKYkYxuiYjJIkRvtIKFepCYHTgON%2BGwPq7SOV4%3D&address=172.16.0.2%2F32&reserved=1,2,3#WARP",
    )

    @Test
    fun `write sing-box engine samples`() {
        val profiles = links.map(UriParser::parse)
        val dir = File("build/singbox-samples").apply { mkdirs() }
        File(dir, "smart.json").writeText(
            SingBoxGenerator.generate(
                profiles,
                GeneratorOptions(tunEnabled = true, clashApiPort = 23456, clashApiSecret = "s", tlsFragment = true),
            )
        )
        File(dir, "manual.json").writeText(
            SingBoxGenerator.generate(
                profiles,
                GeneratorOptions(tunEnabled = true, preferredProfileId = profiles[2].id),
            )
        )
        File(dir, "socks.json").writeText(SingBoxGenerator.generate(profiles, GeneratorOptions()))
    }
}
