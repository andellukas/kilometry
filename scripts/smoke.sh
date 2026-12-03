#!/bin/bash
# Test na emulátoru: (1) vydané APK – spuštění bez oprávnění i s nimi, nastavení, žádný pád;
# (2) ladicí APK s ukázkovými daty – snímky obrazovek všech částí aplikace.
REL=$(ls app/build/outputs/apk/release/*.apk | head -1)
DBG=$(ls app/build/outputs/apk/debug/*.apk | head -1)
PKG=cz.kilometry
ACT=$PKG/cz.kilometry.android.MainActivity
LOG=/tmp/app.log
: > $LOG
mkdir -p shots
shot() { adb exec-out screencap -p > "shots/$1.png"; echo "snímek: $1"; }
swipe_left() { adb shell input swipe 640 760 80 760 200; sleep 2; }
swipe_right() { adb shell input swipe 80 760 640 760 200; sleep 2; }
dump() { adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb shell cat /sdcard/ui.xml | tr '>' '\n'; }
ui_has() { dump | grep -q "$1"; }
tapb() { set -- $(echo "$1" | grep -o 'bounds="[^"]*"' | head -1 | grep -o '[0-9]\+'); [ -n "$4" ] && adb shell input tap $(( ($1+$3)/2 )) $(( ($2+$4)/2 )); }
tap_desc() { tapb "$(dump | grep "content-desc=\"$1\"" | head -1)"; }
tap_text() { tapb "$(dump | grep "text=\"$1" | head -1)"; }
tap_exact() { tapb "$(dump | grep "text=\"$1\"" | head -1)"; }
grant() { for p in ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION ACCESS_BACKGROUND_LOCATION POST_NOTIFICATIONS; do adb shell pm grant $PKG android.permission.$p 2>/dev/null; done; adb shell dumpsys deviceidle whitelist +$PKG >/dev/null; }
check() { adb logcat -d >> $LOG; adb logcat -c; adb shell pidof $PKG >/dev/null && echo "OK: proces běží ($1)" || echo "CHYBA: proces neběží ($1)"; }

adb install -r "$REL"; adb logcat -c
adb shell am start -W -n $ACT; sleep 8; check "první spuštění"
ui_has "Dokončete nastavení" && echo "OK: průvodce nastavením"
shot 1-pruvodce
grant; adb shell am force-stop $PKG
adb shell am start -W -n $ACT; sleep 10; check "s oprávněními"
ui_has "Vše funguje" && echo "OK: Vše funguje"
ui_has "Dokončete nastavení" && echo "CHYBA: průvodce nezmizel" || echo "OK: průvodce po dokončení zmizel"
adb shell dumpsys activity services $PKG | grep -q "isForeground=true" && echo "OK: sledování běží na pozadí"
tap_desc "Nastavení"; sleep 3; check "nastavení"; ui_has "Jan Wáclav" && echo "OK: přednastavené jméno"
adb shell input keyevent KEYCODE_BACK; sleep 1

adb uninstall $PKG >/dev/null; adb install "$DBG"; grant
adb shell am broadcast -n $PKG/cz.kilometry.android.DemoReceiver >/dev/null; sleep 2
adb shell am start -W -n $ACT; sleep 8; check "ukázková data"
shot 2-prehled
ui_has "Ještě nastavit" && echo "POZN: emulátor nepovolil běh na pozadí"
ui_has "Byla to pracovní jízda" && echo "OK: na Přehledu je jízda k potvrzení"
# přání k svátku a narozeninám (vynuceno ladicím spouštěčem)
adb shell am broadcast -n $PKG/cz.kilometry.android.CelebrateReceiver --es kind svatek >/dev/null; sleep 2
adb shell dumpsys notification --noredact | grep -q "Všechno nejlepší k svátku" && echo "OK: oznámení o svátku přišlo" || echo "CHYBA: oznámení o svátku nepřišlo"
adb shell am broadcast -n $PKG/cz.kilometry.android.CelebrateReceiver --es kind birthday >/dev/null; sleep 2
adb shell dumpsys notification --noredact | grep -q "narozeninám" && echo "OK: oznámení k narozeninám přišlo" || echo "CHYBA: oznámení k narozeninám nepřišlo"
swipe_left; check "plocha Jízdy"; shot 3-jizdy
ui_has "Jízdy v " && echo "OK: přejetí prstem na Jízdy" || echo "CHYBA: přejetí prstem na Jízdy nefunguje"
swipe_left; ui_has "2 / " && echo "OK: další plocha jízd" || echo "CHYBA: druhá plocha jízd"
tap_exact "Odesílání"; sleep 2; check "plocha Odesílání"; shot 4-odesilani
ui_has "Odkud a kam se jelo" && echo "OK: plocha Odesílání" || echo "CHYBA: plocha Odesílání"
ui_has "info@vyskovepraceandel.cz" && echo "OK: zobrazen firemní e-mail" || echo "CHYBA: firemní e-mail se nezobrazil"
ui_has "zkušební provoz" && echo "OK: poznámka o zkušebním provozu" || echo "CHYBA: poznámka o zkušebním provozu chybí"
swipe_right; ui_has "Jízdy v " && echo "OK: přejetí prstem zpět" || echo "CHYBA: přejetí zpět"
tap_exact "Jízdy"; sleep 2; ui_has "Jízdy v " && echo "OK: spodní lišta – Jízdy"
tap_text "Stavba Slavkov"; sleep 2; check "detail jízdy"; shot 5-detail-jizdy
tap_desc "Přejmenovat místo"; sleep 2; check "místo"; shot 6-misto
adb shell input keyevent KEYCODE_BACK; sleep 1
adb shell input keyevent KEYCODE_BACK; sleep 1
ui_has "Byla to pracovní jízda" && echo "OK: tlačítko zpět vede na Přehled"
ui_has "Dobr" && echo "OK: pozdrav"
tap_desc "Nastavení"; sleep 2; check "nastavení"; shot 7-nastaveni
adb shell dumpsys input_method | grep -q "mInputShown=true" && echo "CHYBA: v Nastavení samo vyskočila klávesnice" || echo "OK: Nastavení bez klávesnice"
adb shell input keyevent KEYCODE_BACK; sleep 1
ui_has "Vaše jméno" && { adb shell input keyevent KEYCODE_BACK; sleep 1; }
tap_exact "Pracovní"; sleep 1; ui_has "Uloženo jako pracovní" && echo "OK: potvrzení po klepnutí"; check "zařazení jedním klepnutím"; shot 8-po-zarazeni
sleep 5
tap_exact "Soukromá"; sleep 6; check "výzva k pojmenování"; shot 8b-pojmenovat
ui_has "Jak se jmenuje tahle akce" && echo "OK: výzva Pojmenujte akci" || echo "CHYBA: výzva k pojmenování akce chybí"
tap_exact "Pojmenovat"; sleep 2; shot 8c-nazev-akce; check "název akce"
adb shell input text "Hala%sBrno"; sleep 1; tap_exact "Uložit"; sleep 3
ui_has "Hala Brno" && echo "OK: akce pojmenována a je vidět" || echo "CHYBA: název akce se neukázal"
ui_has "Vše je hotovo" && echo "OK: po odpovědích karta Vše je hotovo"; shot 8d-vse-hotovo
# pozdrav na svátek a narozeniny – změna data v emulátoru (jen pro snímek, logika má vlastní test)
adb root >/dev/null 2>&1; sleep 1
adb shell "su 0 toybox date 062409002026.00" 2>/dev/null || adb shell "date 062409002026.00" 2>/dev/null || adb shell "su 0 date 062409002026.00" 2>/dev/null
adb shell am force-stop $PKG; adb shell am start -W -n $ACT; sleep 5; shot 15-svatek-pozdrav
adb shell "su 0 toybox date 030209002027.00" 2>/dev/null || adb shell "date 030209002027.00" 2>/dev/null || adb shell "su 0 date 030209002027.00" 2>/dev/null
adb shell am force-stop $PKG; adb shell am start -W -n $ACT; sleep 5; shot 16-narozeniny-pozdrav
adb shell "su 0 toybox date 120310002026.00" 2>/dev/null || adb shell "date 120310002026.00" 2>/dev/null || true
adb shell am force-stop $PKG; adb shell am start -W -n $ACT; sleep 4
adb shell cmd uimode night yes 2>/dev/null; sleep 3; adb shell am force-stop $PKG; adb shell am start -W -n $ACT; sleep 6; check "tmavý režim"; shot 9-tmavy
adb shell cmd uimode night no 2>/dev/null
# malý telefon (360 × 640 dp) – vše se musí vejít bez posouvání
adb shell wm size 720x1280; adb shell wm density 320; sleep 3
# čistý stav, ať je zaručená jízda k potvrzení (jinak zbydou data z dřívějších kroků)
adb shell pm clear $PKG >/dev/null; grant
adb shell settings put secure location_mode 3 >/dev/null 2>&1
adb shell am broadcast -n $PKG/cz.kilometry.android.DemoReceiver >/dev/null; sleep 2
adb shell am start -W -n $ACT; sleep 6; check "malý displej"; shot 10-maly-prehled
shot 10b-maly-potvrzeni
ui_has "Soukromá" && echo "OK: malý displej – tlačítka odpovědi viditelná" || echo "CHYBA: malý displej – tlačítka se nevešla"
swipe_left; ui_has "Jízdy v " && echo "OK: malý displej – přejetí prstem" || echo "CHYBA: malý displej – přejetí"; shot 11-maly-jizdy
swipe_left; shot 12-maly-odesilani
adb shell wm size reset; adb shell wm density reset
# velké písmo (nastavení telefonu) – nic se nesmí rozpadnout
adb shell settings put system font_scale 1.3; sleep 2
adb shell am force-stop $PKG; adb shell am start -W -n $ACT; sleep 6; check "velké písmo"; shot 13-velke-pismo
swipe_left; shot 14-velke-pismo-jizdy
adb shell settings put system font_scale 1.0
echo "=== CHYBY APLIKACE ==="
grep -E "FATAL EXCEPTION|AndroidRuntime: (Process|Caused by|java|	at cz)" $LOG | grep -A20 "Process: $PKG" | head -60
if grep -A1 "FATAL EXCEPTION" $LOG | grep -q "Process: $PKG"; then echo "TEST SELHAL: aplikace spadla"; exit 1; fi
echo "TEST PROŠEL: žádný pád"
