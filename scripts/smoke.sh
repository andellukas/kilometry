#!/bin/bash
# Kouřový test na emulátoru: instalace release APK, spuštění bez oprávnění i s nimi,
# otevření nastavení, kontrola, že aplikace nespadla. Při pádu test selže.
APK=$(ls app/build/outputs/apk/release/*.apk | head -1)
PKG=cz.kilometry
ACT=$PKG/cz.kilometry.android.MainActivity
LOG=/tmp/app.log
: > $LOG
shot() { echo "=== SCREENSHOT $1 ==="; adb exec-out screencap -p | base64 -w0; echo; echo "=== /SCREENSHOT ==="; }
ui_has() { adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb shell cat /sdcard/ui.xml | grep -q "$1"; }
tap_desc() {
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
  B=$(adb shell cat /sdcard/ui.xml | tr '>' '\n' | grep "content-desc=\"$1\"" | grep -o 'bounds="[^"]*"' | head -1 | grep -o '[0-9]\+')
  set -- $B; [ -n "$4" ] && adb shell input tap $(( ($1+$3)/2 )) $(( ($2+$4)/2 ))
}
check() { adb logcat -d >> $LOG; adb logcat -c; adb shell pidof $PKG >/dev/null && echo "OK: proces běží ($1)" || echo "CHYBA: proces neběží ($1)"; }

adb install -r "$APK"
adb logcat -c
adb shell am start -W -n $ACT; sleep 8; check "první spuštění bez oprávnění"
ui_has "Sledování nefunguje" && echo "OK: zobrazen požadavek na oprávnění"
shot bez-opravneni
for p in ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION ACCESS_BACKGROUND_LOCATION POST_NOTIFICATIONS; do adb shell pm grant $PKG android.permission.$p 2>/dev/null; done
adb shell dumpsys deviceidle whitelist +$PKG
adb shell am force-stop $PKG
adb shell am start -W -n $ACT; sleep 12; check "spuštění s oprávněními"
ui_has "Sledování aktivní" && echo "OK: stav Sledování aktivní"
adb shell dumpsys activity services $PKG | grep -q "isForeground=true" && echo "OK: služba sledování běží na popředí"
shot hlavni
tap_desc "Nastavení"; sleep 3; check "dialog nastavení"
ui_has "Odesílání z vašeho e-mailu" && echo "OK: nastavení otevřeno"
shot nastaveni
adb shell input keyevent KEYCODE_BACK; sleep 2
adb shell am start -W -a android.intent.action.MAIN -c android.intent.category.HOME >/dev/null; sleep 3
adb shell am start -W -n $ACT; sleep 4; check "návrat do aplikace"
echo "=== CHYBY APLIKACE ==="
grep -E "FATAL EXCEPTION|AndroidRuntime: (Process|Caused by|java|	at cz)" $LOG | grep -B2 -A20 "Process: $PKG" | head -60
if grep -A1 "FATAL EXCEPTION" $LOG | grep -q "Process: $PKG"; then echo "TEST SELHAL: aplikace spadla"; exit 1; fi
echo "TEST PROŠEL: žádný pád"
