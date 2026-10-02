#!/usr/bin/env bash
# Manifest guard (spec N1/N2, MP-1.2): the merged manifest of the given variant
# must never declare network, storage-scanning or exact-alarm permissions.
# Usage: scripts/check-manifest.sh [debug|release]   (run after assemble<Variant>)
set -euo pipefail

VARIANT="${1:-release}"
ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"

# AGP output layout varies across versions; search any depth under merged_manifests
# FOR THE REQUESTED VARIANT ONLY. RP-192: no cross-variant fallback — if the
# release manifest is missing the guard must fail closed, never silently check
# a debug manifest while claiming to have proven the shipped one.
MANIFEST="$(find "$ROOT_DIR/app/build/intermediates/merged_manifests" -name "AndroidManifest.xml" -path "*/$VARIANT/*" 2>/dev/null | head -n 1)"
if [ -z "$MANIFEST" ]; then
  echo "ERROR: merged $VARIANT manifest not found — run ./gradlew :app:assemble${VARIANT^} first." >&2
  exit 2
fi

# N1: no INTERNET. N2: no storage scanning. D10: no USE_EXACT_ALARM.
FORBIDDEN=(
  "android.permission.INTERNET"
  "android.permission.READ_EXTERNAL_STORAGE"
  "android.permission.READ_MEDIA_AUDIO"
  "android.permission.READ_MEDIA_VIDEO"
  "android.permission.READ_MEDIA_IMAGES"
  "android.permission.READ_MEDIA_VISUAL_USER_SELECTED"
  "android.permission.MANAGE_EXTERNAL_STORAGE"
  "android.permission.WRITE_EXTERNAL_STORAGE"
  "android.permission.USE_EXACT_ALARM"
)

FAILED=0
for permission in "${FORBIDDEN[@]}"; do
  if grep -q "android:name=\"$permission\"" "$MANIFEST"; then
    echo "FORBIDDEN PERMISSION in merged $VARIANT manifest: $permission (spec N1/N2/D10)" >&2
    FAILED=1
  fi
done

# Permissions the app is REQUIRED to hold (ADR-002): dropping one silently
# breaks shipped behaviour (reminders die on reboot / can't post on API 33+).
REQUIRED=(
  "android.permission.POST_NOTIFICATIONS"
  "android.permission.RECEIVE_BOOT_COMPLETED"
)
for permission in "${REQUIRED[@]}"; do
  if ! grep -q "android:name=\"$permission\"" "$MANIFEST"; then
    echo "MISSING REQUIRED PERMISSION in merged $VARIANT manifest: $permission (ADR-002)" >&2
    FAILED=1
  fi
done

if [ "$FAILED" -eq 0 ]; then
  echo "Manifest guard OK: no forbidden permissions, all required present in $MANIFEST"
fi
exit "$FAILED"
