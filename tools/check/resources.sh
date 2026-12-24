#!/bin/sh
# Compiles resources and generates R.java without an Android SDK. Usage: resources.sh <aapt2> <android.jar> <out dir>
set -e
APP="$(cd "$(dirname "$0")/../../app/src/main" && pwd)"
mkdir -p "$3/gen"
sed 's|<manifest |<manifest package="app.frame" |' "$APP/AndroidManifest.xml" > "$3/AndroidManifest.xml"
"$1" compile --dir "$APP/res" -o "$3/res.zip"
"$1" link -I "$2" --manifest "$3/AndroidManifest.xml" --java "$3/gen" --min-sdk-version 34 --target-sdk-version 36 \
  --version-code 11 --version-name 0.8-test2 -o "$3/base.apk" "$3/res.zip"
