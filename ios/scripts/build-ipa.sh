#!/bin/bash
# Builds speed-breaker-ios-unsigned.ipa. Needs a Mac with Xcode, but no Apple account.
#
# Usage: ios/scripts/build-ipa.sh [version] [build number]
set -euo pipefail
cd "$(dirname "$0")/.."

version="${1:-}"
build="${2:-}"
output="$PWD/build"
rm -rf "$output"
mkdir -p "$output/Payload"

settings=(CODE_SIGNING_ALLOWED=NO)
if [ -n "$version" ]; then settings+=("MARKETING_VERSION=$version"); fi
if [ -n "$build" ]; then settings+=("CURRENT_PROJECT_VERSION=$build"); fi

xcodebuild build -project SpeedBreaker.xcodeproj -scheme SpeedBreaker -configuration Release \
  -destination 'generic/platform=iOS' -derivedDataPath "$output/derived" "${settings[@]}"

app="$output/Payload/SpeedBreaker.app"
cp -R "$output/derived/Build/Products/Release-iphoneos/SpeedBreaker.app" "$app"

# Sideloading tools read the wanted permissions from the program files. A plain unsigned build has
# none, and the tools would then never ask Apple for them. This adds the list with an "ad hoc"
# signature, which names no developer and doesn't make the app installable by itself.
for bundle in "$app"/PlugIns/*.appex "$app"; do
  codesign --force --sign - --entitlements Config/SpeedBreaker.entitlements --generate-entitlement-der "$bundle"
done

# Fail here rather than on someone's phone.
count=0
for bundle in "$app"/PlugIns/*.appex "$app"; do
  codesign --verify --strict "$bundle"
  wanted="$(codesign --display --entitlements - --xml "$bundle" 2>/dev/null)"
  for permission in packet-tunnel-provider content-filter-provider group.com.mazmk.speedbreaker; do
    if [[ "$wanted" != *"$permission"* ]]; then echo "$bundle lacks $permission" >&2; exit 1; fi
  done
  if [ -e "$bundle/embedded.mobileprovision" ]; then echo "$bundle contains a signing profile" >&2; exit 1; fi
  count=$((count + 1))
done
if [ "$count" -ne 4 ]; then echo "expected the app and 3 extensions, found $count bundles" >&2; exit 1; fi

(cd "$output" && zip -qry speed-breaker-ios-unsigned.ipa Payload)
echo "Built $output/speed-breaker-ios-unsigned.ipa"
