#!/usr/bin/env bash
set +x
set -euo pipefail
umask 077

apk=$(realpath -- "$1")
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT

# Extract the exact production signing step without creating a deployment.
ruby -ryaml -e '
  workflow = YAML.safe_load_file(".github/workflows/persistent-apk-signing.yml")
  events = workflow["on"] || workflow[true]
  abort "Signing must be workflow_dispatch only" unless events.keys == ["workflow_dispatch"]
  jobs = workflow.fetch("jobs")
  build = jobs.fetch("build")
  sign = jobs.fetch("sign")
  [build, sign].each do |job|
    abort "Missing branch guard" unless job.fetch("if").include?("refs/heads/build/downloadable-debug-apk")
  end
  abort "Signing job must use isolated runner and environment" unless
    sign["environment"] == "release-signing" && sign["needs"] == "build" &&
    !build.key?("environment") && sign["permissions"] == {}
  abort "Ordinary CI must not reference signing secrets or the protected environment" if
    File.read(".github/workflows/android.yml").match?(/secrets\.PODYOM_|release-signing/)
  steps = sign.fetch("steps")
  unsafe = steps.any? do |item|
    item.fetch("uses", "").include?("actions/checkout") || item.fetch("run", "").match?(/\bgradlew?\b/)
  end
  abort "Signing job must not check out code or run Gradle" if unsafe
  step = steps.find { |item| item["id"] == "key_sign" }
  expected = %w[PODYOM_KEYSTORE_BASE64 PODYOM_KEYSTORE_PASSWORD PODYOM_KEY_ALIAS PODYOM_KEY_PASSWORD]
  expected.each do |name|
    abort "Incorrect signing secret scope" unless step.fetch("env").fetch(name).include?("secrets.#{name}") &&
      File.read(".github/workflows/persistent-apk-signing.yml").scan("secrets.#{name}").size == 1
  end
  prepare = steps.find { |item| item["id"] == "prepare_input" }
  abort "APK preparation must be secret-free" if prepare.fetch("env").values.any? { |value| value.include?("secrets.") }
  File.write(File.join(ARGV.fetch(0), "prepare.sh"), prepare.fetch("run"))
  File.write(File.join(ARGV.fetch(0), "sign.sh"), step.fetch("run"))
' "$tmp"
bash -n "$tmp/prepare.sh"
bash -n "$tmp/sign.sh"

export RUNNER_TEMP="$tmp/runner"
export GITHUB_SHA
mkdir -p "$RUNNER_TEMP/podyom-unsigned"
cp -- "$apk" "$RUNNER_TEMP/podyom-unsigned/podyom-unsigned.apk"
digest=$(sha256sum "$apk")
export UNSIGNED_SHA256="${digest%% *}"
export EXPECTED_CERTIFICATE_SHA256

# No production secrets are injected. This JKS is generated for this CI job only.
export PODYOM_KEYSTORE_PASSWORD="$(openssl rand -hex 16)"
export PODYOM_KEY_PASSWORD="$(openssl rand -hex 16)"
export PODYOM_KEY_ALIAS=ci-disposable
fixture="$tmp/disposable.jks"
keytool -genkeypair -storetype JKS -keyalg RSA -keysize 2048 -validity 2 \
  -dname 'CN=Podyom disposable CI test' -keystore "$fixture" -alias "$PODYOM_KEY_ALIAS" \
  -storepass:env PODYOM_KEYSTORE_PASSWORD -keypass:env PODYOM_KEY_PASSWORD >/dev/null 2>&1
export PODYOM_KEYSTORE_BASE64="$(base64 -w 0 "$fixture")"
fingerprint=$(keytool -exportcert -keystore "$fixture" -storepass:env PODYOM_KEYSTORE_PASSWORD \
  -alias "$PODYOM_KEY_ALIAS" 2>/dev/null | sha256sum)
EXPECTED_CERTIFICATE_SHA256="${fingerprint%% *}"
rm -f -- "$fixture"

assert_rejected() {
  local error_text=$1
  shift
  if "$@" > "$tmp/rejected.log" 2>&1; then
    echo '::error::Signing unexpectedly succeeded.'
    exit 1
  fi
  grep -Fq "$error_text" "$tmp/rejected.log"
  [[ ! -e "$RUNNER_TEMP/podyom-persistent-output" ]]
  [[ -z "$(find "$RUNNER_TEMP" -maxdepth 1 -name 'podyom-signing.*' -print -quit)" ]]
}

assert_rejected 'Отсутствует секрет окружения release-signing: PODYOM_KEY_ALIAS' \
  env -u PODYOM_KEY_ALIAS bash "$tmp/sign.sh"
echo 'PASS: missing environment secret fails without creating an artifact'

wrong=0000000000000000000000000000000000000000000000000000000000000000
assert_rejected 'Контрольная сумма переданного APK не совпала' \
  env UNSIGNED_SHA256="$wrong" bash "$tmp/prepare.sh"
echo 'PASS: unexpected input checksum is rejected'
bash "$tmp/prepare.sh"

assert_rejected 'Не удалось подписать APK' \
  env PODYOM_KEY_PASSWORD=invalid-fixture-password bash "$tmp/sign.sh"
echo 'PASS: invalid credentials fail and the decoded JKS is removed'

assert_rejected 'Сертификат APK не совпал' \
  env EXPECTED_CERTIFICATE_SHA256="$wrong" bash "$tmp/sign.sh"
echo 'PASS: unexpected certificate is rejected and the decoded JKS is removed'

bash "$tmp/sign.sh"
output="$RUNNER_TEMP/podyom-persistent-output"
[[ "$(cat "$output/CERTIFICATE-SHA256.txt")" == "$EXPECTED_CERTIFICATE_SHA256" ]]
[[ "$(find "$output" -maxdepth 1 -type f | wc -l)" -eq 4 ]]
(cd "$output" && sha256sum --check SHA256SUMS)
! compgen -G "$RUNNER_TEMP/podyom-signing.*" >/dev/null
echo 'PASS: unsigned APK is signed and verified using only the disposable JKS'
