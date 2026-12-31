# Judgement Ray

Native Android VPN/proxy client in Kotlin + Jetpack Compose (Material 3),
inspired by v2rayNG / Nekobox / Hiddify. One codebase, pluggable native
engines (sing-box primary, Xray-core alternative).

## Status by phase

| Phase | Content | Status |
|---|---|---|
| 1 | Gradle (version catalog), Clean Architecture packages, Room, DataStore, Hilt, WorkManager, OkHttp | ✅ scaffolded |
| 2 | `ServerProfile` model + parsers for `vless://`, `trojan://`, `vmess://`, `ss://`, `wg://`, `hy2://`, `tuic://`; subscription (base64/plain) + `Subscription-Userinfo` parsing | ✅ tested (14 unit tests) |
| 3 | Converter engine: Clash Meta YAML, sing-box JSON, Xray JSON, URI/base64 export; Cloudflare bulk override; Patterniha/TLS Fragment (Xray) | ✅ tested |
| 4 | **Connection**: `VpnService` implements sing-box `libbox` `PlatformInterface` (CI builds `libbox.aar` v1.12.25 via gomobile); **Smart connect**: every server goes into a sing-box `urltest` group that picks the fastest and fails over automatically; Home = add subscription/config + one Connect button | ✅ |
| 5 | Clash-YAML subscription import, Settings screen (per-app bypass editor, DNS), URL-delay through a running core, core traffic stats | ⏳ roadmap |

## Honest limitations (read before building)

1. **No native core is bundled.** `SingBoxBridge.start()` throws a descriptive
   `NativeCoreMissingException` until you build `libbox.aar` (or Xray's
   `libv2ray.aar`) with gomobile and drop it in `app/libs/`.
   Exact commands: [docs/CORE_BUILD.md](docs/CORE_BUILD.md).
   The converter, parsers, UI and service shell all work without it.
2. **One engine at a time.** sing-box and Xray both want the TUN fd, so the
   app runs sing-box by default; Xray is the engine you pick for
   Patterniha/Fragment configs. Hy2/TUIC exist only in sing-box (the Xray
   generator throws a clear error for them instead of emitting invalid JSON).
3. **Patterniha Fragment is Xray-only.** Mihomo/sing-box have no fragment
   outbound; their generators ignore the toggle (Clash output says so in a
   comment) rather than pretending.
4. **Latency shown in lists is TCP-connect time.** A true URL delay needs the
   core running with that profile; that is Phase 5.
5. **Clash YAML subscriptions** are fetched with a Mihomo UA retry in
   `SubscriptionFetcher`, but YAML-body import is not implemented yet.

## Project structure

```
app/src/main/java/com/judgementray/app/
├── JudgementRayApp.kt            # @HiltAndroidApp + WorkManager factory
├── MainActivity.kt
├── core/
│   ├── model/Profile.kt          # ServerProfile, Fragment/Mux/CF/WG/Hy2/Tuic params
│   ├── parser/UriParser.kt       # vless/trojan/vmess/ss/wg/hy2/tuic <-> profile
│   ├── parser/SubscriptionParser.kt
│   └── converter/                # ClashYamlGenerator, SingBoxGenerator, XrayJsonGenerator
├── data/
│   ├── local/                    # Room (profiles+subscriptions), DataStore prefs
│   └── remote/                   # SubscriptionFetcher, LatencyTester
├── di/AppModule.kt               # Hilt providers
├── vpn/                          # VpnState, CoreBridge, JudgementVpnService (TUN)
├── work/SubscriptionUpdateWorker.kt
└── ui/
    ├── theme/  dashboard/  profiles/  converter/
    └── MainViewModel.kt
```

## Releases (CI)

`.github/workflows/release.yml` runs on every push to `main`/`master` and on
manual runs from the Actions tab. Each run derives the next tag from the last
one (`v0.1.0` → `v0.1.1`, bumpable via the workflow's patch/minor/major input),
builds the release artifacts, pushes the tag, and publishes a GitHub Release:

- `JudgementRay-vX.Y.Z.aab`
- `JudgementRay-vX.Y.Z-arm64-v8a.apk`
- `JudgementRay-vX.Y.Z-armeabi-v7a.apk`
- `JudgementRay-vX.Y.Z-universal.apk`

For a stable signing key across releases, add repository secrets
`KEYSTORE_BASE64`, `KEY_ALIAS`, `KEY_STORE_PASSWORD`, `KEY_PASSWORD`;
without them CI signs with an ephemeral key (testable, but installs from
different runs will not upgrade in place).

## Build

Prerequisites: JDK 17, Android SDK 35, Go + `gomobile` (for the core).

```bash
# 1. (optional now, required to actually tunnel) build the native core:
#    see docs/CORE_BUILD.md -> app/libs/libbox.aar

# 2. build / test
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleDebug
```

> The machine this scaffold was generated on had no Android SDK, so the
> Android/UI/Room/Hilt code is written to compile against the pinned
> dependencies but was **not** Gradle-compiled there. The pure-Kotlin core
> (model + parsers + converters, Phase 2–3) *was* compiled with kotlinc and
> its 14 JUnit tests pass; generated Clash YAML also parse-checks cleanly.

## Key design decisions

- **Single `:app` module, packages by layer** (simpler than multi-module
  until the native cores force a split; the `core/` packages are already
  Android-free and could move to `:core` unchanged).
- **Profiles are stored in Room as indexed columns + a serialized JSON
  payload**, so new protocol options ship without migrations.
- **Cloudflare override never mutates the original address** — dial address,
  SNI and Host are computed values (`effectiveAddress` etc.), applied singly
  or bulk to a subscription.
- **DNS never leaves the tunnel** for remote lookups: DoH resolver detours
  through the proxy in both sing-box and Xray configs; only LAN/CN rules go
  to the direct resolver.
