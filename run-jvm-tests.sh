#!/bin/bash
# Chay cac suite JVM cua OpenGuard Phone (moi test la mot main() doc lap).
# Dung: bash run-jvm-tests.sh [ten-suite ...]  (mac dinh: tat ca, tru TlsIntegration)
set -u
export JAVA_HOME="${JAVA_HOME:-$HOME/workspace/openguard-phone/tools/jdk}"
export PATH="$JAVA_HOME/bin:$PATH"
KOTLINC="$HOME/workspace/openguard-phone/tools/kotlinc/bin/kotlinc"
ROOT="$HOME/workspace/openguard-phone"
OUT=/tmp/ogp-tests
mkdir -p "$OUT"
CM="$ROOT/child/src/main/java/vn/openguard/phone/child"
CT="$ROOT/child/src/test"
PM="$ROOT/parent/src/main/java/vn/openguard/phone/parent"
PT="$ROOT/parent/src/test"

run_suite() {
  local name="$1"; shift
  local jar="$OUT/$name.jar"
  echo "===== $name ====="
  if ! JAVA_OPTS="-Xmx1024m" "$KOTLINC" "$@" -include-runtime -d "$jar" 2>"$OUT/$name.compile.log"; then
    echo "COMPILE FAILED ($name)"; tail -20 "$OUT/$name.compile.log"; return 1
  fi
  java -jar "$jar"
  echo "[exit=$?]"
}

ALL="PolicyEngineTest PolicySaveWiringTest HmacAuthTest LockoutFixTest InterceptDeciderTest AcceptWatchdogTest CrashLogFormatTest ApiLevelScanTest UsageTrackerTest GamePackagesTest ParentHmacTest PauseCalcTest AddressPickerTest"
SELECTED="${@:-$ALL}"
for s in $SELECTED; do
  case "$s" in
    PolicyEngineTest)    run_suite "$s" "$CM/PolicyEngine.kt" "$CT/PolicyEngineTest.kt" ;;
    PolicySaveWiringTest) run_suite "$s" "$CT/PolicySaveWiringTest.kt" ;;
    HmacAuthTest)        run_suite "$s" "$CM/HmacAuth.kt" "$CT/HmacAuthTest.kt" ;;
    LockoutFixTest)      run_suite "$s" "$CM/PolicyEngine.kt" "$CM/PinAuth.kt" "$CM/ExemptPackages.kt" "$CM/HmacAuth.kt" "$CT/LockoutFixTest.kt" ;;
    InterceptDeciderTest) run_suite "$s" "$CM/InterceptDecider.kt" "$CM/ExemptPackages.kt" "$CT/InterceptDeciderTest.kt" ;;
    AcceptWatchdogTest)  run_suite "$s" "$CM/AcceptWatchdog.kt" "$CT/AcceptWatchdogTest.kt" ;;
    CrashLogFormatTest)  run_suite "$s" "$CM/CrashFormat.kt" "$CT/CrashLogFormatTest.kt" ;;
    ApiLevelScanTest)    run_suite "$s" "$CT/ApiLevelScanTest.kt" ;;
    UsageTrackerTest)    run_suite "$s" "$CM/SessionLedger.kt" "$CT/UsageTrackerTest.kt" ;;
    GamePackagesTest)    run_suite "$s" "$CM/GameClassify.kt" "$CT/GamePackagesTest.kt" ;;
    ParentHmacTest)      run_suite "$s" "$PM/ParentHmac.kt" "$PM/Fingerprint.kt" "$PT/ParentHmacTest.kt" ;;
    PauseCalcTest)       run_suite "$s" "$PM/PauseCalc.kt" "$PT/PauseCalcTest.kt" ;;
    AddressPickerTest)   run_suite "$s" "$PM/AddressPicker.kt" "$PT/AddressPickerTest.kt" ;;
    *) echo "unknown suite: $s" ;;
  esac
done
