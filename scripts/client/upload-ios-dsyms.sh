#!/bin/sh
set -eu

[ "${ACTION:-}" = install ] && [ "${CONFIGURATION:-}" = Release ] || exit 0

config="$TARGET_BUILD_DIR/$UNLOCALIZED_RESOURCES_FOLDER_PATH/GoogleService-Info.plist"
symbols="$DWARF_DSYM_FOLDER_PATH/$DWARF_DSYM_FILE_NAME"
if [ "$PRODUCT_BUNDLE_IDENTIFIER" = ai.impo ]; then
  app_id=$(/usr/libexec/PlistBuddy -c 'Print :GOOGLE_APP_ID' "$config")
  [ "$app_id" = '1:408785080605:ios:df0926eb45d85f4630d1f4' ] || {
    echo "error: This archive must use the existing Impo iOS Firebase App ID."
    exit 1
  }
  symbols="$DWARF_DSYM_FOLDER_PATH"
elif [ ! -f "$config" ]; then
  echo "warning: $PRODUCT_BUNDLE_IDENTIFIER has no GoogleService-Info.plist, so it reports no crashes and its dSYM is not uploaded."
  exit 0
fi
uploader="${IMPO_FIREBASE_UPLOAD_SYMBOLS:-${BUILD_DIR%/Build/*}/SourcePackages/checkouts/firebase-ios-sdk/Crashlytics/upload-symbols}"
[ -x "$uploader" ] || {
  echo "error: Firebase Crashlytics upload-symbols is missing from SourcePackages. Resolve the pinned Firebase package before archiving; for a custom clone directory, set IMPO_FIREBASE_UPLOAD_SYMBOLS to its Crashlytics/upload-symbols."
  exit 1
}
[ -d "$DWARF_DSYM_FOLDER_PATH/$DWARF_DSYM_FILE_NAME" ] || {
  echo "error: The release archive has no $PRODUCT_BUNDLE_IDENTIFIER dSYM. Use DWARF with dSYM File."
  exit 1
}
for try in 1 2 3; do
  /usr/bin/perl -e 'alarm shift; exec @ARGV' 240 "$uploader" -gsp "$config" -p ios "$symbols" && exit 0
  echo "warning: Try $try to upload the $PRODUCT_BUNDLE_IDENTIFIER symbols failed or passed 4 minutes."
done
echo "error: The $PRODUCT_BUNDLE_IDENTIFIER symbols did not reach Crashlytics."
exit 1
