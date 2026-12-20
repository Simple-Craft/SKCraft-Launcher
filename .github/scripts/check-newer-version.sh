#!/usr/bin/env bash
# Usage: check-newer-version.sh <latest.json URL> <version>
# Fails unless <version> is strictly newer than the version latest.json lists,
# since launchers only ever update to a higher version.
set -euo pipefail

url=$1
version=$2

live=$(curl -fsS --retry 3 -H 'Cache-Control: no-cache' "$url" | jq -r .version)
echo "Live version: $live, releasing: $version"

newest=$(printf '%s\n%s\n' "$live" "$version" | sort -V | tail -n 1)
if [ "$live" = "$version" ] || [ "$newest" != "$version" ]; then
    echo "::error::$version isn't newer than the live version $live. Bump the version in build.gradle."
    exit 1
fi
