#!/usr/bin/env bash
# Builds sing-box's Android library (libbox.aar) with SagerNet's gomobile fork
# and drops it into app/libs. Used by CI; also works locally with Go, JDK 17,
# the Android SDK and NDK installed (ANDROID_HOME / ANDROID_NDK_HOME set).
set -euo pipefail

SING_BOX_VERSION="${SING_BOX_VERSION:-1.12.25}"
GOMOBILE_VERSION="${GOMOBILE_VERSION:-v0.1.8}"
TARGETS="${LIBBOX_TARGETS:-android/arm,android/arm64,android/amd64}"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT="$ROOT/app/libs/libbox.aar"
WORK="${RUNNER_TEMP:-/tmp}/sing-box-src"

if [ -f "$OUT" ] && [ "${FORCE_LIBBOX:-0}" != "1" ]; then
  echo "libbox.aar already present, skipping build"; exit 0
fi

go install -v "github.com/sagernet/gomobile/cmd/gomobile@${GOMOBILE_VERSION}"
go install -v "github.com/sagernet/gomobile/cmd/gobind@${GOMOBILE_VERSION}"
export PATH="$(go env GOPATH)/bin:$PATH"

rm -rf "$WORK"
git clone --depth 1 --branch "v${SING_BOX_VERSION}" https://github.com/SagerNet/sing-box.git "$WORK"
cd "$WORK"

TAGS="with_gvisor,with_quic,with_wireguard,with_utls,with_clash_api,with_conntrack"
LDFLAGS="-X github.com/sagernet/sing-box/constant.Version=${SING_BOX_VERSION} -s -w -buildid= -checklinkname=0"

gomobile init
gomobile bind -v \
  -target "$TARGETS" \
  -androidapi 21 \
  -javapkg=io.nekohasekai \
  -libname=box \
  -trimpath -buildvcs=false \
  -ldflags "$LDFLAGS" \
  -tags "$TAGS" \
  -o libbox.aar \
  ./experimental/libbox

mkdir -p "$(dirname "$OUT")"
cp libbox.aar "$OUT"
ls -lh "$OUT"
