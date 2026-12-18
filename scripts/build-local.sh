#!/usr/bin/env bash
# Builds local release artifacts: Android APK, Linux .deb and Linux app-image tar.gz.
# Requires: JAVA_HOME with JDK 21 (jpackage), Android SDK + NDK 27.x, bash, cmake, git, fakeroot/dpkg.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

VERSION="${APP_VERSION:-$(git describe --tags --abbrev=0 2>/dev/null || echo dev)}"
echo "Building μολύβι $VERSION"

# Android native STT bridge + APK
bash speech/stt/scripts/build-native.sh android arm64-v8a
./gradlew :core:desktopTest :composeApp:assembleDebug --console=plain
mkdir -p dist
cp composeApp/build/outputs/apk/debug/composeApp-debug.apk "dist/molibi-${VERSION}-android-arm64.apk"

# Linux desktop native STT bridge + packages
if [ "$(uname -s)" = "Linux" ]; then
  bash speech/stt/scripts/build-native.sh desktop
  ./gradlew :composeApp:packageDeb :composeApp:createDistributable --console=plain
  cp composeApp/build/compose/binaries/main/deb/*.deb "dist/molibi-${VERSION}-linux-amd64.deb"
  tar -C composeApp/build/compose/binaries/main/app -czf "dist/molibi-${VERSION}-linux-x64.tar.gz" Molibi
fi

ls -lh dist
