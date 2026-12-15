#!/usr/bin/env bash
set -euo pipefail
project="${1:-$(cd "$(dirname "$0")/../.." && pwd)}"; t="$(mktemp -d)"; trap 'rm -rf "$t"' EXIT
mkdir -p "$t/sdk/build-tools/35.0.0" "$t/bin" "$t/signed" "$t/remote"
for role in staff rider;do echo "$role-signed" > "$t/signed/app-$role-dev.apk";done
cat > "$t/sdk/build-tools/35.0.0/aapt" <<'MOCK'
#!/usr/bin/env bash
case "$3" in *staff*) role=staff;; *rider*) role=rider;; esac
echo "package: name='in.gokulsweets.$role.dev' versionCode='4' versionName='0.4.0-dev'"
MOCK
printf '#!/bin/bash\nexit 0\n' > "$t/sdk/build-tools/35.0.0/apksigner"
cat > "$t/bin/aws" <<'MOCK'
#!/bin/bash
set -eu
if [[ "$1" == "s3api" ]];then if [[ -f "$MOCK_REMOTE/mobile/dev/latest.json" ]];then echo '["mobile/dev/latest.json"]';else echo null;fi;exit;fi
src="$3";dst="$4"
if [[ "$src" == s3://* ]];then cp "$MOCK_REMOTE/${src#s3://bucket/}" "$dst";else
 path="$MOCK_REMOTE/${dst#s3://bucket/}";mkdir -p "$(dirname "$path")";cp "$src" "$path";echo "${dst#s3://bucket/}" >> "$MOCK_REMOTE/log";fi
MOCK
chmod +x "$t/bin/aws" "$t/sdk/build-tools/35.0.0/"*
export PATH="$t/bin:$PATH" ANDROID_HOME="$t/sdk" MOCK_REMOTE="$t/remote" MOBILE_RELEASE_BUCKET=bucket MOBILE_RELEASE_ENDPOINT=https://r2.example.test MOBILE_RELEASE_PUBLIC_BASE_URL=https://apps.example.test GITHUB_SHA=aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
bash "$project/mobile/scripts/publish-dev-apks.sh" "$t/signed"
[[ "$(tail -1 "$t/remote/log")" == mobile/dev/latest.json ]]
[[ "$(wc -l < "$t/remote/log")" == 3 ]]
bash "$project/mobile/scripts/publish-dev-apks.sh" "$t/signed"
[[ "$(wc -l < "$t/remote/log")" == 3 ]]
export GITHUB_SHA=bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb
if bash "$project/mobile/scripts/publish-dev-apks.sh" "$t/signed";then echo "unexpected same build publication";exit 1;fi
echo "Release publication, manifest-last, retry and same-build conflict checks passed."
