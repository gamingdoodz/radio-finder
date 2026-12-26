#!/bin/bash
# Im Emulator: App starten, Standort setzen, Bildschirmfotos machen (nur zum Ansehen der Oberfläche)
mkdir -p shots
gradle installDebug --no-daemon > gradle.log 2>&1 || { tail -30 gradle.log; exit 0; }
PKG=$(adb shell pm list packages | grep hitradar | head -1 | cut -d: -f2 | tr -d '\r')
echo "PKG=$PKG"
adb shell pm grant $PKG android.permission.ACCESS_COARSE_LOCATION
adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS
adb emu geo fix 11.58 48.14
adb shell cmd uimode night yes
adb shell monkey -p $PKG -c android.intent.category.LAUNCHER 1 > /dev/null 2>&1
sleep 45
pip install -q pillow > /dev/null 2>&1
shot() { adb exec-out screencap -p > "shots/$1.png"
  python3 -c "
import sys,base64
from PIL import Image
im=Image.open('shots/$1.png').convert('RGB'); im=im.resize((540,im.height*540//im.width)); im.save('shots/$1.jpg',quality=55)
b=base64.b64encode(open('shots/$1.jpg','rb').read()).decode()
print('B64BEGIN $1')
for i in range(0,len(b),3000): print('B64 '+b[i:i+3000])
print('B64END')
"; }
tap() { # tap <text-or-desc>
  adb shell uiautomator dump /sdcard/u.xml > /dev/null 2>&1; adb pull /sdcard/u.xml u.xml > /dev/null 2>&1
  python3 - "$1" <<'P' > tap.txt
import re,sys
x=open('u.xml',encoding='utf-8').read(); k=sys.argv[1]
for m in re.finditer(r'<node [^>]*>',x):
    n=m.group(0)
    if re.search(r'(text|content-desc)="%s[^"]*"'%re.escape(k),n):
        b=re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',n)
        if b: a=list(map(int,b.groups())); print((a[0]+a[2])//2,(a[1]+a[3])//2); break
P
  grep -o 'content-desc="[^"]\+"' u.xml | sort -u | head -25 | tr '\n' ' '; echo
  read X Y < tap.txt; echo "tap $1 -> $X $Y"; [ -n "$X" ] && adb shell input tap $X $Y; sleep 2
}
tap "Überspringen"; sleep 3; shot 1-start
tap "Hörwelt"; sleep 25; shot 1b-hoerwelt; adb shell input swipe 270 900 270 300; sleep 2; shot 1c-hoerwelt-unten
tap "Verkehr und Nachrichten"; shot 2-auswahl
tap "Verkehr in deiner"; sleep 6; shot 3-vorlesen; sleep 8; shot 4-vorlesen-spaeter
adb logcat -d -s TextToSpeech:* > tts.log 2>&1; tail -5 tts.log
adb shell input keyevent KEYCODE_BACK
adb shell monkey -p $PKG -c android.intent.category.LAUNCHER 1 > /dev/null 2>&1; sleep 8; tap "Mehr"; sleep 2; shot 5-mehr; adb shell input swipe 270 900 270 300; sleep 1; shot 5b-mehr-unten
tap "Mix-Regeln"; sleep 2; shot 6-mixregeln
adb shell run-as $PKG cat shared_prefs/hitmix.xml 2>/dev/null | grep -o "NOTIZ | Verkehr[^&]*" | head -3
exit 0
