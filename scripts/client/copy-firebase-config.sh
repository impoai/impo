#!/bin/sh
set -eu

if [ "$PRODUCT_BUNDLE_IDENTIFIER" = ai.impo ]; then
  source="$SRCROOT/Resources/GoogleService-Info.plist"
else
  source="$SRCROOT/Firebase/$PRODUCT_BUNDLE_IDENTIFIER/GoogleService-Info.plist"
fi
target="$TARGET_BUILD_DIR/$UNLOCALIZED_RESOURCES_FOLDER_PATH/GoogleService-Info.plist"
if [ ! -f "$source" ]; then
  rm -f "$target"
  if [ "$PRODUCT_BUNDLE_IDENTIFIER" = ai.impo ] && [ "${CONFIGURATION:-}" = Release ]; then
    echo "error: The Impo app needs Resources/GoogleService-Info.plist for release."
    exit 1
  fi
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
