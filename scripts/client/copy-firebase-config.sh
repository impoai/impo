#!/bin/sh
set -eu

source="$SRCROOT/Firebase/$PRODUCT_BUNDLE_IDENTIFIER/GoogleService-Info.plist"
target="$TARGET_BUILD_DIR/$UNLOCALIZED_RESOURCES_FOLDER_PATH/GoogleService-Info.plist"
if [ ! -f "$source" ]; then
  rm -f "$target"
  [ "${CONFIGURATION:-}" != Release ] || echo "warning: $PRODUCT_BUNDLE_IDENTIFIER has no $source, so this build of it reports no crashes."
  exit 0
fi
bundle=$(/usr/libexec/PlistBuddy -c 'Print :BUNDLE_ID' "$source")
project=$(/usr/libexec/PlistBuddy -c 'Print :PROJECT_ID' "$source")
[ "$bundle" = "$PRODUCT_BUNDLE_IDENTIFIER" ] && [ "$project" = impo-push ] || {
  echo "error: $source is for $bundle in $project; it must be the impo-push Firebase app for $PRODUCT_BUNDLE_IDENTIFIER."
  exit 1
}
cp "$source" "$target"
