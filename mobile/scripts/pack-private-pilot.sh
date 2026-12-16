#!/usr/bin/env bash
set -euo pipefail

archive=$1
shift
: "${MOBILE_PILOT_PASSPHRASE:?Set the pilot distribution passphrase in the protected environment}"
if (( $# != 2 )); then
  echo "Expected the two signed role packages." >&2
  exit 2
fi
for package in "$@"; do
  test -s "$package"
done

# The repository's Actions artifacts can be downloaded by readers, so upload ciphertext only.
temporary=$(mktemp)
trap 'rm -f "$temporary"' EXIT
tar -cf "$temporary" -C "$(dirname "$1")" "$(basename "$1")" -C "$(dirname "$2")" "$(basename "$2")"
printf '%s\n' "$MOBILE_PILOT_PASSPHRASE" | gpg --batch --yes --pinentry-mode loopback \
  --passphrase-fd 0 --symmetric --cipher-algo AES256 --output "$archive" "$temporary"
test -s "$archive"
