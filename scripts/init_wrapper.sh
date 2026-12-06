#!/usr/bin/env bash
set -euo pipefail
gradle wrapper --gradle-version 8.13 --distribution-type bin
chmod +x gradlew
echo "Gradle wrapper 8.13 generated."
