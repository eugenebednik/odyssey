#!/bin/sh
# Xcode Cloud runs this straight after it clones the repository.
#
# The clone is missing the two files a build needs, both gitignored on purpose:
#   - Odyssey.xcodeproj, which XcodeGen generates from project.yml;
#   - Config.xcconfig, which carries the keys.
# This makes both, the second from the workflow's environment variables (App Store Connect →
# Xcode Cloud → the workflow → Environment). docs/app-store.md lists them. It then puts the
# package versions pinned in ios/Package.resolved into the generated project.
set -eu

cd "$CI_PRIMARY_REPOSITORY_PATH/ios"

missing=""
for name in DEVELOPMENT_TEAM GMS_API_KEY GOOGLE_CLIENT_ID GOOGLE_REVERSED_CLIENT_ID; do
    eval "value=\${$name:-}"
    [ -n "$value" ] || missing="$missing $name"
done
if [ -n "$missing" ]; then
    # Better to stop here than to send testers a build with a blank map and no sign-in.
    echo "error: add these to the Xcode Cloud workflow's environment variables:$missing" >&2
    exit 1
fi

# `//` starts a comment in an xcconfig file, so the URL is written with `/$()/`.
api_host="${ODYSSEY_API_HOST:-odyssey-planner-api.fly.dev}"
{
    printf '%s\n' "// Written by ci_scripts/ci_post_clone.sh on Xcode Cloud. Not a file to edit."
    printf 'API_BASE_URL = https:/$()/%s\n' "$api_host"
    printf 'DEVELOPMENT_TEAM = %s\n' "$DEVELOPMENT_TEAM"
    printf 'GMS_API_KEY = %s\n' "$GMS_API_KEY"
    printf 'GOOGLE_CLIENT_ID = %s\n' "$GOOGLE_CLIENT_ID"
    printf 'GOOGLE_REVERSED_CLIENT_ID = %s\n' "$GOOGLE_REVERSED_CLIENT_ID"
} > Config.xcconfig

export HOMEBREW_NO_AUTO_UPDATE=1 HOMEBREW_NO_INSTALL_CLEANUP=1
brew install xcodegen
xcodegen generate

# Xcode Cloud builds with automatic package resolution turned off: it only fetches the versions a
# Package.resolved pins, and refuses to build without one. A generated project has none, so the
# one kept in ios/ goes where Xcode looks for it. After changing a package in project.yml,
# refresh that file (docs/app-store.md, "Xcode Cloud").
swiftpm=Odyssey.xcodeproj/project.xcworkspace/xcshareddata/swiftpm
mkdir -p "$swiftpm"
cp Package.resolved "$swiftpm/Package.resolved"
xcodebuild -resolvePackageDependencies -project Odyssey.xcodeproj -scheme Odyssey
