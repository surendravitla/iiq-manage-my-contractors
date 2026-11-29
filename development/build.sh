#!/bin/sh
# Rebuilds the plugin JAR from source against your own IdentityIQ libraries (JDK 11 or later).
# Usage: ./build.sh /path/to/identityiq/WEB-INF
set -e
WEBINF="${1:?Usage: ./build.sh /path/to/identityiq/WEB-INF}"
cd "$(dirname "$0")"
rm -rf build && mkdir build
javac --release 11 -cp "$WEBINF/lib/*:$WEBINF/classes" -d build $(find src -name '*.java')
jar cf ../lib/manage-my-contractors.jar -C build .
echo "Built. Re-zip the plugin folder to install it."
