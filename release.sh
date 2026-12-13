#!/usr/bin/env bash
# Build a signed release APK and publish it as a GitHub Release.
#   ./release.sh 2.0.1 "What changed"
# Needs: gh logged in, and the release key settings in ~/.gradle/gradle.properties.
set -euo pipefail
cd "$(dirname "$0")"

VERSION="${1:?usage: ./release.sh X.Y.Z \"release notes\"}"
NOTES="${2:-}"
[[ "$VERSION" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || { echo "version must look like 1.2.3"; exit 1; }
grep -q '^RECEIPTLOCKER_STORE_FILE=' ~/.gradle/gradle.properties || { echo "release key not configured"; exit 1; }
[[ -z "$(git status --porcelain)" ]] || { echo "commit or stash changes first"; exit 1; }

echo "VERSION_NAME=$VERSION" > version.properties
./gradlew -q clean testReleaseUnitTest assembleRelease
APK="app/build/outputs/apk/release/app-release.apk"

# Privacy checks: only the permissions the app needs (internet is for the update check), and no
# usage-statistics uploader from the scanner library.
AAPT2=$(ls -d "${ANDROID_HOME:-$HOME/Android/Sdk}"/build-tools/*/aapt2 | sort -V | tail -1)
EXTRA=$("$AAPT2" dump permissions "$APK" | grep -oE "uses-permission: name='[^']+'" | grep -oE "'[^']+'" | tr -d "'" \
  | grep -vxE "android.permission.(CAMERA|INTERNET|REQUEST_INSTALL_PACKAGES)|.*\.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION" || true)
if [[ -n "$EXTRA" ]]; then
  echo "refusing to release: unexpected permissions:"; echo "$EXTRA"; git checkout version.properties; exit 1
fi
if "$AAPT2" dump xmltree --file AndroidManifest.xml "$APK" | grep -q "datatransport"; then
  echo "refusing to release: the usage-statistics uploader is back in the APK"; git checkout version.properties; exit 1
fi

OUT="app/build/ReceiptLocker-v$VERSION.apk"
cp "$APK" "$OUT"

if ! git diff --quiet version.properties; then
  git add version.properties
  git commit -q -m "Release v$VERSION"
fi
git tag "v$VERSION"
git push -q origin HEAD "v$VERSION"
gh release create "v$VERSION" "$OUT" --repo Unpiloted0852/ReceiptLocker --title "Receipt Locker v$VERSION" --notes "${NOTES:-Receipt Locker v$VERSION}"
echo "Published v$VERSION"
