#!/usr/bin/env bash
set -euo pipefail
umask 077

output=$1
: "${IOS_DEV_CERTIFICATE_BASE64:?Missing DEV distribution certificate}"
: "${IOS_DEV_CERTIFICATE_PASSWORD:?Missing DEV distribution certificate password}"
: "${IOS_DEV_TEAM_ID:?Missing Apple developer team ID}"
: "${IOS_DEV_STAFF_PROFILE_BASE64:?Missing staff pilot provisioning profile}"
: "${IOS_DEV_RIDER_PROFILE_BASE64:?Missing rider pilot provisioning profile}"

mobile_dir="$(cd "$(dirname "$0")/.." && pwd)"
work="$(mktemp -d)"
keychain="$work/pilot.keychain-db"
profiles="$HOME/Library/MobileDevice/Provisioning Profiles"
xcode_profiles="$HOME/Library/Developer/Xcode/UserData/Provisioning Profiles"
installed=()
cleanup() {
  security delete-keychain "$keychain" >/dev/null 2>&1 || true
  for path in "${installed[@]}"; do rm -f "$path"; done
  rm -rf "$work"
}
trap cleanup EXIT
password="$(openssl rand -hex 32)"
security create-keychain -p "$password" "$keychain"
security unlock-keychain -p "$password" "$keychain"
security list-keychains -d user -s "$keychain"
printf '%s' "$IOS_DEV_CERTIFICATE_BASE64" | base64 -D > "$work/distribution.p12"
security import "$work/distribution.p12" -k "$keychain" -P "$IOS_DEV_CERTIFICATE_PASSWORD" -T /usr/bin/codesign >/dev/null
security set-key-partition-list -S apple-tool:,apple: -s -k "$password" "$keychain" >/dev/null
mkdir -p "$profiles" "$xcode_profiles"
cd "$mobile_dir/ios"
xcodegen generate

for role in Staff Rider; do
  lower="$(printf '%s' "$role" | tr '[:upper:]' '[:lower:]')"
  bundle="in.gokulsweets.$lower.dev"
  profile="$work/$role.mobileprovision"
  plist="$work/$role.plist"
  if [[ "$role" == 'Staff' ]]; then
    printf '%s' "$IOS_DEV_STAFF_PROFILE_BASE64" | base64 -D > "$profile"
  else
    printf '%s' "$IOS_DEV_RIDER_PROFILE_BASE64" | base64 -D > "$profile"
  fi
  security cms -D -i "$profile" > "$plist"
  /usr/libexec/PlistBuddy -c 'Print :Entitlements:application-identifier' "$plist" |
    grep -Fx "$IOS_DEV_TEAM_ID.$bundle" >/dev/null
  /usr/libexec/PlistBuddy -c 'Print :Entitlements:aps-environment' "$plist" |
    grep -Fx production >/dev/null
  /usr/libexec/PlistBuddy -c 'Print :ProvisionedDevices:0' "$plist" >/dev/null
  uuid="$(/usr/libexec/PlistBuddy -c 'Print :UUID' "$plist")"
  name="$(/usr/libexec/PlistBuddy -c 'Print :Name' "$plist")"
  for location in "$profiles" "$xcode_profiles"; do
    cp "$profile" "$location/$uuid.mobileprovision"
    installed+=("$location/$uuid.mobileprovision")
  done
  xcodebuild -quiet -project GokulDev.xcodeproj -scheme "Gokul$role" -configuration Release \
    -destination 'generic/platform=iOS' -archivePath "$work/$role.xcarchive" \
    CODE_SIGN_STYLE=Manual CODE_SIGN_IDENTITY='Apple Distribution' DEVELOPMENT_TEAM="$IOS_DEV_TEAM_ID" \
    PROVISIONING_PROFILE_SPECIFIER="$name" GOKUL_APNS_ENVIRONMENT=production \
    CURRENT_PROJECT_VERSION="${GITHUB_RUN_NUMBER:-4}" archive
  app="$work/$role.xcarchive/Products/Applications/Gokul$role.app"
  codesign --verify --deep --strict "$app"
  /usr/libexec/PlistBuddy -c 'Print :CFBundleIdentifier' "$app/Info.plist" | grep -Fx "$bundle"
  mkdir -p "$work/$role/Payload"
  ditto "$app" "$work/$role/Payload/Gokul$role.app"
  (cd "$work/$role" && zip -qr "$work/gokul-$lower-dev.ipa" Payload)
done

bash "$mobile_dir/scripts/pack-private-pilot.sh" "$output" \
  "$work/gokul-staff-dev.ipa" "$work/gokul-rider-dev.ipa"
