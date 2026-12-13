#!/bin/bash
# Im Emulator: Test laufen lassen, danach nur unsere Messzeilen ausgeben
adb logcat -c
gradle connectedDebugAndroidTest --no-daemon --stacktrace > gradle.log 2>&1
code=$?
adb logcat -d -s E2E:I AndroidRuntime:E > e2e.log
grep -E "== Phase|SUMMARY" e2e.log
tail -n 30 gradle.log | grep -E "FAIL|BUILD|Tests" 
exit 0
