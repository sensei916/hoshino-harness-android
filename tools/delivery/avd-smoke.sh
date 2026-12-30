#!/usr/bin/env bash
# Test a fresh, task-specific AVD. Does not sign in or touch a connected phone.
set -eu -o pipefail
: "${ANDROID_HOME:?Android SDK required}"
base=$(pwd)
apk=${1:-}
abi=${2:-arm64-v8a}
api=${3:-30}
flavor=${4:-default}
attempt=${5:-1}
case "$abi" in arm64-v8a) arch=arm64;;x86_64) arch=x86_64;;*) exit 2;;esac
root="$base/.research/m4-avd/$arch-$api-$attempt"
out="$base/dist/checks/avd/$arch-$api-$attempt"
[[ "$attempt" =~ ^[0-9]+$ && "$api" =~ ^[0-9]+$ && "$flavor" =~ ^[a-z_0-9]+$ ]] || exit 2
if test -d "$root"; then echo "Select a new attempt number for an isolated AVD";exit 3;fi
mkdir -p "$root" "$out"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
export ANDROID_AVD_HOME="$root/avd" ANDROID_EMULATOR_HOME="$root" ANDROID_USER_HOME="$root"
export HOME="$root" ANDROID_PREFS_ROOT="$root" XDG_RUNTIME_DIR="$root/xdg"
export PATH="$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$PATH"
export ANDROID_EMULATOR_USE_SYSTEM_LIBS=1 ANDROID_I_WANT_MY_TCG=yes
export ANDROID_ADB_SERVER_PORT=5037
export ANDROID_EMULATOR_DISABLE_UPDATE_CHECK=1
export ANDROID_EMULATOR_WAIT_TIME_BEFORE_KILL=8
name="Harness_${arch}_${api}"
avd="$ANDROID_AVD_HOME/$name.avd"
system="system-images/android-$api/$flavor/$abi"
test -f "$ANDROID_HOME/$system/system.img"
mkdir -p "$avd" "$XDG_RUNTIME_DIR" "$HOME/.android"
chmod 700 "$root" "$XDG_RUNTIME_DIR"
cat >"$ANDROID_AVD_HOME/$name.ini" <<AVD
avd.ini.encoding=UTF-8
path=$avd
target=android-$api
AVD
cat >"$avd/config.ini" <<AVD
AvdId=$name
avd.ini.displayname=Harness
avd.ini.encoding=UTF-8
abi.type=$abi
disk.dataPartition.size=4096M
fastboot.forceColdBoot=yes
fastboot.forceFastBoot=no
hw.cpu.arch=$arch
hw.cpu.ncore=2
hw.ramSize=2048
hw.gpu.enabled=yes
hw.gpu.mode=swiftshader
hw.keyboard=yes
hw.lcd.density=220
hw.lcd.height=1160
hw.lcd.width=540
hw.mainKeys=no
hw.camera.back=none
hw.camera.front=none
hw.audioInput=no
hw.sdCard=no
image.sysdir.1=$system/
runtime.network.latency=none
runtime.network.speed=full
tag.id=$flavor
tag.display=Android
vm.heapSize=256
AVD
serial=emulator-5584
dev(){ timeout 900 adb -P 5037 -s "$serial" "$@"; }
# Only use an isolated test host. Never select a physical device or an existing emulator.
if adb -P 5037 devices 2>/dev/null |grep -qE '^(emulator-[0-9]+|[^ ]+[[:space:]]+(device|unauthorized|offline))';then
    echo 'Please use a separate test environment without connected devices';exit 2
fi
cleanup(){
    if test -n "${pid:-}" && kill -0 "$pid" 2>/dev/null;then
        timeout 12 adb -P 5037 -s "$serial" emu kill >/dev/null 2>&1 || kill "$pid" 2>/dev/null || true
    fi
    adb -P 5037 kill-server >/dev/null 2>&1 || true
}
trap cleanup EXIT
adb -P 5037 start-server >/dev/null
echo "AVD $name, $system"
emulator -version 2>&1 | grep -m1 'Android emulator version' || true
# Do not record tokens, grpc auth paths, guest content or system logs.
emulator -avd "$name" -port 5584 -no-window -no-audio -no-snapshot -no-boot-anim -no-metrics \
    -gpu swiftshader -show-kernel -accel off -cores 2 -memory 2048 \
    > >(grep --line-buffered -viE 'key|token|grpc|auth|bearer|password|secret|credentials|fingerprint|serialno|command line|cookie' | grep --line-buffered -E '^(INFO|ERROR|WARNING)|Kernel panic|init: (starting service|starting up|starting second stage)|boot_completed|Boot completed|Out of memory'>"$root/engine.log") 2>&1 &
pid=$!
start=$SECONDS
next=0
while (( SECONDS-start < 5400 ));do
    if [[ -f "$root/stop" ]];then exit 5;fi
    if (( SECONDS >= next ));then
        status=$(timeout 8 adb -P 5037 -s "$serial" get-state 2>/dev/null || true)
        anim=$(timeout 10 adb -P 5037 -s "$serial" shell getprop init.svc.bootanim 2>/dev/null |tr -dc 'a-z_' || true)
        zygote=$(timeout 10 adb -P 5037 -s "$serial" shell getprop init.svc.zygote 2>/dev/null |tr -dc 'a-z_' || true)
        printf 'boot t=%ss adb=%s bootanim=%s zygote=%s\n' "$((SECONDS-start))" "${status:--}" "${anim:--}" "${zygote:--}"
        next=$((SECONDS+60))
    fi
    if ! kill -0 "$pid" 2>/dev/null;then
        echo "Emulator stopped during startup."
        wait "$pid" || true
        tail -18 "$root/engine.log"
        exit 3
    fi
    if timeout 10 adb -P 5037 -s "$serial" shell getprop sys.boot_completed 2>/dev/null |grep -q '^1';then break;fi
    sleep 5
done
boot=$(dev shell getprop sys.boot_completed |tr -d '\r')
test "$boot" = 1 || exit 4
echo "Android booted in $((SECONDS-start)) s"
test "$(dev emu avd name |head -1|tr -d '\r')" = "$name" || { echo 'Unexpected emulator identity';exit 6; }
dev shell getprop ro.product.cpu.abilist
dev shell getprop ro.build.version.sdk
dev shell wm size
dev shell input keyevent KEYCODE_WAKEUP
dev shell wm dismiss-keyguard
dev exec-out screencap -p >"$out/boot.png"
if [[ -z "$apk" ]];then exit 0;fi
# If the image boots before the build finishes, wait for a sealed APK only.
while [[ ! -e "$apk.ready" && ! -f "$apk" && $((SECONDS-start)) -lt 10800 ]];do
    if [[ -f "$root/stop" ]];then exit 5;fi
    sleep 10
done
test -f "$apk"
apksigner verify "$apk"
pkg=$(aapt dump badging "$apk" |sed -n "s/^package: name='\\([^']*\\)'.*/\\1/p")
case "$pkg" in dev.hoshino.app|dev.hoshino.app.m4) ;;*) echo 'Unexpected application';exit 7;;esac
sha256sum "$apk"
dev install --no-streaming -t "$apk"
dev shell am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n "$pkg/app.hoshino.harness.MainActivity"
for n in 1 2 3 4 5 6;do
    sleep "$((n*8))"
    dev exec-out screencap -p >"$out/home-$n.png"
    if ! dev shell pidof "$pkg";then
        echo 'Main process not running'
        dev logcat -b crash -d -t 200 |grep -E 'FATAL EXCEPTION|Process: dev.hoshino|Error:|Exception:|Caused by:' |sed -E 's/(Error|Exception):.*/\1: [detail withheld]/g' |head -14 || true
        exit 8
    fi
    dev shell dumpsys activity activities |grep -m1 -E 'mResumedActivity|topResumedActivity' || true
done
if [[ "$pkg" = "dev.hoshino.app" ]];then
    dev shell run-as "$pkg" cat files/m2-input-ready.json |python3 -c 'import sys,json;d=json.load(sys.stdin);print(json.dumps({k:v for k,v in d.items() if type(v) in (int,float)}))' || true
fi
echo 'Install and activity smoke finished'
