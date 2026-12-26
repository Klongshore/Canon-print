#!/bin/bash
# Runs the device tests on an emulator against the pretend printer and scanner.
API=$1; PART=$2; OUT=/tmp/device; mkdir -p $OUT/shots $OUT/printed
SDK=$ANDROID_HOME; export PATH=$SDK/cmdline-tools/latest/bin:$SDK/platform-tools:$SDK/emulator:$PATH
sudo chmod 666 /dev/kvm
export ANDROID_AVD_HOME=/tmp/avd; mkdir -p $ANDROID_AVD_HOME
IMAGE="system-images;android-$API;google_apis;x86_64"
yes | sdkmanager "$IMAGE" emulator platform-tools > /dev/null 2>&1
echo no | avdmanager create avd -n t -k "$IMAGE" -d pixel_6 --force > /dev/null
(emulator -avd t -no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader_indirect -memory 4096 -partition-size 4096 > $OUT/emulator.log 2>&1 &)
timeout 240 adb wait-for-device shell 'while [ "$(getprop sys.boot_completed)" != 1 ]; do sleep 1; done' || { echo "no boot"; tail $OUT/emulator.log; exit 1; }
adb shell settings put global window_animation_scale 0; adb shell settings put global transition_animation_scale 0; adb shell settings put global animator_duration_scale 0
python3 -u tools/pretend_printer.py --out $OUT/printed --sheet-seconds 0.5 > $OUT/printer.log 2>&1 &
python3 -u tools/pretend_scanner.py --host 0.0.0.0 --port-offset 10000 --report $OUT/scanner.json > $OUT/scanner.log 2>&1 &
SCAN=$!
adb install -r -g app/build/outputs/apk/debug/app-debug.apk; adb install -r -g app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
P=io.github.klongshore.flipside
adb logcat -c
if [ "$PART" != extras ]; then
timeout 480 adb shell am instrument -w -e numShards 2 -e shardIndex $PART $P.test/androidx.test.runner.AndroidJUnitRunner 2>&1 | tee $OUT/result.txt | tail -60 | cut -c1-300
adb logcat -d -v brief '*:W' | grep -iE 'AndroidRuntime|flipside|PrintSpooler' | tail -300 > $OUT/logcat.txt
adb pull /sdcard/Android/data/$P/files/shots $OUT/ > /dev/null 2>&1
kill $SCAN; grep -q '^OK (' $OUT/result.txt; exit
fi
# The same pictures in the shape of a tablet, in the dark.
adb shell wm size 1600x2560; adb shell wm density 280; adb shell cmd uimode night yes; adb shell rm -rf /sdcard/Android/data/$P/files/shots
timeout 200 adb shell am instrument -w -e class "$P.DeviceTest#homeScreen_opened_showsThePrinterIsReady,$P.DeviceTest#fivePhotos_sharedAndPrintedTwoSided_useThreeSheets,$P.DeviceTest#statusScreen_opened_showsInkLevels" $P.test/androidx.test.runner.AndroidJUnitRunner | tee $OUT/result-tablet.txt | tail -5
mkdir -p $OUT/tablet; adb pull /sdcard/Android/data/$P/files/shots $OUT/tablet/ > /dev/null 2>&1
adb shell wm size reset; adb shell wm density reset; adb shell cmd uimode night no
# The version people install is shrunk, so walk through that one too.
adb uninstall $P > /dev/null
BT=$(ls -d $SDK/build-tools/* | sort -V | tail -1); keytool -genkeypair -keystore /tmp/t.jks -storepass testing -alias t -keyalg RSA -dname CN=t -validity 9 2> /dev/null
$BT/apksigner sign --ks /tmp/t.jks --ks-pass pass:testing --out /tmp/r.apk app/build/outputs/apk/release/app-release-unsigned.apk
adb install /tmp/r.apk; python3 ci/walk_release.py $OUT/shots | tee $OUT/release.txt; W=${PIPESTATUS[0]}
kill $SCAN; sleep 1
grep -q '^OK (' $OUT/result-tablet.txt && [ $W = 0 ]
