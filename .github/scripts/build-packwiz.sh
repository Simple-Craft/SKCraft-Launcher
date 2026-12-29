#!/usr/bin/env bash
# Builds the packwiz that Creator Tools downloads, for every kind of computer.
#
#   build-packwiz.sh <output folder> <properties file> <URL of the folder the builds will be in>
#
# packwiz has no releases of its own, so this pins a commit. To move to a newer one, change
# PACKWIZ_COMMIT and try the Mods window with it: PackEditor and
# CurseforgeCheck read some of what packwiz prints.
set -euo pipefail

PACKWIZ_COMMIT=170b22d785959dda5876b54b7f16e1b807a57fb6

out=$1
properties=$2
url=${3%/}/

mkdir -p "$out"
out=$(cd "$out" && pwd)
source=$(mktemp -d)
trap 'rm -rf "$source"' EXIT

git -C "$source" init -q
git -C "$source" fetch -q --depth 1 https://github.com/packwiz/packwiz.git "$PACKWIZ_COMMIT"
git -C "$source" checkout -q FETCH_HEAD

{
  echo "# packwiz $PACKWIZ_COMMIT"
  echo "url=$url"
} > "$properties"

for target in windows-amd64 linux-amd64 darwin-amd64 darwin-arm64; do
  file="packwiz-$target"
  case $target in windows-*) file="$file.exe" ;; esac
  # Without paths or dates in it, the same source gives the same file
  (cd "$source" && CGO_ENABLED=0 GOOS=${target%-*} GOARCH=${target#*-} \
    go build -trimpath -buildvcs=false -ldflags='-s -w' -o "$out/$file" .)
  echo "$target=$(sha256sum "$out/$file" | cut -d' ' -f1)" >> "$properties"
done
cp "$source/LICENSE" "$out/packwiz-LICENSE.txt"
cat "$properties"
