#!/usr/bin/env bash
set -euo pipefail
api_level="${1:?Android API level required}"
[[ "$api_level" =~ ^[0-9]+$ ]]
image="system-images;android-${api_level};google_apis;x86_64"
if [[ "$api_level" == 37 ]]; then
  available="$(sdkmanager --list)"
  for platform in 37.0 37; do
    image="system-images;android-${platform};google_apis;x86_64"
    if grep -Fq "$image " <<< "$available"; then break; fi
  done
fi
avd="podyom-api${api_level}"
sdkmanager emulator "$image"
export ANDROID_AVD_HOME="$RUNNER_TEMP/podyom-avd"
mkdir -p "$ANDROID_AVD_HOME"
hardware=()
options=()
adb_timeout=150
if [[ "$api_level" == 37 ]]; then
  # The default 320x640 AVD for 37.0 did not bring up adbd on the CI runner.
  hardware=(--device pixel_6)
  options=(-cores 2 -memory 3072 -show-kernel)
  adb_timeout=300
fi
adb start-server
printf 'no\n' | avdmanager create avd "${hardware[@]}" --name "$avd" --package "$image" --path "$ANDROID_AVD_HOME/${avd}.avd" --force
"$ANDROID_HOME/emulator/emulator" -list-avds | grep -qx "$avd"
"$ANDROID_HOME/emulator/emulator" -accel-check
"$ANDROID_HOME/emulator/emulator" -avd "$avd" "${options[@]}" -no-window -no-audio -no-snapshot \
  -gpu software -feature -Vulkan -no-boot-anim > "$RUNNER_TEMP/podyom-emulator-$api_level.log" 2>&1 &
emulator_pid=$!
cleanup() {
  status=$?
  if [ "$status" -ne 0 ]; then tail -100 "$RUNNER_TEMP/podyom-emulator-$api_level.log"; fi
  adb -s emulator-5554 emu kill || kill "$emulator_pid" || true
}
trap cleanup EXIT
timeout "${adb_timeout}s" bash -c 'until adb get-state 2>/dev/null | grep -qx device; do kill -0 "$1" || exit 1; sleep 2; done' _ "$emulator_pid"
echo "ADB connected"
timeout 210s bash -c 'until [ "$(adb shell getprop sys.boot_completed | tr -d "\r")" = 1 ]; do sleep 2; done'
echo "Device booted"
test "$(adb shell getprop ro.build.version.sdk | tr -d "\r")" = "$api_level"
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard
adb shell settings put secure show_ime_with_hard_keyboard 1
adb shell settings put global window_animation_scale 0
adb shell settings put global transition_animation_scale 0
if [[ "$api_level" == 30 ]]; then
  adb shell settings put system font_scale 1.35
  adb shell wm size 720x1280
  adb shell wm density 320
elif [[ "$api_level" == 36 || "$api_level" == 37 ]]; then
  adb shell wm size 864x1920
  adb shell wm density 320
fi
output="app/build/outputs/connected_android_test_additional_output/debugAndroidTest/connected"
if [[ -n "${PODYOM_TRIAL_DIR:-}" ]]; then
  mkdir -p "app/build/instrumentation-api$api_level"
  adb install -r "$PODYOM_MAIN_APK"
  adb install -r "$PODYOM_TRIAL_DIR"/Podyom-*-trial.apk
  adb shell pm list packages -U ru.podyom | tee "app/build/instrumentation-api$api_level/packages.txt"
  test "$(grep -E '^package:ru\.podyom(\.trial)? uid:' "app/build/instrumentation-api$api_level/packages.txt" | cut -d: -f3 | sort -u | wc -l)" = 2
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
# Review only the synthetic Dawn fixtures for PR 10. Keep the original PNGs in CI.
if [[ "${GITHUB_EVENT_NAME:-}" == pull_request && -n "${dawn:-}" && "$api_level" != 37 ]]; then
  cat > "$RUNNER_TEMP/DawnSheet.java" <<'JAVA'
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.util.Base64;
import javax.imageio.ImageIO;

class DawnSheet {
    static void sheet(String tag, String dir, String light, String dark, String... names) throws Exception {
        int w = 320, h = 720;
        BufferedImage page = new BufferedImage((w+4)*names.length, (h+4)*2, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = page.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        int row = 0;
        for (String suffix : new String[]{light, dark}) {
            int col = 0;
            for (String name : names) {
                File png = new File(dir, name + suffix + ".png");
                if (png.isFile()) {
                    BufferedImage pic = ImageIO.read(png);
                    int sh = Math.min(h, w*pic.getHeight()/pic.getWidth());
                    g.drawImage(pic, (w+4)*col, (h+4)*row+(h-sh)/2, w, sh, null);
                } else System.out.println("Missing image " + name);
                col++;
            }
            row++;
        }
        g.dispose();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        ImageIO.write(page, "jpeg", bytes);
        String jpeg = Base64.getEncoder().encodeToString(bytes.toByteArray());
        System.out.println("::group::Dawn QA " + tag);
        for (int i = 0; i < jpeg.length(); i += 3072) {
            System.out.println("DAWN_" + tag + " " + jpeg.substring(i, Math.min(i + 3072, jpeg.length())));
        }
        System.out.println("::endgroup::");
    }
    public static void main(String[] args) throws Exception {
        sheet(args[0]+"_layout", args[1], "-light", "-dark", "home", "ringing", "wake-check");
        sheet(args[0]+"_video", args[1], "-light", "-dark", "ringing-gestures-fit", "ringing-gestures-fill",
            "ringing-three-buttons-fit", "ringing-three-buttons-fill");
        if (args[0].equals("36")) {
            sheet("settings", "app/build/reports/screenshots", "-light", "", "editor-adaptive", "editor-smart", "ringing-task");
        }
    }
}
JAVA
  java -Djava.awt.headless=true "$RUNNER_TEMP/DawnSheet.java" "$api_level" "$dawn"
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
