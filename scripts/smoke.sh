#!/bin/bash
# Kouřový test na emulátoru: instalace release APK, spuštění, udělení oprávnění, výpis pádů.
APK=$(ls app/build/outputs/apk/release/*.apk | head -1)
PKG=cz.kilometry
adb install -r "$APK"
adb logcat -c
adb shell am start -W -n $PKG/cz.kilometry.android.MainActivity
sleep 12
echo "=== PO SPUŠTĚNÍ ==="
adb logcat -d | grep -E "AndroidRuntime|FATAL|Kilometry|$PKG" | head -80
adb shell pidof $PKG && echo "PROCES BĚŽÍ" || echo "PROCES NEBĚŽÍ"
for p in ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION ACCESS_BACKGROUND_LOCATION POST_NOTIFICATIONS; do adb shell pm grant $PKG android.permission.$p 2>/dev/null; done
adb shell dumpsys deviceidle whitelist +$PKG
adb logcat -c
adb shell am start -W -n $PKG/cz.kilometry.android.MainActivity
sleep 15
echo "=== S OPRÁVNĚNÍMI ==="
adb logcat -d | grep -E "AndroidRuntime|FATAL|Kilometry|$PKG" | head -80
adb shell pidof $PKG && echo "PROCES BĚŽÍ" || echo "PROCES NEBĚŽÍ"
adb shell dumpsys activity services $PKG | grep -E "ServiceRecord|isForeground" | head
adb exec-out screencap -p > shot.png
echo "=== SCREENSHOT BASE64 ==="; base64 -w0 shot.png; echo; echo "=== KONEC ==="
