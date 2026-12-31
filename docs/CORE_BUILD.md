# Building the native cores (gomobile)

The Kotlin layer talks to native cores only through
`vpn/CoreBridge.kt`. Two engines are supported; **one runs at a time**
(both want the TUN fd). sing-box is the default/recommended engine.

**CI builds the core for you:** `.github/actions/libbox` runs
`scripts/build-libbox.sh`, which compiles sing-box **v1.12.25**
(`experimental/libbox`) with SagerNet's gomobile fork (v0.1.8) for
arm, arm64 and x86_64 into `app/libs/libbox.aar`, and caches it per version.
Locally, install Go 1.24, JDK 17, Android SDK + NDK 28, then run
`./scripts/build-libbox.sh` once before building.

## Prerequisites

- Go 1.22+, `gomobile` (`go install golang.org/x/mobile/cmd/gomobile@latest`,
  then `gomobile init`)
- Android NDK (matching the SDK used by Gradle), JDK 17
- Pin core versions; never build from a moving `main`.

## sing-box → libbox.aar (preferred)

```bash
git clone https://github.com/SagerNet/sing-box.git
cd sing-box && git checkout v1.10.7   # pin a known-good release
export ANDROID_NDK_HOME=$HOME/Android/Sdk/ndk/<ver>
gomobile bind -target=android -androidapi 26 -ldflags='-s -w' \
  -tags='with_gvisor,with_quic,with_wireguard,with_utls,with_clash_api' \
  -o ../../judgement_ray/app/libs/libbox.aar ./experimental/libbox
```

Then in `app/build.gradle.kts` uncomment:

```kotlin
implementation(files("libs/libbox.aar"))
```

and wire `SingBoxBridge.start()` to `io.nekohasekai.libbox` (the platform
interface must return the `VpnService` TUN fd — see the comment in
`CoreBridge.kt`). sing-box's own TUN inbound does routing/DNS/sniffing
internally, which is why `GeneratorOptions.tunEnabled = true` is used for
the engine config.

## Xray-core → libv2ray.aar (alternative engine)

Xray has no first-class Android TUN inbound; v2rayNG-style clients pair the
core with a `tun2socks` fd pump. Build via a gomobile wrapper module around
`github.com/xtls/xray-core` exposing `StartService(configJSON)` /
`StopService()` / traffic stats (the v2rayNG `Libv2Ray` module is the
reference shape), then:

```kotlin
implementation(files("libs/libv2ray.aar"))
```

Use this engine when you need Xray-only features (notably the
**Patterniha/TLS Fragment** chained `freedom` outbound emitted by
`XrayJsonGenerator`). sing-box and Mihomo have no fragment outbound.

## Protocol → engine matrix

| Protocol | sing-box | Xray-core |
|---|:---:|:---:|
| VLESS (Reality/Vision/XHTTP/WS/gRPC/TCP) | ✓ | ✓ |
| Trojan (WS/gRPC/TCP) | ✓ | ✓ |
| VMess / Shadowsocks | ✓ | ✓ |
| WireGuard (incl. WARP params) | ✓ (endpoint) | ✓ |
| Hysteria2, TUIC | ✓ | ✗ (generator throws) |
| TLS Fragment (Patterniha) | ✗ | ✓ |
| Mux (smux / Xray mux) | ✓ multiplex | ✓ mux |

## ProGuard

`app/proguard-rules.pro` already keeps `io.sagernet.libbox.**` /
libv2ray JNI classes un-obfuscated.
