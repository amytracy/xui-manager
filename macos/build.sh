#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"
mkdir -p build/cache
flags=(-module-cache-path build/cache -target "$(uname -m)-apple-macos13")
swiftc "${flags[@]}" Sources/{Transfer,Session,Receiver,Camera}.swift Tests/main.swift -o build/tests
build/tests
swiftc "${flags[@]}" Sources/{Transfer,Receiver}.swift Tests/Integration.swift -o build/integration
app="build/XUI Manager.app"
mkdir -p "$app/Contents/MacOS" "$app/Contents/Resources" build/App.iconset
swiftc "${flags[@]}" -O Sources/*.swift -o "$app/Contents/MacOS/XUIManager"
swiftc "${flags[@]}" Icon.swift -o build/icon
build/icon
iconutil -c icns build/App.iconset -o "$app/Contents/Resources/AppIcon.icns"
cp Info.plist "$app/Contents/"
codesign --force --sign - "$app"
codesign --verify --strict "$app"
echo "$PWD/$app"
