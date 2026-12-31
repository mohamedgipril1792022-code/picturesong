P=com.gipril.picturesong
mkdir -p shots
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell pm grant $P android.permission.RECORD_AUDIO
adb shell pm grant $P android.permission.POST_NOTIFICATIONS
adb logcat -c
shot() { adb shell am force-stop $P; adb shell am start -W -n $P/.MainActivity "${@:2}" >/dev/null; sleep ${W:-9}; adb exec-out screencap -p > shots/$1.png; }
shot 01-empty
shot 02-film --es selftest ui
shot 03-play --es selftest ui --ez play true
shot 04-text --es selftest ui --ei sel 2 --es tool text
shot 05-adjust --es selftest ui --ei sel 4 --es tool adjust
shot 06-video --es selftest ui --ei sel 5 --es tool cut
shot 07-song --es selftest ui --es tool song
shot 08-templates --es selftest ui --es tool templates
shot 09-back --es selftest ui --es tool back
shot 10-voice --es selftest ui --es tool voice
shot 11-export --es selftest ui --ez sheet true
shot 12-record --es selftest ui --es tool voice --ez record true
adb shell monkey -p $P --pct-syskeys 0 --pct-appswitch 0 --pct-anyevent 0 --throttle 80 -s 5 -v 2500 > shots/monkey.txt 2>&1
adb exec-out screencap -p > shots/13-after.png
adb shell am force-stop $P
adb shell am start -W -n $P/.MainActivity --es selftest run
for i in $(seq 1 90); do sleep 5; adb logcat -d -s picturesong | grep -qE "SELFTEST (done|failed)" && break; done
adb logcat -d > /tmp/all.log
grep -E " picturesong: |FATAL|AndroidRuntime: [^V]" /tmp/all.log | tail -300 > shots/log.txt
for f in transitions clips frames; do adb exec-out run-as $P cat files/selftest/$f.png > shots/$f.png; done
adb exec-out run-as $P cat files/selftest/copy.mp4 > shots/copy.mp4
true
