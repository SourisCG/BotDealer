#!/usr/bin/env bash
# Builds a zero-dependency Linux AppImage and standalone jar under target/dist/.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$ROOT"

VERSION="$(./mvnw -q -DforceStdout help:evaluate -Dexpression=project.version 2>/dev/null || echo "0.1.0")"
APP_IMAGE_DIR="target/dist/app-image"
APP_DIR="target/dist/BotDealer.AppDir"
OUT_APPIMAGE="target/dist/BotDealer-${VERSION}-x86_64.AppImage"

echo "==> Building standalone jar (with bundled voices)..."
./mvnw -B -ntp package -DskipTests "$@"
mkdir -p target/dist
cp "target/botdealer-${VERSION}.jar" "target/dist/BotDealer-${VERSION}.jar"

echo "==> Building jpackage Linux app-image..."
./mvnw -B -ntp -Ppackage -Djpackage.type=app-image -Djpackage.dest="$APP_IMAGE_DIR" package -DskipTests "$@"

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
Categories=AudioVideo;Network;Utility;
Terminal=false
EOF

cp packaging/icon.png "$APP_DIR/botdealer.png"
cp packaging/icon.png "$APP_DIR/.DirIcon"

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

echo "==> Packaging $OUT_APPIMAGE..."
rm -f "$OUT_APPIMAGE"
ARCH=x86_64 "$APPIMAGETOOL" --appimage-extract-and-run "$APP_DIR" "$OUT_APPIMAGE"
chmod +x "$OUT_APPIMAGE"

echo "==> Done:"
ls -lh "$OUT_APPIMAGE" "target/dist/BotDealer-${VERSION}.jar"
