#!/bin/sh
# Packs an installable APK without an Android SDK, from the classes "gradle classes" built.
# Usage: package.sh <dir with r8.jar apksig.jar aapt2 android.jar> <work dir from resources.sh> <keystore> <out.apk> <jars and .so jars...>
set -e
SDK=$1; W=$2; KEY=$3; OUT=$4; shift 4
HERE="$(cd "$(dirname "$0")" && pwd)"
rm -rf "$W/dex" "$W/lib" "$W/app.jar"; mkdir -p "$W/dex"
(cd "$HERE/build/classes/kotlin/main" && zip -qr "$W/app.jar" . -x 'META-INF/*'); (cd "$HERE/build/classes/java/main" && zip -qr "$W/app.jar" .)
java -Xmx3g -cp "$SDK/r8.jar" com.android.tools.r8.R8 --release --min-api 34 --lib "$SDK/android.jar" --lib "${JAVA_HOME:-$(dirname "$(dirname "$(readlink -f "$(command -v java)")")")}" \
  --pg-conf "$HERE/../../app/proguard-rules.pro" --output "$W/dex" "$W/app.jar" $(for j in "$@"; do case $j in *android-arm64*) ;; *) echo "$j";; esac; done)
for j in "$@"; do case $j in *android-arm64*) unzip -qo "$j" 'lib/arm64-v8a/*.so' -d "$W";; esac; done
rm -f "$W"/lib/arm64-v8a/*avdevice* "$W"/lib/arm64-v8a/*avfilter*
python3 -I "$HERE/zipapk.py" "$W/base.apk" "$W/dex" "$W/lib" "$W/unsigned.apk"
java -cp "$SDK/apksig.jar" "$HERE/Sign.java" "$KEY" "$W/unsigned.apk" "$OUT"
