#!/bin/sh
# Build palma-pager.apk with the SDK build tools only (no Gradle). Signs with a local key made on first run.
set -eu
cd "$(dirname "$0")"
SDK=${SDK:-${ANDROID_HOME:-$HOME/Library/Android/sdk}}
BT=$SDK/build-tools/35.0.0
JAR=$SDK/platforms/android-35/android.jar
export JAVA_HOME=${JAVA_HOME:-/opt/homebrew/opt/openjdk@21}
export PATH="$JAVA_HOME/bin:$PATH"
KS=${KS:-$HOME/.android/palma-pager.jks}   # local signing key, made on first run; never commit it
rm -rf out && mkdir -p out/gen out/classes out/dex
"$BT/aapt2" compile --dir res -o out/res.zip
"$BT/aapt2" link -I "$JAR" --manifest AndroidManifest.xml --min-sdk-version 30 --target-sdk-version 35 \
  --java out/gen -o out/base.apk out/res.zip
javac --release 17 -Xlint:-options -cp "$JAR" -d out/classes $(find src out/gen -name '*.java')
"$BT/d8" --release --min-api 30 --lib "$JAR" --output out/dex $(find out/classes -name '*.class')
cp out/base.apk out/unsigned.apk && (cd out/dex && zip -q ../unsigned.apk classes.dex)
"$BT/zipalign" -f -p 4 out/unsigned.apk out/aligned.apk
if [ ! -f "$KS" ]; then
  mkdir -p "$(dirname "$KS")"
  keytool -genkeypair -keystore "$KS" -storepass palmapager -keypass palmapager -alias pager \
    -keyalg RSA -keysize 3072 -validity 10000 -dname "CN=palma-pager" >/dev/null
fi
"$BT/apksigner" sign --ks "$KS" --ks-pass pass:palmapager --out palma-pager.apk out/aligned.apk
"$BT/apksigner" verify palma-pager.apk && shasum -a 256 palma-pager.apk
