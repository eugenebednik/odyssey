#!/usr/bin/env bash
# Runs the OdysseyKit test suite (Swift Testing).
#
# With full Xcode selected, plain `swift test` works. With only the Command Line Tools,
# SwiftPM does not add Testing.framework to the search paths, so we pass them explicitly.
set -euo pipefail
cd "$(dirname "$0")/../OdysseyKit"

DEV_DIR="$(xcode-select -p)"
if [[ "$DEV_DIR" == *CommandLineTools* ]]; then
  FRAMEWORKS="$DEV_DIR/Library/Developer/Frameworks"
  LIBS="$DEV_DIR/Library/Developer/usr/lib"
  exec swift test \
    -Xswiftc -F -Xswiftc "$FRAMEWORKS" \
    -Xlinker -F -Xlinker "$FRAMEWORKS" \
    -Xlinker -rpath -Xlinker "$FRAMEWORKS" \
    -Xlinker -rpath -Xlinker "$LIBS" \
    "$@"
fi
exec swift test "$@"
