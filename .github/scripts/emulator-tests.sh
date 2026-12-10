#!/usr/bin/env bash
# Runs inside reactivecircus/android-emulator-runner. Library instrumented tests, then the app's UI and flow tests
# from the APKs the build job made (artifact app-test-apks). The app suite is retried once as a whole, for emulator
# flakiness; a test that fails twice fails the job.
set -u
adb="$ANDROID_HOME/platform-tools/adb"
status=0

# Per-test timeout (AndroidJUnitRunner timeout_msec): a hung test fails on its own instead of stalling the job. 5 min is
# above the longest wait inside a test (the paste test allows 180 s for the transfer).
TEST_TIMEOUT_MS=300000
./gradlew :core:security:connectedDebugAndroidTest :core:terminal:connectedDebugAndroidTest --no-daemon --continue \
  -Pandroid.testInstrumentationRunnerArguments.timeout_msec=$TEST_TIMEOUT_MS || status=1
# Benchmark numbers are logged as BENCH lines; surface them as annotations on the run.
"$adb" logcat -d -s TerminalBench:I | grep -o 'BENCH.*' | sed 's/^/::notice::/' || true

# download-artifact drops the common path prefix, so look the APKs up by name.
app_apk=$(find test-apks -name app-debug.apk | head -1)
test_apk=$(find test-apks -name app-debug-androidTest.apk | head -1)
echo "APKs: ${app_apk:-missing} ${test_apk:-missing}"
# The cached AVD can hold an older com.secrm signed with another runner's debug key; installing over it fails and the
# suite would run the stale APKs. Remove both first so each run tests what it just built.
"$adb" uninstall com.secrm >/dev/null 2>&1 || true
"$adb" uninstall com.secrm.test >/dev/null 2>&1 || true
"$adb" install -t -g "$app_apk" && "$adb" install -t "$test_apk" || status=1
if [ "$status" -ne 0 ]; then echo "::error::installing the app or test APK failed; not running the app suite on stale APKs"; exit 1; fi

run_app_tests() {
  "$adb" logcat -c || true
  "$adb" shell am instrument -w -r -e timeout_msec "$TEST_TIMEOUT_MS" \
    -e sshHost 10.0.2.2 -e sshPortA 2222 -e sshPortB 22230 -e sshUser tester -e sshPassword secrm-test \
    -e toxiproxy http://10.0.2.2:8474 \
    com.secrm.test/androidx.test.runner.AndroidJUnitRunner | tee app-tests.txt
  # INSTRUMENTATION_CODE: -1 is RESULT_OK, not a failure.
  ! grep -qE 'FAILURES!!!|INSTRUMENTATION_FAILED|Process crashed' app-tests.txt &&
    grep -q 'OK (' app-tests.txt
}
if ! run_app_tests; then
  echo "::warning::app UI tests failed once; running the suite again"
  "$adb" logcat -d > app-logcat-1.txt || true
  run_app_tests || { status=1; "$adb" logcat -d > app-logcat-2.txt || true; }
fi
exit $status
