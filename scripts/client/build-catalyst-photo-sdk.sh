#!/bin/bash
set -euo pipefail

root="$(cd "$(dirname "$0")/../.." && pwd)"
output="$root/.local/catalyst-photo-sdk"
pins="$root/ios/App/Instant.xcodeproj/project.xcworkspace/xcshareddata/swiftpm/Package.resolved"
revision=$(node -e 'const fs = require("node:fs"); const p = JSON.parse(fs.readFileSync(process.argv[1])); console.log(p.pins.find(pin => pin.identity === "photo-life").state.revision);' "$pins")
url=https://github.com/impoai/photo-life.git
source="$root/.local/mac-catalyst-release/MacSourcePackages/checkouts/photo-life"
package="$output/photo-life"
mkdir -p "$output"
stage="$(mktemp -d "$output/stage.XXXXXX")"
trap 'rm -rf "$stage"' EXIT
if ! git -C "$source" cat-file -e "$revision^{commit}" 2>/dev/null; then
  source="$root/.local/mac-catalyst-release/SourcePackages/checkouts/photo-life"
fi
if ! git -C "$source" cat-file -e "$revision^{commit}" 2>/dev/null; then
  source="$output/source"
  git init --quiet "$source"
  if ! git -C "$source" cat-file -e "$revision^{commit}" 2>/dev/null; then
    git -C "$source" fetch --depth=1 "$url" "$revision"
  fi
fi

sources=PhotoLife/Packages/PhotoIntelligence/Sources
mkdir "$stage/photo-life"
git -C "$source" archive "$revision" Package.swift "$sources" | tar -xf - -C "$stage/photo-life"
background="$stage/photo-life/$sources/PhotoIntelligence/Indexing/BackgroundTasks.swift"
sed 's/os(iOS) \&\& canImport(BackgroundTasks)/os(iOS) \&\& !targetEnvironment(macCatalyst) \&\& canImport(BackgroundTasks)/g' \
  "$background" > "$background.catalyst"
if cmp -s "$background" "$background.catalyst"; then
  echo "The PhotoIntelligence BackgroundTasks patch no longer matches $revision" >&2
  exit 1
fi
mv "$background.catalyst" "$background"
indexer="$stage/photo-life/$sources/PhotoIntelligence/Indexing/IndexCoordinator.swift"
sed 's/assetManager.installAll(people: options.people)/assetManager.installAll(people: self.options.people)/' \
  "$indexer" > "$indexer.catalyst"
mv "$indexer.catalyst" "$indexer"
if [[ -d "$package" ]]; then mv "$package" "$stage/previous"; fi
if ! mv "$stage/photo-life" "$package"; then
  [[ ! -d "$stage/previous" ]] || mv "$stage/previous" "$package"
  exit 1
fi
printf '%s\n' "$revision" > "$output/revision.txt"
