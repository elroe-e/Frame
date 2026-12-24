#!/bin/sh
# Packs an installable APK without an Android SDK, from the classes "gradle classes" built.
# Usage: package.sh <dir with r8.jar apksig.jar aapt2 android.jar> <work dir from resources.sh> <keystore> <out.apk> <jars, .so jars and .aar files...>
set -e
SDK=$1; W=$2; KEY=$3; OUT=$4; shift 4
HERE="$(cd "$(dirname "$0")" && pwd)"
rm -rf "$W/dex" "$W/lib" "$W/aar" "$W/app.jar"; mkdir -p "$W/dex" "$W/aar" "$W/lib/arm64-v8a"
for j in "$@"; do case $j in *.aar) n="$W/aar/$(basename "$j" .aar)"; unzip -qo "$j" classes.jar 'jni/arm64-v8a/*.so' -d "$n" || [ $? = 11 ]; mv "$n/classes.jar" "$n.jar"; mv "$n"/jni/arm64-v8a/*.so "$W/lib/arm64-v8a/" 2>/dev/null || true;; esac; done
(cd "$HERE/build/classes/kotlin/main" && zip -qr "$W/app.jar" . -x 'META-INF/*'); (cd "$HERE/build/classes/java/main" && zip -qr "$W/app.jar" .)
java -Xmx3g -cp "$SDK/r8.jar" com.android.tools.r8.R8 --release --min-api 34 --lib "$SDK/android.jar" --lib "${JAVA_HOME:-$(dirname "$(dirname "$(readlink -f "$(command -v java)")")")}" \
  --pg-conf "$HERE/../../app/proguard-rules.pro" --output "$W/dex" "$W/app.jar" $(for j in "$@"; do case $j in *android-arm64*|*.aar) ;; *) echo "$j";; esac; done) "$W"/aar/*.jar
for j in "$@"; do case $j in *android-arm64*) unzip -qo "$j" 'lib/arm64-v8a/*.so' -d "$W";; esac; done
cd "$W/lib/arm64-v8a"; rm -f *avdevice* *avfilter* libLiteRtCompilerPlugin* libQnnDsp* libQnnGpu* libQnnHtpPrepare*
for f in libQnnHtpV*; do case $f in *V75*) ;; *) rm -f "$f";; esac; done; cd "$HERE" # the AI chip of Snapdragon 8 Gen 3, see Models.kt
python3 -I "$HERE/zipapk.py" "$W/base.apk" "$W/dex" "$W/lib" "$W/unsigned.apk"
java -cp "$SDK/apksig.jar" "$HERE/Sign.java" "$KEY" "$W/unsigned.apk" "$OUT"
