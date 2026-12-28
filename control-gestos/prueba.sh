#!/bin/bash
# Prueba de humo en emulador: abre la app, prende el control y revisa que no truene.
mkdir -p prueba; P=mx.guillermo.gestos
adb install -r apk/app-debug.apk
adb shell pm grant $P android.permission.CAMERA
adb shell pm grant $P android.permission.POST_NOTIFICATIONS
adb shell settings put global hide_error_dialogs 1
adb shell input keyevent HOME; sleep 20
adb logcat -c
adb shell am start -W -n $P/.MainActivity; sleep 4
adb shell uiautomator dump /sdcard/u.xml; adb pull /sdcard/u.xml prueba/u.xml
at() { python3 - "$1" <<'PY'
import re,sys
t=open('prueba/u.xml',encoding='utf8').read()
m=re.search(r'text="[^"]*'+sys.argv[1]+r'[^"]*"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',t)
a=list(map(int,m.groups())); print((a[0]+a[2])//2,(a[1]+a[3])//2)
PY
}
MODO=$(at 'Cursor con'); INI=$(at 'Iniciar'); CAL=$(at 'Calibrar ojos')
shot() { adb exec-out screencap -p > prueba/$1.png; }
shot 1-inicio
adb shell settings put secure enabled_accessibility_services $P/$P.ControlService
adb shell settings put secure accessibility_enabled 1; sleep 4
adb shell input tap $MODO; sleep 1
adb shell input tap $INI; sleep 12; shot 2-control
adb shell dumpsys activity services $P | grep -E 'ControlService|isForeground' | tee prueba/servicio.txt
adb shell input keyevent HOME; sleep 6; shot 3-segundo-plano
adb shell dumpsys media.camera | grep -iE 'Client package|Device .* is open' | tee prueba/camara.txt
adb shell am start -n $P/.MainActivity; sleep 3
adb shell input tap $CAL; sleep 10; shot 4-calibrar
adb shell am start --activity-clear-task -n $P/.MainActivity; sleep 5
adb shell uiautomator dump /sdcard/u.xml; adb pull /sdcard/u.xml prueba/u.xml; PRU=$(at 'Grabar una prueba')
adb shell settings delete secure enabled_accessibility_services; sleep 1; adb shell settings put secure enabled_accessibility_services $P/$P.ControlService; sleep 4
adb shell input tap $PRU; sleep 8; shot 5-prueba
adb shell input tap 500 1200; sleep 2; shot 6-blanco
adb logcat -d > prueba/logcat.txt
grep -E 'FATAL EXCEPTION|Gestos  *:|E Gestos' -A12 prueba/logcat.txt | tee prueba/errores.txt
! grep -q 'FATAL EXCEPTION' prueba/logcat.txt
adb install -r apk/app-debug-androidTest.apk
adb logcat -c
# Al arrancar, la prueba reinicia la app: hay que volver a prender el servicio ya con ella corriendo.
( for i in 1 2 3 4; do sleep 12; adb shell pidof $P >/dev/null || continue; adb shell dumpsys accessibility | grep -q 'Bound services:{Service.*Gestos' && break; adb shell settings delete secure enabled_accessibility_services; sleep 1; adb shell settings put secure enabled_accessibility_services $P/$P.ControlService; done ) &
adb shell am instrument -w $P.test/androidx.test.runner.AndroidJUnitRunner | tee prueba/modelo.txt
adb logcat -d | grep GestosPrueba | tee -a prueba/modelo.txt
grep -q 'OK (2 tests)' prueba/modelo.txt || exit 1
! grep -q 'FATAL EXCEPTION' prueba/logcat.txt
