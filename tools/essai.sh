#!/bin/bash
# Essai sur téléphone virtuel : TV, radio, radio en arrière-plan, captures.
mkdir -p sortie; P=org.cefs.tvradio
tap(){ adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb pull -q /sdcard/u.xml u.xml >/dev/null
 xy=$(python3 - "$1" <<'PY'
import re,sys
s=open('u.xml',encoding='utf8').read()
for n in re.findall(r'<node [^>]*>',s):
    if 'resource-id="org.cefs.tvradio:id/%s"'%sys.argv[1] in n:
        a=list(map(int,re.findall(r'\d+',re.search(r'bounds="([^"]*)"',n).group(1)))); print((a[0]+a[2])//2,(a[1]+a[3])//2); break
PY
); echo "tap $1 -> $xy"; adb shell input tap $xy; }
cap(){ adb exec-out screencap -p > sortie/$1.png; }
etat(){ echo "== $1"; adb shell dumpsys media_session | grep -A12 "CEFS Radio" | grep -E "active=|state=" ; adb shell dumpsys activity services $P | grep -E "isForeground|types="; adb shell dumpsys audio | grep -iE "player.*state:started" | tail -3; }
{
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell pm grant $P android.permission.POST_NOTIFICATIONS
adb logcat -c
adb shell am start -W -n $P/org.cefs.tv.MainActivity; sleep 45; cap 1-tv
echo "== page TV"; adb logcat -d | grep -iE "chromium|cr_|WebView" | grep -v MediaSession | tail -60
SOCK=$(adb shell cat /proc/net/unix | grep -o 'webview_devtools_remote_[0-9]*' | head -1); adb forward tcp:9222 localabstract:$SOCK; curl -s -m 10 localhost:9222/json | head -40
tap ongletRadio; sleep 2; cap 2-radio-prete
tap radioBouton; sleep 20; cap 3-radio-direct; etat "radio au premier plan"
tap radioStats; sleep 15; cap 31-stats; etat "statistiques ouvertes"; adb shell input keyevent BACK; sleep 2
adb shell input keyevent HOME; sleep 15; etat "radio en arriere-plan"
adb shell cmd statusbar expand-notifications; sleep 3; cap 4-notification; adb shell cmd statusbar collapse
adb shell input keyevent POWER; sleep 20; etat "ecran eteint"; adb shell input keyevent WAKEUP; adb shell wm dismiss-keyguard
adb shell am start -n $P/org.cefs.tv.MainActivity; sleep 4; cap 5-retour
tap ongletTv; sleep 15; cap 6-tv-apres-radio; etat "retour TV (radio arretee)"
echo "== journal"; adb logcat -d -s CEFSTV; echo "== erreurs"; adb logcat -d | grep -E "FATAL|AndroidRuntime|MediaPlayer.*rror|ForegroundService.*Exception" | tail -40
adb shell input tap 556 198; sleep 8; cap 7-programme
for i in 1 2; do adb shell pm clear $P >/dev/null; adb shell pm grant $P android.permission.POST_NOTIFICATIONS; adb logcat -c
case $i in 1) D=0.5; F=1.1;; 2) D=1.5; F=1.0;; esac
adb shell "am start -n $P/org.cefs.tv.MainActivity; sleep $D; settings put system font_scale $F"; sleep 30; cap demarrage-$i; echo "demarrage $i"; adb logcat -d -s CEFSTV | grep CEFSTV; done
adb shell svc wifi disable; adb shell svc data disable; sleep 3; adb shell am force-stop $P; adb shell am start -n $P/org.cefs.tv.MainActivity; sleep 12; cap sans-reseau
adb shell svc wifi enable; adb shell svc data enable; sleep 15; tap retry; sleep 20; cap reessayer; adb logcat -d -s CEFSTV | tail -3
echo "== fin"
} > sortie/essai.txt 2>&1
exit 0
