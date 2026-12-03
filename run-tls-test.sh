#!/bin/bash
# Test tich hop TLS (JVM) - VONG 3: chung chi do DUNG BO DUNG SAN XUAT
# (LanCert.generateIdentity - DER viet tay, khoa phan mem) sinh ra, khong
# con keytool. Bien dich TlsIntegrationTest cung code THAT (LanCert,
# HmacAuth, ControlState, OGPClient, ParentHmac, Fingerprint) roi chay
# 2 pha "der" (unit DER + luu ben) va "post" (tich hop TLS tren ::1),
# moi pha mot tien trinh JVM rieng.
set -eu
export JAVA_HOME="${JAVA_HOME:-$HOME/workspace/openguard-phone/tools/jdk}"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/workspace/openguard-phone/tools/android-sdk}"
export PATH="$JAVA_HOME/bin:$PATH"
KOTLINC="$HOME/workspace/openguard-phone/tools/kotlinc/bin/kotlinc"
ROOT="$HOME/workspace/openguard-phone"
AJAR="$ANDROID_HOME/platforms/android-34/android.jar"
OUT=/tmp/ogp-tests
mkdir -p "$OUT"

CM="$ROOT/child/src/main/java/vn/openguard/phone/child"
PM="$ROOT/parent/src/main/java/vn/openguard/phone/parent"
echo "=== kotlinc TlsIntegrationTest ==="
JAVA_OPTS="-Xmx1024m" "$KOTLINC" -cp "$AJAR" -include-runtime -d "$OUT/TlsIntegrationTest.jar" \
  "$CM/HmacAuth.kt" "$CM/LanCert.kt" "$CM/ControlState.kt" "$CM/PinAuth.kt" \
  "$CM/HttpRequestReader.kt" \
  "$PM/OGPClient.kt" "$PM/ParentHmac.kt" "$PM/Fingerprint.kt" \
  "$ROOT/child/src/test/TlsIntegrationTest.kt"
# JDK 17.0.21 cua VM tat san moi suite TLS_RSA_* trong jdk.tls.disabledAlgorithms
# -> client JVM khong bao gio chao suite RSA key-exchange duoc. Ghi de thuoc
# tinh bao mat CHI cho JVM test (bo TLS_RSA_* khoi danh sach tat) de case
# F4 thu duoc duong DECRYPT that; khong anh huong code san xuat.
cat > /tmp/ogp-java.security <<'SECEOF'
jdk.tls.disabledAlgorithms=SSLv3, TLSv1, TLSv1.1, DTLSv1.0, RC4, DES, MD5withRSA, DH keySize < 1024, EC keySize < 224, 3DES_EDE_CBC, anon, NULL, ECDH, rsa_pkcs1_sha1 usage HandshakeSignature, ecdsa_sha1 usage HandshakeSignature, dsa_sha1 usage HandshakeSignature
SECEOF
JSEC="-Djava.security.properties=/tmp/ogp-java.security"
RC=0
echo "=== run pha DER (tien trinh rieng) ==="
java $JSEC -cp "$OUT/TlsIntegrationTest.jar:$AJAR" vn.openguard.phone.child.TlsIntegrationTestKt der || RC=1
echo "=== run pha POST (tien trinh rieng) ==="
java $JSEC -cp "$OUT/TlsIntegrationTest.jar:$AJAR" vn.openguard.phone.child.TlsIntegrationTestKt post || RC=1
exit $RC
