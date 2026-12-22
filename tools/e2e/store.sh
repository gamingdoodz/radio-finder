#!/bin/bash
# Im Emulator: Store-Bilder aufnehmen und nach store-out/ holen
export GITHUB_RUN_NUMBER=550   # wie die neueste Version, damit kein Update-Hinweis erscheint
mkdir -p store-out
adb logcat -c
gradle connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=de.gamingdoodz.radiofinder.EndToEndTest#store --no-daemon > gradle.log 2>&1
for f in $(adb shell ls /data/local/tmp | grep '^store-.*png'); do adb pull /data/local/tmp/$f store-out/ >/dev/null; done
ls -la store-out; grep -E "^e: |FAILED|Tests" gradle.log | head
exit 0
