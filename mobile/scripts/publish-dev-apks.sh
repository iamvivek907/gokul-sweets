#!/usr/bin/env bash
# Publish only signed APKs. Latest manifest is updated only after both immutable files upload.
set -euo pipefail
: "${MOBILE_RELEASE_BUCKET:?}" "${MOBILE_RELEASE_ENDPOINT:?}" "${MOBILE_RELEASE_PUBLIC_BASE_URL:?}"
: "${GITHUB_SHA:?}" "${ANDROID_HOME:?}"
signed="${1:?signed APK directory}"
base="${MOBILE_RELEASE_PUBLIC_BASE_URL%/}"
[[ "$base" == https://* && "$MOBILE_RELEASE_ENDPOINT" == https://* && "$GITHUB_SHA" =~ ^[0-9a-f]{40}$ ]]
tool="$ANDROID_HOME/build-tools/35.0.0/aapt"
verify="$ANDROID_HOME/build-tools/35.0.0/apksigner"
tmp="$(mktemp -d)"; trap 'rm -rf "$tmp"' EXIT
for role in staff rider; do
    "$verify" verify "$signed/app-$role-dev.apk"
    "$tool" dump badging "$signed/app-$role-dev.apk" > "$tmp/$role.txt"
done
python3 - "$tmp" "$signed" "$base" "$GITHUB_SHA" <<'PY'
import pathlib,re,sys,json,hashlib,datetime
tmp,signed,base,sha=pathlib.Path(sys.argv[1]),pathlib.Path(sys.argv[2]),sys.argv[3],sys.argv[4]
apps={};versions=set()
for role in ("staff","rider"):
    text=(tmp/(role+".txt")).read_text()
    match=re.search(r"name='([^']+)' versionCode='(\d+)' versionName='([^']+)'",text)
    if not match or match[1]!=f"in.gokulsweets.{role}.dev": raise SystemExit("Unexpected APK package")
    versions.add((int(match[2]),match[3]))
    data=(signed/f"app-{role}-dev.apk").read_bytes()
    apps[role]={"url":f"{base}/mobile/dev/{match[2]}-{sha}/app-{role}-dev.apk","sha256":hashlib.sha256(data).hexdigest(),"bytes":len(data)}
if len(versions)!=1: raise SystemExit("Mismatched build numbers")
build,version=versions.pop()
(tmp/"latest.json").write_text(json.dumps({"build":build,"version":version,"publishedAt":datetime.datetime.now(datetime.timezone.utc).isoformat(),"commit":sha,"apps":apps}))
(tmp/"build").write_text(str(build))
PY
build="$(cat "$tmp/build")"
# A release key may ListBucket and Get/PutObject on mobile/dev only. Do not suppress non-404 errors.
listing="$(aws s3api list-objects-v2 --endpoint-url "$MOBILE_RELEASE_ENDPOINT" --bucket "$MOBILE_RELEASE_BUCKET" --prefix mobile/dev/latest.json --query 'Contents[?Key==`mobile/dev/latest.json`].Key' --output json)"
if [[ "$listing" != "null" && "$listing" != "[]" ]]; then
    aws s3 cp "s3://$MOBILE_RELEASE_BUCKET/mobile/dev/latest.json" "$tmp/previous.json" --endpoint-url "$MOBILE_RELEASE_ENDPOINT" --only-show-errors
    python3 - "$tmp" <<'PY'
import json,sys,pathlib
p=pathlib.Path(sys.argv[1]); previous=json.loads((p/"previous.json").read_text()); current=json.loads((p/"latest.json").read_text())
if current["build"]<previous["build"] or current["build"]==previous["build"] and current["commit"]!=previous["commit"]:
    raise SystemExit("Increase Android versionCode before publishing a different build")
if current["build"]==previous["build"] and current["commit"]==previous["commit"]: (p/"already-published").touch()
PY
    if [[ -f "$tmp/already-published" ]]; then echo "This version is already published."; exit 0; fi
fi
for role in staff rider; do
    aws s3 cp "$signed/app-$role-dev.apk" "s3://$MOBILE_RELEASE_BUCKET/mobile/dev/$build-$GITHUB_SHA/app-$role-dev.apk" --endpoint-url "$MOBILE_RELEASE_ENDPOINT" --content-type application/vnd.android.package-archive --cache-control 'public,max-age=31536000,immutable' --only-show-errors
done
aws s3 cp "$tmp/latest.json" "s3://$MOBILE_RELEASE_BUCKET/mobile/dev/latest.json" --endpoint-url "$MOBILE_RELEASE_ENDPOINT" --content-type application/json --cache-control 'no-store' --only-show-errors
