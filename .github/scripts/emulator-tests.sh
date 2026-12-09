#!/usr/bin/env bash
# Runs inside reactivecircus/android-emulator-runner. Library instrumented tests, then the app's UI and flow tests
# from the APKs the build job made (artifact app-test-apks). The app suite is retried once as a whole, for emulator
# flakiness; a test that fails twice fails the job.
set -u
adb="$ANDROID_HOME/platform-tools/adb"
status=0

./gradlew :core:security:connectedDebugAndroidTest :core:terminal:connectedDebugAndroidTest --no-daemon --continue || status=1
# Benchmark numbers are logged as BENCH lines; surface them as annotations on the run.
"$adb" logcat -d -s TerminalBench:I | grep -o 'BENCH.*' | sed 's/^/::notice::/' || true

"$adb" install -r -t -g test-apks/app-debug.apk && "$adb" install -r -t test-apks/app-debug-androidTest.apk || status=1

run_app_tests() {
  "$adb" logcat -c || true
  "$adb" shell am instrument -w -r \
    -e sshHost 10.0.2.2 -e sshPortA 2222 -e sshPortB 22230 -e sshUser tester -e sshPassword secrm-test \
    -e toxiproxy http://10.0.2.2:8474 \
    com.secrm.test/androidx.test.runner.AndroidJUnitRunner | tee app-tests.txt
  ! grep -qE 'FAILURES!!!|INSTRUMENTATION_FAILED|Process crashed|INSTRUMENTATION_CODE: -1$' app-tests.txt &&
    grep -q 'OK (' app-tests.txt
}
if ! run_app_tests; then
  echo "::warning::app UI tests failed once; running the suite again"
  "$adb" logcat -d > app-logcat-1.txt || true
  run_app_tests || { status=1; "$adb" logcat -d > app-logcat-2.txt || true; }
fi
exit $status
