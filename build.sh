#!/bin/bash
# ByteSwipe Android build. Output: build/byteswipe.apk and releases/byteswipe-<VER>.apk
# Pipeline: aapt2 compile/link -> javac (release 8) -> d8 -> zip -> zipalign -> apksigner
set -euo pipefail
cd "$(dirname "$0")"; HERE=$PWD
TOOLS=${TOOLS:-$HOME/android-tools}  # needs platform/android-34/android.jar and r8.jar
AJ=$TOOLS/platform/android-34/android.jar; R8=$TOOLS/r8.jar
VER=${VER:-1.0}; VC=${VC:-1}
B=$HERE/build; rm -rf "$B"; mkdir -p "$B/classes" "$B/dex"
aapt2 compile --dir app/res -o "$B/res.zip"
aapt2 link -I "$AJ" --manifest app/AndroidManifest.xml -A app/assets --min-sdk-version 26 --target-sdk-version 34 \
  --version-code $VC --version-name $VER -o "$B/unsigned.apk" "$B/res.zip"
javac -nowarn --release 8 -encoding UTF-8 -classpath "$AJ" -d "$B/classes" $(find app/src -name '*.java') 2>&1 | grep -v "^warning: \[options\]\|^1 warning\|^Note:" || true
[ -f "$B/classes/my/hale/byteswipe/MainActivity.class" ] || { echo "javac failed"; exit 1; }
java -cp "$R8" com.android.tools.r8.D8 --release --min-api 26 --lib "$AJ" --output "$B/dex" $(find "$B/classes" -name '*.class')
(cd "$B/dex" && zip -q "$B/unsigned.apk" classes.dex)
zipalign -f -p 4 "$B/unsigned.apk" "$B/aligned.apk"
KP=${KP:-$(cat keys/byteswipe.pass)}
apksigner sign --ks keys/byteswipe.keystore --ks-key-alias byteswipe --ks-pass "pass:$KP" --key-pass "pass:$KP" --out "$B/byteswipe.apk" "$B/aligned.apk"
apksigner verify "$B/byteswipe.apk"
rm -f "$B/unsigned.apk" "$B/aligned.apk" "$B/res.zip"
mkdir -p releases; cp "$B/byteswipe.apk" "releases/byteswipe-$VER.apk"
ls -la "$B/byteswipe.apk"
