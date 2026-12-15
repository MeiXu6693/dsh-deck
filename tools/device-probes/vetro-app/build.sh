#!/bin/bash
set -euo pipefail
source_dir=$(cd "$(dirname "$0")" && pwd)
build_dir=${VETRO_PROBE_BUILD_DIR:-/tmp/vetro-app-probe}
mkdir -p "$build_dir"
cd "$build_dir"
sdk=/opt/android-sdk-linux
build_tools="$sdk/build-tools/36.0.0"
android_jar="$sdk/platforms/android-36/android.jar"
mkdir -p build/classes build/dex
javac --release 8 -classpath "$android_jar" -d build/classes "$source_dir/ProbeActivity.java" "$source_dir/ProbeService.java"
jar cf build/classes.jar -C build/classes .
"$build_tools/d8" --min-api 29 --lib "$android_jar" --output build/dex build/classes.jar
"$build_tools/aapt" package -f -M "$source_dir/AndroidManifest.xml" -I "$android_jar" -F build/unsigned.apk
(cd build/dex && "$build_tools/aapt" add ../unsigned.apk classes.dex)
"$build_tools/zipalign" -f 4 build/unsigned.apk build/aligned.apk
if [ ! -f build/probe.keystore ]; then
    keytool -genkeypair -keystore build/probe.keystore -storepass android -keypass android -alias probe -keyalg RSA -keysize 2048 -validity 365 -dname 'CN=Vetro Device Probe'
fi
"$build_tools/apksigner" sign --ks build/probe.keystore --ks-pass pass:android --key-pass pass:android --out build/Vetro-Probe.apk build/aligned.apk
"$build_tools/apksigner" verify build/Vetro-Probe.apk
sha256sum build/Vetro-Probe.apk
