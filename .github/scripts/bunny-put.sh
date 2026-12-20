#!/usr/bin/env bash
# Usage: bunny-put.sh <local file> <path in storage zone> <content type>
# Uploads a file to the BunnyCDN storage zone at $BUNNY_STORAGE_URL, using
# $BUNNY_STORAGE_PASSWORD. Bunny verifies the SHA-256 checksum on receipt.
set -euo pipefail

file=$1
path=$2
content_type=$3

checksum=$(sha256sum "$file" | cut -d' ' -f1 | tr 'a-f' 'A-F')

curl -fsS --retry 3 --retry-all-errors \
    -X PUT "${BUNNY_STORAGE_URL%/}/$path" \
    -H "AccessKey: $BUNNY_STORAGE_PASSWORD" \
    -H "Checksum: $checksum" \
    -H "Content-Type: $content_type" \
    --data-binary "@$file" \
    -o /dev/null
