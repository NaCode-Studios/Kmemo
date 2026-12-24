#!/usr/bin/env bash
# Waits until every published module of a version resolves from Maven Central, and fails if one does not.
#
# Central reports a deployment as published before its servers have all of it. The modules are polled
# together, so the wait is as long as the slowest one.
#
# Usage: await-central.sh VERSION [MINUTES]
set -euo pipefail

VERSION="$1"
MINUTES="${2:-60}"
BASE="https://repo1.maven.org/maven2/io/github/nacode-studios"
pending="$("$(dirname "$0")/published-modules.sh")"
deadline=$((SECONDS + MINUTES * 60))

while :; do
  missing=""
  for module in $pending; do
    curl -sfI "$BASE/$module/$VERSION/$module-$VERSION.pom" > /dev/null || missing="$missing $module"
  done
  [ -n "$missing" ] || break
  if [ "$SECONDS" -ge "$deadline" ]; then
    echo "::error::not on Maven Central after $MINUTES minutes:$missing"
    exit 1
  fi
  echo "waiting for$missing"
  pending="$missing"
  sleep 30
done
echo "$VERSION resolves from Maven Central"
