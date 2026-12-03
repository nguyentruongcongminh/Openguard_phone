#!/bin/bash
# Build thu cong cho module parent (app phu huynh, module 4) - cung pipeline nhu
# child/build-manual.sh vi Gradle daemon khong chay duoc tren VM nay.
# Ky bang CUNG keystore voi app be (child/build/debug.keystore) de ca hai APK
# cung mot chu ky phat hanh noi bo.
# Chay tu thu muc goc project:  bash parent/build-manual.sh
set -e
export JAVA_HOME="${JAVA_HOME:-$HOME/workspace/openguard-phone/tools/jdk}"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/workspace/openguard-phone/tools/android-sdk}"
export PATH="$JAVA_HOME/bin:$PATH"
BT="$ANDROID_HOME/build-tools/34.0.0"
AJAR="$ANDROID_HOME/platforms/android-34/android.jar"
KOTLINC="$HOME/workspace/openguard-phone/tools/kotlinc/bin/kotlinc"
cd "$(dirname "$0")"

rm -rf build/manual
mkdir -p build/manual/res-compiled build/manual/gen build/manual/dex

# Ban manifest rieng cho build thu cong (aapt2 can package/version/uses-sdk trong manifest).
python3 - <<'PYEOF'
src = open('src/main/AndroidManifest.xml', encoding='utf-8').read()
src = src.replace('<manifest ',
    '<manifest package="vn.openguard.phone.parent" android:versionCode="8" '
    'android:versionName="0.4.7" ', 1)
src = src.replace('xmlns:android="http://schemas.android.com/apk/res/android">',
    'xmlns:android="http://schemas.android.com/apk/res/android">\n'
    '    <uses-sdk android:minSdkVersion="30" android:targetSdkVersion="34" />', 1)
open('build/manual/AndroidManifest.xml', 'w', encoding='utf-8').write(src)
print("build manifest written")
PYEOF

echo "=== [1/6] aapt2 compile ==="
"$BT/aapt2" compile --dir src/main/res -o build/manual/res-compiled/res.zip

echo "=== [2/6] aapt2 link ==="
"$BT/aapt2" link -o build/manual/app-unsigned.apk -I "$AJAR" \
    --manifest build/manual/AndroidManifest.xml \
    --java build/manual/gen build/manual/res-compiled/res.zip

echo "=== [3/6] kotlinc ==="
JAVA_OPTS="-Xmx1024m" "$KOTLINC" -cp "$AJAR" -d build/manual/classes.jar \
    $(find src/main/java -name '*.kt' | sort) $(find build/manual/gen -name '*.java' | sort)

echo "=== [4/6] d8 ==="
"$BT/d8" --lib "$AJAR" --min-api 30 --output build/manual/dex \
    build/manual/classes.jar \
    "$HOME/workspace/openguard-phone/tools/kotlinc/lib/kotlin-stdlib.jar"

echo "=== [5/6] package + zipalign ==="
cp build/manual/app-unsigned.apk build/manual/app.apk
(cd build/manual/dex && "$JAVA_HOME/bin/jar" uf ../app.apk classes.dex)
"$BT/zipalign" -f 4 build/manual/app.apk build/manual/app-aligned.apk

echo "=== [6/6] sign ==="
KS="$HOME/workspace/openguard-phone/child/build/debug.keystore"
if [ ! -f "$KS" ]; then
  mkdir -p build
  KS="build/debug.keystore"
  keytool -genkeypair -keystore "$KS" -alias androiddebugkey \
      -keyalg RSA -keysize 2048 -validity 10000 \
      -storepass android -keypass android -dname "CN=Android Debug,O=Android,C=US"
fi
"$BT/apksigner" sign --ks "$KS" --ks-pass pass:android \
    --key-pass pass:android --out build/manual/parent-debug.apk build/manual/app-aligned.apk
"$BT/apksigner" verify build/manual/parent-debug.apk
cp build/manual/parent-debug.apk ../parent-debug.apk
echo "DONE: parent/build/manual/parent-debug.apk (copy: openguard-phone/parent-debug.apk)"
ls -la build/manual/parent-debug.apk
