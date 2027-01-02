#!/bin/bash
# Im Emulator: Test laufen lassen, danach nur unsere Messzeilen ausgeben
adb logcat -G 16M 2>/dev/null
adb logcat -c
T=${1:-durchlauf}
gradle connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=de.gamingdoodz.radiofinder.EndToEndTest#$T --no-daemon --stacktrace > gradle.log 2>&1
code=$?
adb logcat -d -s E2E:I HRTEST:I AndroidRuntime:E > e2e.log
grep " SHOT " e2e.log | sed "s/^.*E2E *: //" | cut -c1-3100
grep -E "CHECK|GENRE|MIXE|AUTO|ALLES|MONKEY|TESTFEHLER|HRTEST|SELBSTTEST|CMD |== Phase|== UI|== Dauer|TITELWECHSEL|BALKEN|UI:|SWITCH|== Sender|nicht gefunden|SUMMARY" e2e.log
echo "--- Sprache oder Stille ---"
grep -E "sound=TALK|play=false|title=[^|]*(Werbung|Radio|FM)" e2e.log | sed "s/^.*E2E *: //" | cut -c1-170 | head -150
grep -E "^e: |What went wrong|FAILED|BUILD|Tests" gradle.log | head -20
echo "--- Testfehler ---"
grep -h -A12 "<failure" app/build/outputs/androidTest-results/connected/*/*.xml app/build/outputs/androidTest-results/connected/*.xml 2>/dev/null | cut -c1-260 | head -30
exit 0
