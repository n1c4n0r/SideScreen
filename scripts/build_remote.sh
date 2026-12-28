#!/bin/bash
# Compila el puente para usar Side Screen fuera de casa (carpeta remote).
#
#   scripts/build_remote.sh android          # lo deja donde lo recoge la app Android
#   scripts/build_remote.sh mac <destino>    # universal, o solo este Mac con SIDESCREEN_NATIVE=1
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
if ! command -v go >/dev/null; then
    echo "error: hace falta Go para compilar el acceso desde fuera de casa. Instálalo con: brew install go" >&2
    exit 1
fi

build() { # <GOOS> <GOARCH> <destino>
    (cd "$ROOT_DIR/remote" && CGO_ENABLED=0 GOOS="$1" GOARCH="$2" go build -trimpath -ldflags='-s -w' -o "$3" .)
}

case "${1:-}" in
android)
    # Android solo deja ejecutar programas que se instalan como bibliotecas: de ahí el nombre.
    build android arm64 "$ROOT_DIR/AndroidClient/app/src/main/jniLibs/arm64-v8a/libsidescreen_remote.so"
    ;;
mac)
    OUT="${2:?uso: build_remote.sh mac <destino>}"
    if [ -n "${SIDESCREEN_NATIVE:-}" ]; then
        ARCH=amd64
        [ "$(uname -m)" = "arm64" ] && ARCH=arm64
        build darwin "$ARCH" "$OUT"
    else
        TMP=$(mktemp -d)
        build darwin arm64 "$TMP/arm64"
        build darwin amd64 "$TMP/amd64"
        lipo -create "$TMP/arm64" "$TMP/amd64" -output "$OUT"
        rm -rf "$TMP"
    fi
    ;;
*)
    echo "uso: build_remote.sh android | mac <destino>" >&2
    exit 1
    ;;
esac
