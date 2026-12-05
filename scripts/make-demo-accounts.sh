#!/usr/bin/env bash
# =============================================================================
#  SafeStitch: passwords for the four demo accounts (DEBUG builds only)
# =============================================================================
#  Writes demo-accounts.local.properties in the project folder with a new random
#  password for each demo account. That file is ignored by Git, readable only by
#  your Mac account, and read only when a DEBUG app is built. Release builds never
#  contain these passwords or the code that creates the accounts.
#
#  Usage:   ./scripts/make-demo-accounts.sh          (keeps an existing file)
#           ./scripts/make-demo-accounts.sh --new    (replaces the passwords)
#
#  Then build the debug app (bash gradlew :app:assembleDebug), install it, and tap
#  "Add demo accounts" on the sign-in screen. The passwords are shown only in the
#  file: open it in VS Code. They are never printed here.
# =============================================================================
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
FILE="$ROOT/demo-accounts.local.properties"

if [[ -f "$FILE" && "${1:-}" != "--new" ]]; then
  echo "Demo account passwords already exist in: $FILE"
  echo "Open that file to see them. Run with --new to replace them."
  exit 0
fi

# 12 random characters without look-alikes (no l/1, o/0), shown as xxxx-xxxx-xxxx.
new_password() {
  local raw
  raw="$(LC_ALL=C tr -dc 'abcdefghjkmnpqrstuvwxyz23456789' < /dev/urandom 2>/dev/null | head -c 12 || true)"
  [[ ${#raw} -eq 12 ]] || { echo "Could not read random bytes." >&2; exit 1; }
  printf '%s-%s-%s' "${raw:0:4}" "${raw:4:4}" "${raw:8:4}"
}

umask 077
TMP="$(mktemp "$ROOT/.demo-accounts.XXXXXX")"
trap 'rm -f "$TMP"' EXIT
{
  echo "# SafeStitch demo accounts: DEBUG builds only. Ignored by Git. Never commit or share this file."
  echo "# Sign in with the username on the left and the password after the = sign."
  echo "#   demo.admin      Admin"
  echo "#   demo.inspector  Inspector"
  echo "#   demo.security   Security officer"
  echo "#   demo.employee   Garment employee"
  for role in admin inspector security employee; do
    echo "demo.$role.password=$(new_password)"
  done
} > "$TMP"
chmod 600 "$TMP"
mv "$TMP" "$FILE"
trap - EXIT

echo "Wrote $FILE (readable only by you)."
echo "Open it in VS Code to see the four passwords, then rebuild the debug app."
if [[ "${1:-}" == "--new" ]]; then
  echo "Accounts already added on a phone keep their old passwords. Reset them there under"
  echo "Admin tools > Users (signed in as an admin), or uninstall the debug app to start again."
fi
