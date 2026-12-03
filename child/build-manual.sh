#!/bin/bash
# Build thu cong cho module child (dung khi Gradle daemon khong chay duoc,
# vd moi truong chan TCP loopback IPv4). Pipeline: aapt2 -> kotlinc -> d8 -> zipalign -> apksigner.
# Chay tu thu muc goc project:  bash child/build-manual.sh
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

# Ban manifest rieng cho build thu cong: AGP binh thuong se tiem package/version/uses-sdk
# tu build.gradle.kts; aapt2 can cac thuoc tinh nay ngay trong manifest.
python3 - <<'PYEOF'
src = open('src/main/AndroidManifest.xml', encoding='utf-8').read()
src = src.replace('<manifest ',
    '<manifest package="vn.openguard.phone.child" android:versionCode="25" '
    'android:versionName="0.3.22" ', 1)
src = src.replace('xmlns:tools="http://schemas.android.com/tools">',
    'xmlns:tools="http://schemas.android.com/tools">\n'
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
if [ ! -f build/debug.keystore ]; then
  keytool -genkeypair -keystore build/debug.keystore -alias androiddebugkey \
      -keyalg RSA -keysize 2048 -validity 10000 \
      -storepass android -keypass android -dname "CN=Android Debug,O=Android,C=US"
fi
"$BT/apksigner" sign --ks build/debug.keystore --ks-pass pass:android \
    --key-pass pass:android --out build/manual/child-debug.apk build/manual/app-aligned.apk
"$BT/apksigner" verify build/manual/child-debug.apk
cp build/manual/child-debug.apk ../child-debug.apk
echo "DONE: child/build/manual/child-debug.apk (copy: openguard-phone/child-debug.apk)"
ls -la build/manual/child-debug.apk
