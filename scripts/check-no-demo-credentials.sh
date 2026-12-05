#!/usr/bin/env bash
# =============================================================================
#  SafeStitch: make sure an APK or AAB carries no demo-account credentials
# =============================================================================
#  Demo accounts exist only in DEBUG builds. This looks through every file inside
#  the given APK/AAB for the demo usernames, the demo button text and the passwords
#  in demo-accounts.local.properties. It prints only what kind of thing was found,
#  never a password.
#
#  Usage:  ./scripts/check-no-demo-credentials.sh app/build/outputs/apk/release/app-release-unsigned.apk
#  Exit code 0 = nothing found, 1 = something found, 2 = could not check.
# =============================================================================
set -euo pipefail

FILE="${1:-}"
[[ -n "$FILE" && -f "$FILE" ]] || { echo "Usage: $0 <app.apk|app.aab>" >&2; exit 2; }
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
PROPS="$ROOT/demo-accounts.local.properties"

TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
unzip -q -o "$FILE" -d "$TMP" || { echo "Could not open $FILE" >&2; exit 2; }
FILES=$(find "$TMP" -type f | wc -l | tr -d ' ')
DEX=$(find "$TMP" -name '*.dex' | wc -l | tr -d ' ')
(( DEX > 0 )) || { echo "No app code (.dex) inside $FILE" >&2; exit 2; }

found=0
check() { # label, text
  if grep -r -a -q -F -- "$2" "$TMP"; then
    echo "FOUND: $1"
    found=1
  fi
}
for user in demo.admin demo.inspector demo.security demo.employee; do check "demo username $user" "$user"; done
check "demo account button text" "Add demo accounts"
check "demo password setting name" "DEMO_PASSWORD_"
if [[ -f "$PROPS" ]]; then
  while IFS='=' read -r key value; do
    [[ "$key" =~ ^demo\.([a-z]+)\.password$ && -n "$value" ]] || continue
    check "password of the ${BASH_REMATCH[1]} demo account" "$value"
  done < "$PROPS"
else
  echo "Note: no demo-accounts.local.properties on this computer, so only usernames and texts were checked."
fi

if (( found )); then
  echo "$FILE contains demo-account details (checked $FILES files, $DEX with app code)."
  exit 1
fi
echo "OK: no demo usernames, demo texts or demo passwords in $FILE (checked $FILES files, $DEX with app code)."
