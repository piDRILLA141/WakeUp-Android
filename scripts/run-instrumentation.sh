#!/usr/bin/env bash
set -euo pipefail
api_level="${1:?Android API level required}"
[[ "$api_level" =~ ^[0-9]+$ ]]
image="system-images;android-${api_level};google_apis;x86_64"
if [[ "$api_level" == 37 ]]; then
  available="$(sdkmanager --list)"
  image="$(awk '$1 ~ /^system-images;android-37([.][0-9]+)?;google_apis;x86_64$/ {print $1}' <<< "$available" | sort -Vu | tail -1)"
  test -n "$image"
  echo "Android 17 image $image"
fi
avd="podyom-api${api_level}"
sdkmanager emulator "$image"
export ANDROID_AVD_HOME="$RUNNER_TEMP/podyom-avd"
mkdir -p "$ANDROID_AVD_HOME"
hardware=()
options=()
graphics=(-gpu software -feature -Vulkan)
adb_timeout=150
if [[ "$api_level" == 37 ]]; then
  # The default 320x640 AVD for 37.0 did not bring up adbd on the CI runner.
  # The API 37 mapper needs the default gfxstream DMA and Vulkan features.
  graphics=(-gpu swiftshader)
  hardware=(--device pixel_6)
  options=(-cores 2 -memory 3072 -partition-size 6144 -show-kernel)
  adb_timeout=300
fi
adb start-server
printf 'no\n' | avdmanager create avd "${hardware[@]}" --name "$avd" --package "$image" --path "$ANDROID_AVD_HOME/${avd}.avd" --force
if [[ "$api_level" == 37 ]]; then
  # Older avdmanager versions parse dotted SDK levels (37.0, 37.2) as android-0.
  # That disables readColorBufferDma and SurfaceFlinger crashes in GoldfishMapper.
  # Align the AVD with the selected system image, then also check the booted SDK.
  target="${image#system-images;}"
  target="${target%%;*}"
  for ini in "$ANDROID_AVD_HOME/$avd.ini" "$ANDROID_AVD_HOME/$avd.avd/config.ini"; do
    echo "AVD descriptor $ini"
    if grep -E '^target[[:space:]]*=' "$ini"; then
      sed -i -E "s/^target[[:space:]]*=.*/target=$target/" "$ini"
    else
      printf '\ntarget=%s\n' "$target" >> "$ini"
    fi
    grep -Fx "target=$target" "$ini"
  done
  # The stock API 37.0 partition ran out of space before even the first APK.
  # Avoid display reconfiguration while the window service starts.
  config="$ANDROID_AVD_HOME/$avd.avd/config.ini"
  sed -i -E '/^(hw\.lcd\.(width|height|density)|disk\.dataPartition\.size)[[:space:]]*=/d' "$config"
  printf '%s\n' hw.lcd.width=864 hw.lcd.height=1920 hw.lcd.density=320 disk.dataPartition.size=6G >> "$config"
fi
"$ANDROID_HOME/emulator/emulator" -list-avds | grep -qx "$avd"
"$ANDROID_HOME/emulator/emulator" -accel-check
"$ANDROID_HOME/emulator/emulator" -avd "$avd" "${options[@]}" -no-window -no-audio -no-snapshot \
  "${graphics[@]}" -no-boot-anim > "$RUNNER_TEMP/podyom-emulator-$api_level.log" 2>&1 &
emulator_pid=$!
cleanup() {
  status=$?
  if [ "$status" -ne 0 ]; then
    tail -100 "$RUNNER_TEMP/podyom-emulator-$api_level.log"
    if [[ "$api_level" == 37 ]]; then
      timeout 10s adb logcat -b crash -d -t 60 || true
    fi
  fi
  adb -s emulator-5554 emu kill || kill "$emulator_pid" || true
}
trap cleanup EXIT
timeout "${adb_timeout}s" bash -c 'until adb get-state 2>/dev/null | grep -qx device; do kill -0 "$1" || exit 1; sleep 2; done' _ "$emulator_pid"
echo "ADB connected"
timeout 210s bash -c 'until [ "$(adb shell getprop sys.boot_completed | tr -d "\r")" = 1 ]; do sleep 2; done'
echo "Device booted"
test "$(adb shell getprop ro.build.version.sdk | tr -d "\r")" = "$api_level"
if [[ "$api_level" == 37 ]]; then
  # BOOT_COMPLETED can precede a zygote restart on a freshly created AVD.
  timeout 150s bash -c '
    until
      pid="$(adb shell pidof system_server surfaceflinger | tr -d "\r")" &&
      test -n "$pid" && sleep 26 &&
      test "$pid" = "$(adb shell pidof system_server surfaceflinger | tr -d "\r")" &&
      adb shell input keyevent KEYCODE_WAKEUP &&
      adb shell wm dismiss-keyguard &&
      adb shell wm size | grep -q 864x1920 &&
      adb shell wm density | grep -q 320 &&
      adb shell pm path android | grep -q "^package:"
    do
      sleep 3
    done'
else
  adb shell input keyevent KEYCODE_WAKEUP
  adb shell wm dismiss-keyguard
fi
adb shell settings put secure show_ime_with_hard_keyboard 1
adb shell settings put global window_animation_scale 0
adb shell settings put global transition_animation_scale 0
if [[ "$api_level" == 30 ]]; then
  adb shell settings put system font_scale 1.35
  adb shell wm size 720x1280
  adb shell wm density 320
elif [[ "$api_level" == 36 ]]; then
  adb shell wm size 864x1920
  adb shell wm density 320
fi
output="app/build/outputs/connected_android_test_additional_output/debugAndroidTest/connected"
if [[ -n "${PODYOM_TRIAL_DIR:-}" ]]; then
  mkdir -p "app/build/instrumentation-api$api_level"
  adb shell df -h /data
  adb shell wm size
  adb shell wm density
  adb install -r "$PODYOM_MAIN_APK"
  adb install -r "$PODYOM_TRIAL_DIR"/Podyom-*-trial.apk
  adb shell pm list packages -U ru.podyom | tee "app/build/instrumentation-api$api_level/packages.txt"
  test "$(grep -E '^package:ru\.podyom(\.trial)? uid:' "app/build/instrumentation-api$api_level/packages.txt" | cut -d: -f3 | sort -u | wc -l)" = 2
  # Exercise the actual Trial binary and its own protected database on the disposable AVD.
  adb shell am start -W -n ru.podyom.trial/ru.podyom.ui.MainActivity
  timeout 45s bash -c 'until adb shell run-as ru.podyom.trial ls /data/user_de/0/ru.podyom.trial/databases/runtime.db 2>/dev/null | grep -q "^/data/user_de/"; do sleep 2; done'
  adb shell pidof ru.podyom.trial
  adb shell run-as ru.podyom.trial ls -l /data/user_de/0/ru.podyom.trial/databases/runtime.db
  adb shell am force-stop ru.podyom.trial
fi
gradle_status=0
./gradlew :app:connectedDebugAndroidTest --console=plain || gradle_status=$?
if [[ -d app/build/outputs/androidTest-results/connected ]]; then
  mkdir -p "app/build/instrumentation-api$api_level"
  cp -r app/build/outputs/androidTest-results/connected/. "app/build/instrumentation-api$api_level/"
fi
if [[ -d "$output" ]]; then
  evidence="app/build/instrumentation-api$api_level/preview-evidence"
  mkdir -p "$evidence"
  find "$output" -path '*/preview-evidence/*.png' -type f -exec cp -t "$evidence" {} +
  dawn="app/build/instrumentation-api$api_level/dawn-visual"
  mkdir -p "$dawn"
  find "$output" -path '*/dawn-visual/*.png' -type f -exec cp -t "$dawn" {} +
fi
if [[ "$gradle_status" == 0 ]]; then
  for screen in home ringing wake-check; do
    for theme in light dark; do
      test -s "app/build/instrumentation-api$api_level/dawn-visual/$screen-$theme.png"
    done
  done
  for mode in gestures three-buttons; do
    for scale in fit fill; do
      for theme in light dark; do
        test -s "app/build/instrumentation-api$api_level/dawn-visual/ringing-$mode-$scale-$theme.png"
      done
    done
  done
fi
if [[ "$gradle_status" != 0 ]]; then
  exit "$gradle_status"
fi
if [[ -n "${PODYOM_COMPARE_BASELINE:-}" ]]; then
  # The Direct Boot check reboots the emulator. Run it after the video tests
  # have finished on the initial boot and their screenshots have been collected.
  if adb shell pm path ru.podyom | rg -q '^package:'; then
    adb uninstall ru.podyom
  fi
  python3 scripts/measure-android.py "$PODYOM_COMPARE_BASELINE" dist/podyom-debug.apk \
    "app/build/instrumentation-api$api_level/performance" --verify-recovery
fi
