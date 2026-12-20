#!/usr/bin/env bash
# Compose Desktop's packageAppImage task on this toolchain writes a jpackage
# app image (directory + bundled JRE), not a .AppImage file. This script turns
# that image into MeloX-Linux-x86_64.AppImage.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

# Fail before Gradle or any packaging download when the checkout still has Git LFS pointers.
python3 "$ROOT/tools/verify_linux_decoder.py" --root "$ROOT"
if [[ "${1:-}" == "--check-decoder" ]]; then exit 0; fi

icon="${MELOX_ICON:-$ROOT/desktop/src/main/resources/branding/melox-windows.png}"
# This is the existing desktop brand used by MeloX's welcome screen, independent of the install user's home.
# An explicit override must also be a readable square PNG, because melox.desktop requests Icon=melox.
python3 - "$icon" <<'PYICON'
from pathlib import Path
import struct, sys
p = Path(sys.argv[1])
try:
    with p.open('rb') as f: h = f.read(33)
    if len(h) != 33 or h[:8] != b'\x89PNG\r\n\x1a\n' or h[12:16] != b'IHDR': raise ValueError('not a PNG')
    width, height = struct.unpack('>II', h[16:24])
    if not (width == height and width > 0): raise ValueError('icon must be a square PNG')
except (OSError, ValueError) as e:
    sys.exit('Cannot stage desktop icon: ' + str(e))
PYICON
if [[ "${1:-}" == "--check-desktop-assets" ]]; then exit 0; fi

./gradlew :desktop:packageAppImage --no-daemon

APP="$ROOT/desktop/build/compose/binaries/main/app/MeloX"
if [[ ! -x "$APP/bin/MeloX" ]]; then
  echo "jpackage image missing: $APP" >&2
  exit 1
fi

# The jpackage native launcher aborts on KDE Wayland. Ship a java launcher
# and start the JVM from AppRun instead.
RT="$(dirname "$(dirname "$(readlink -f "$(command -v java)")")")"
mkdir -p "$APP/lib/runtime/bin"
cp -f "$RT/bin/java" "$APP/lib/runtime/bin/java"
chmod +x "$APP/lib/runtime/bin/java"

APPDIR="$ROOT/packaging/AppDir"
rm -rf "$APPDIR"
mkdir -p "$APPDIR/usr"
cp -a "$APP" "$APPDIR/usr/MeloX"
# Check the staged image, not another checkout or loose copy of the resource.
python3 "$ROOT/tools/verify_linux_decoder.py" --root "$ROOT" --artifact "$APPDIR/usr/MeloX"
cp "$ROOT/packaging/AppRun" "$APPDIR/AppRun"
cp "$ROOT/packaging/melox.desktop" "$APPDIR/melox.desktop"
cp "$icon" "$APPDIR/melox.png"
chmod +x "$APPDIR/AppRun"

TOOL="${APPIMAGETOOL:-}"
if [[ -n "$TOOL" && ! -x "$TOOL" ]]; then
  echo "APPIMAGETOOL not executable, falling back: $TOOL" >&2
  TOOL=""
fi
if [[ -z "$TOOL" ]] && command -v appimagetool >/dev/null 2>&1; then
  TOOL="$(command -v appimagetool)"
fi
if [[ -z "$TOOL" ]]; then
  TOOL_DIR="$ROOT/build/appimagetool"
  mkdir -p "$TOOL_DIR"
  TOOL="$TOOL_DIR/appimagetool-x86_64.AppImage"
  if [[ ! -x "$TOOL" ]]; then
    curl -fsSL \
      https://github.com/AppImage/appimagetool/releases/download/continuous/appimagetool-x86_64.AppImage \
      -o "$TOOL"
    chmod +x "$TOOL"
  fi
fi

# Extract appimagetool to avoid requiring FUSE just to run the packaging tool.
if [[ "$TOOL" == *.AppImage ]]; then
  TOOL_DIR="$ROOT/build/appimagetool-extracted"
  mkdir -p "$TOOL_DIR"
  (cd "$TOOL_DIR" && "$TOOL" --appimage-extract >/dev/null)
  TOOL="$TOOL_DIR/squashfs-root/AppRun"
fi

DEST="$ROOT/MeloX-Linux-x86_64.AppImage"
rm -f "$DEST"
ARCH=x86_64 "$TOOL" "$APPDIR" "$DEST"
chmod +x "$DEST"
ls -lh "$DEST"
