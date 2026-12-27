#!/usr/bin/env bash
set -euo pipefail
main="${1:?Main debug APK}"
trial="${2:?Trial debug APK}"
dest="${3:?Output directory}"
tools="${ANDROID_HOME:?}/build-tools/36.0.0"
mkdir -p "$dest"
for kind in main trial; do
  apk="${!kind}"
  "$tools/aapt2" dump badging "$apk" > "$dest/$kind.txt"
  "$tools/aapt2" dump xmltree "$apk" --file AndroidManifest.xml > "$dest/$kind-manifest.txt"
  if grep -Fq android.permission.INTERNET "$dest/$kind-manifest.txt"; then exit 1; fi
  "$tools/apksigner" verify --verbose --print-certs "$apk" > "$dest/$kind-signature.txt"
  grep -F 'CN=Android Debug' "$dest/$kind-signature.txt"
  grep -F 'certificate SHA-256 digest:' "$dest/$kind-signature.txt"
  grep -E "^(sdkVersion|targetSdkVersion|native-code):" "$dest/$kind.txt"
  wc -c "$apk"
done
grep -F "package: name='ru.podyom' versionCode='13' versionName='0.9.0'" "$dest/main.txt"
grep -F "package: name='ru.podyom.trial' versionCode='13' versionName='0.9.0-trial'" "$dest/trial.txt"
grep -F "application-label:'Подъём · Проба'" "$dest/trial.txt"
grep -F '"ru.podyom.ringing"' "$dest/main-manifest.txt"
grep -F '"ru.podyom.trial.ringing"' "$dest/trial-manifest.txt"
python3 - "$dest" <<'PY'
import pathlib, re, sys
def authorities(package):
    manifest = (pathlib.Path(sys.argv[1]) / (package + "-manifest.txt")).read_text()
    return set(re.findall(r'android:authorities[^=]*="([^"]+)"', manifest))
shared = authorities('main') & authorities('trial')
if shared:
    raise SystemExit(f'Shared provider authorities: {shared}')
PY
cp "$trial" "$dest/Podyom-0.9.0-trial.apk"
(cd "$dest" && sha256sum Podyom-0.9.0-trial.apk | tee SHA256SUMS && sha256sum --check SHA256SUMS && wc -c Podyom-0.9.0-trial.apk)
