#!/usr/bin/env bash
# Type-checks the SwiftUI app sources from the CLI, without Xcode.
#
# It compiles against the *macOS* SDK (the only one in the Command Line Tools), so it proves the
# SwiftUI/OdysseyKit code is well-typed but NOT the iOS-only parts: GoogleMapView.swift is
# skipped entirely (`#if canImport(GoogleMaps) && os(iOS)`), as is anything else behind `#if os(iOS)`.
set -euo pipefail
cd "$(dirname "$0")/.."

swift build --package-path OdysseyKit >/dev/null
# Older toolchains put the module in a Modules folder, Xcode 27 right beside the library.
PRODUCTS="$(swift build --package-path OdysseyKit --show-bin-path)"

find Odyssey -name '*.swift' -print0 | xargs -0 swiftc -typecheck \
  -parse-as-library \
  -swift-version 6 \
  -target "$(uname -m)-apple-macos14.0" \
  -sdk "$(xcrun --show-sdk-path)" \
  -I "$PRODUCTS/Modules" -I "$PRODUCTS"

echo "typecheck ok"
