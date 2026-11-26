#!/usr/bin/env bash
# Builds a zero-dependency Linux AppImage and standalone jar under target/dist/.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$ROOT"

VERSION="$(./mvnw -q -DforceStdout help:evaluate -Dexpression=project.version 2>/dev/null || echo "0.1.0")"
APP_IMAGE_DIR="target/dist/app-image"
APP_DIR="target/dist/BotDealer.AppDir"
OUT_APPIMAGE="target/dist/BotDealer-${VERSION}-x86_64.AppImage"

HAS_JPACKAGE_HOME=false
for arg in "$@"; do
    case "$arg" in
        -Djpackage.home=*) HAS_JPACKAGE_HOME=true ;;
    esac
done

EXTRA_MVN_ARGS=()
if [ "$HAS_JPACKAGE_HOME" = false ]; then
    ACTIVE_JDK="${JAVA_HOME:-$(dirname "$(dirname "$(readlink -f "$(command -v java)")")")}"
    PROBE_DIR="$(mktemp -d)"
    if ! "$ACTIVE_JDK/bin/jlink" --add-modules java.base --output "$PROBE_DIR/rt" >/dev/null 2>&1; then
        echo "==> System JDK jlink unavailable; using cached Eclipse Temurin JDK 25..."
        TEMURIN_DIR="$ROOT/.cache/tools/jdk-25"
        if [ ! -x "$TEMURIN_DIR/bin/jpackage" ]; then
            mkdir -p "$ROOT/.cache/tools"
            TEMURIN_TAR="$ROOT/.cache/tools/temurin-25.tar.gz"
            curl -fsSL -o "$TEMURIN_TAR" \
                "https://api.adoptium.net/v3/binary/latest/25/ga/linux/x64/jdk/hotspot/normal/eclipse"
            rm -rf "$TEMURIN_DIR"
            mkdir -p "$TEMURIN_DIR"
            tar -xzf "$TEMURIN_TAR" -C "$TEMURIN_DIR" --strip-components=1
            rm -f "$TEMURIN_TAR"
        fi
        EXTRA_MVN_ARGS+=("-Djpackage.home=$TEMURIN_DIR")
    fi
    rm -rf "$PROBE_DIR"
fi

echo "==> Building standalone jar (with bundled voices)..."
./mvnw -B -ntp package -DskipTests "$@"
mkdir -p target/dist
cp "target/botdealer-${VERSION}.jar" "target/dist/BotDealer-${VERSION}.jar"

echo "==> Building jpackage Linux app-image..."
./mvnw -B -ntp -Ppackage -Djpackage.type=app-image -Djpackage.dest="$APP_IMAGE_DIR" package -DskipTests "${EXTRA_MVN_ARGS[@]}" "$@"

echo "==> Assembling AppDir..."
rm -rf "$APP_DIR"
mkdir -p "$APP_DIR/usr"
cp -a "$APP_IMAGE_DIR/BotDealer/." "$APP_DIR/usr/"

cat << 'EOF' > "$APP_DIR/AppRun"
#!/usr/bin/env bash
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
exec "$HERE/usr/bin/BotDealer" "$@"
EOF
chmod +x "$APP_DIR/AppRun"

cat << 'EOF' > "$APP_DIR/BotDealer.desktop"
[Desktop Entry]
Type=Application
Name=BotDealer
Comment=Discord play-money betting, music and offline TTS bot
Exec=BotDealer
Icon=botdealer
Categories=AudioVideo;
Terminal=false
EOF

cp packaging/icon.png "$APP_DIR/botdealer.png"
cp packaging/icon.png "$APP_DIR/.DirIcon"
chmod -R a+rX "$APP_DIR"

APPIMAGETOOL=""
if command -v appimagetool >/dev/null 2>&1; then
    APPIMAGETOOL="$(command -v appimagetool)"
else
    mkdir -p .cache/tools
    APPIMAGETOOL=".cache/tools/appimagetool-x86_64.AppImage"
    if [ ! -x "$APPIMAGETOOL" ]; then
        echo "==> Downloading appimagetool..."
        curl -fsSL -o "$APPIMAGETOOL" \
            "https://github.com/AppImage/appimagetool/releases/download/continuous/appimagetool-x86_64.AppImage"
        chmod +x "$APPIMAGETOOL"
    fi
fi

mkdir -p .cache/tools
RUNTIME_FILE=".cache/tools/runtime-x86_64"
if [ ! -s "$RUNTIME_FILE" ]; then
    echo "==> Downloading AppImage runtime-x86_64..."
    curl -fsSL -o "$RUNTIME_FILE" \
        "https://github.com/AppImage/type2-runtime/releases/download/continuous/runtime-x86_64"
fi

echo "==> Packaging $OUT_APPIMAGE..."
rm -f "$OUT_APPIMAGE"
ARCH=x86_64 "$APPIMAGETOOL" --appimage-extract-and-run --runtime-file "$RUNTIME_FILE" "$APP_DIR" "$OUT_APPIMAGE"
chmod +x "$OUT_APPIMAGE"

echo "==> Done:"
ls -lh "$OUT_APPIMAGE" "target/dist/BotDealer-${VERSION}.jar"
