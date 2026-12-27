#!/usr/bin/env bash
# One isolated development validation only; no APK publication or real device connection.
set -euo pipefail

[[ "${RUNNER_ENVIRONMENT:-}" == github-hosted && "${GITHUB_ACTIONS:-}" == true ]]
[[ "${GITHUB_EVENT_NAME:-}" == pull_request ]]
[[ "${GITHUB_HEAD_REF:-}" == feat/blind-dex-merge ]]
[[ "$(git rev-parse HEAD)" == "${C11_REVIEWED_HEAD:?missing PR HEAD}" ]]
# Keep the original, independently reviewed production source/build and system variant exact.
[[ "$(git rev-parse HEAD:app/src/main)" == 1065a9aefd2f7290de88a9ff333fa167e6e7803c ]]
[[ "$(git rev-parse HEAD:app/build.gradle.kts)" == da0c63d1c66f74d4ecfd68c9ec8ab72db164909f ]]
[[ "$(git rev-parse HEAD:app/src/system)" == 6a813552a384371b28b8ae99fc4345e75222958c ]]
export ANDROID_AVD_HOME="${RUNNER_TEMP:?}/c11-dev-avd"
report="$RUNNER_TEMP/c11-dev-evidence"
mkdir -p "$ANDROID_AVD_HOME" "$report"
printf 'HEAD=%s\nTREE=%s\nScope=isolated debug AVD only; native OEM and vehicle NOT_RUN\n' "$(git rev-parse HEAD)" "$(git rev-parse HEAD^{tree})" > "$report/candidate.txt"

sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/usr/local/lib/android/sdk}}"
sdkmanager="$(find "$sdk/cmdline-tools" -type f -path '*/bin/sdkmanager' | sort -V | tail -1)"
[[ -x "$sdkmanager" ]]
avdmanager="${sdkmanager%/sdkmanager}/avdmanager"
[[ -x "$avdmanager" ]]
set +o pipefail
yes | "$sdkmanager" --licenses > /dev/null
set -o pipefail
"$sdkmanager" "platforms;android-30" "build-tools;30.0.3" "platform-tools" "emulator" "system-images;android-28;google_apis;x86_64"

# Same existing debug variant with explicit isolated package override. No platform/system signing.
pkg=com.cardesk.launcher.devvalidation
chmod +x ./gradlew
# The legacy login SDK ships only ARM64 JNI, which this x86_64 AVD cannot load. Exclude that
# single library in this one debug packaging invocation only, using a temporary Gradle init
# script (no source/production Gradle changes and no use of translation/third-party runtime).
init="$RUNNER_TEMP/c11-dev-jni-exclusion.init.gradle"
cat > "$init" <<'GRADLE_INIT'
if (gradle.startParameter.projectProperties['cardeskPackage'] != 'com.cardesk.launcher.devvalidation' ||
        gradle.startParameter.taskNames != [':app:assembleDebug', ':app:assembleDebugAndroidTest']) {
    throw new GradleException('C11 development JNI exclusion is restricted to isolated debug acceptance')
}
gradle.beforeProject { project ->
    if (project.path == ':app') {
        project.pluginManager.withPlugin('com.android.application') {
            project.extensions.getByName('android').packaging.jniLibs.excludes.add('**/libsmsdk.so')
        }
    }
}
GRADLE_INIT
./gradlew --no-daemon --stacktrace -I "$init" :app:assembleDebug :app:assembleDebugAndroidTest -PcardeskPackage="$pkg"
apk=app/build/outputs/apk/debug/app-debug.apk
testapk=app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
[[ -f "$apk" && -f "$testapk" ]]
# Post-package check both APKs. There must be no incompatible native ABI (or legacy login JNI).
# This is an x86_64 framework / settings-only test artifact, not native ARM or login validation.
python3 - "$apk" "$testapk" <<'PY_ABI' | tee "$report/native-abi-scope.txt"
import pathlib,sys,zipfile
for name in sys.argv[1:]:
    with zipfile.ZipFile(name) as z:
        libs=[entry for entry in z.namelist() if entry.startswith('lib/') and not entry.endswith('/')]
        if any(not entry.startswith('lib/x86_64/') or pathlib.PurePosixPath(entry).name=='libsmsdk.so' for entry in libs):
            raise SystemExit('Unsupported native ABI or legacy SDK in isolated debug artifact')
        print(f'{pathlib.Path(name).name}: {len(libs)} x86_64 JNI entries; ARM and libsmsdk.so excluded')
print('ARM native ABI / legacy login SDK: NOT_RUN (not included in isolation build)')
PY_ABI
aapt="$sdk/build-tools/30.0.3/aapt"
apksigner="$sdk/build-tools/30.0.3/apksigner"
"$aapt" dump badging "$apk" | tee "$report/debug-package.txt"
"$aapt" dump badging "$testapk" | tee "$report/test-package.txt"
grep -Fq "package: name='$pkg' " "$report/debug-package.txt"
grep -q "^application-debuggable" "$report/debug-package.txt"
grep -Fq "package: name='$pkg.test' " "$report/test-package.txt"
"$aapt" dump xmltree "$apk" AndroidManifest.xml > "$RUNNER_TEMP/c11-dev-manifest.txt"
if grep -q 'android:sharedUserId' "$RUNNER_TEMP/c11-dev-manifest.txt"; then exit 1; fi
"$apksigner" verify --verbose --print-certs "$apk" | tee "$report/debug-signature.txt"
"$apksigner" verify --verbose --print-certs "$testapk" | tee "$report/test-signature.txt"
sha256sum "$apk" "$testapk" | tee "$report/apk-sha256.txt"
# apksigner can report the same exact X.500 DN in a different RDN order. Require both
# independently verified APKs to have exactly the expected debug RDNs, one signer, v2,
# and the same full certificate SHA-256 (not merely a similar CN).
python3 - "$report/debug-signature.txt" "$report/test-signature.txt" <<'PY_SIGNATURE' | tee "$report/debug-signature-scope.txt"
import pathlib,re,sys

def checked_certificate(contents):
    def one(prefix):
        values=[line[len(prefix):].strip() for line in contents.splitlines() if line.startswith(prefix)]
        if len(values)!=1:
            raise ValueError(f'Expected exactly one {prefix}')
        return values[0]
    if contents.splitlines().count('Verifies')!=1 or one('Number of signers: ')!='1':
        raise ValueError('Expected one verified signer')
    if one('Verified using v2 scheme (APK Signature Scheme v2): ')!='true':
        raise ValueError('Expected verified APK v2 signature')
    dn=one('Signer #1 certificate DN: ')
    expected={'C=US','O=Android','CN=Android Debug'}
    rdns=[field.strip() for field in dn.split(',')]
    if len(rdns)!=len(expected) or set(rdns)!=expected:
        raise ValueError('Unexpected debug certificate distinguished name')
    digest=one('Signer #1 certificate SHA-256 digest: ')
    if re.fullmatch(r'[0-9a-fA-F]{64}',digest) is None:
        raise ValueError('Invalid certificate SHA-256 digest')
    return digest.lower()

def verify_pair(first,second):
    a,b=checked_certificate(first),checked_certificate(second)
    if a!=b:
        raise ValueError('Debug and instrumentation APK certificates differ')
    return a

if __name__=='__main__':
    values=[pathlib.Path(name).read_text() for name in sys.argv[1:]]
    if len(values)!=2:
        raise SystemExit('Expected the two verified apksigner reports')
    digest=verify_pair(*values)
    print(f'Both APKs: exact C=US, O=Android, CN=Android Debug; v2 verified; one signer; same certificate SHA-256 {digest}')
PY_SIGNATURE

adb="$sdk/platform-tools/adb"
emulator="$sdk/emulator/emulator"
[[ -x "$adb" && -x "$emulator" ]]
# Dedicated runner only. Unlike an existing developer computer, there must be no prior device.
"$adb" start-server
[[ -z "$("$adb" devices | tail -n +2 | sed '/^[[:space:]]*$/d')" ]]
[[ -c /dev/kvm ]]
# Restrict this temporary runner host KVM node to its own user if not already available.
# This is host-side emulator acceleration only, never Android root/permission grants.
if [[ ! -r /dev/kvm || ! -w /dev/kvm ]]; then sudo chown "$(id -u)" /dev/kvm; fi
[[ -r /dev/kvm && -w /dev/kvm ]]
name=c11_dev_api28
image='system-images;android-28;google_apis;x86_64'
printf 'no\n' | "$avdmanager" create avd --name "$name" --package "$image" --device pixel_2
# Fresh private AVD; no camera, microphone, snapshots, physical device or existing app data.
serial=emulator-5556
"$emulator" -avd "$name" -port 5556 -no-window -no-audio -no-boot-anim -no-snapshot -wipe-data \
  -gpu swiftshader -camera-front none -camera-back none -memory 2048 -cores 2 > "$RUNNER_TEMP/c11-emulator.log" 2>&1 &
emu_pid=$!
trap 'kill "$emu_pid" 2>/dev/null || true; wait "$emu_pid" 2>/dev/null || true' EXIT
booted=false
for ((i=0; i<120; i++)); do
  kill -0 "$emu_pid"
  if [[ "$("$adb" -s "$serial" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' || true)" == 1 ]]; then
    booted=true; break
  fi
  sleep 2
done
[[ "$booted" == true ]]
[[ "$("$adb" devices | tail -n +2 | sed '/^[[:space:]]*$/d')" == "$serial"$'\tdevice' ]]
[[ "$("$adb" -s "$serial" shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]]
[[ "$("$adb" -s "$serial" shell getprop ro.build.version.sdk | tr -d '\r')" == 28 ]]
[[ "$("$adb" -s "$serial" shell getprop ro.product.cpu.abi | tr -d '\r')" == x86_64 ]]
printf 'AVD=API 28 x86_64 Google APIs (fresh); device=%s; camera=none\n' "$serial" > "$report/emulator.txt"

# Never upgrade/replace installed packages, grant permissions, set default HOME or start real launcher.
# Device is the verified AVD created above, and all operations use its explicit serial.
existing="$("$adb" -s "$serial" shell pm list packages "$pkg" | tr -d '\r')"
if grep -Fxq "package:$pkg" <<< "$existing" || grep -Fxq "package:$pkg.test" <<< "$existing"; then exit 1; fi
"$adb" -s "$serial" install "$apk"
"$adb" -s "$serial" install -t "$testapk"
timeout 180 "$adb" -s "$serial" shell am instrument -w -r \
  -e class com.cardesk.launcher.blind.BlindDevAcceptanceTest \
  "$pkg.test/androidx.test.runner.AndroidJUnitRunner" | tr -d '\r' | tee "$report/native-test.txt"
# Android's instrumentation command may exit 0 even on test failure; verify the final JUnit result.
grep -Fx 'OK (1 test)' "$report/native-test.txt"
grep -Fx 'INSTRUMENTATION_CODE: -1' "$report/native-test.txt"
if grep -E 'FAILURES!!!|INSTRUMENTATION_FAILED|Process crashed|shortMsg=' "$report/native-test.txt"; then exit 1; fi
# Export only the test-generated bitmap (fixed synthetic bars), never APKs or raw diagnostic data.
"$adb" -s "$serial" exec-out run-as "$pkg" cat files/blind-dev-synthetic-preview.png > "$report/synthetic-preview.png"
python3 - "$report/synthetic-preview.png" <<'PY'
import pathlib,struct,sys
b=pathlib.Path(sys.argv[1]).read_bytes()
assert len(b)>100 and b[:8]==b'\x89PNG\r\n\x1a\n' and b[12:16]==b'IHDR'
assert struct.unpack('>II',b[16:24])==(240,192)
PY
sha256sum "$report/synthetic-preview.png" > "$report/synthetic-preview-sha256.txt"
printf 'PASS: one native instrumentation test; actual decoded synthetic colours; closed and resumed; source not connected.\n' > "$report/result.txt"
