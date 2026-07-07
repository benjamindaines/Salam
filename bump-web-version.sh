#!/usr/bin/env bash
#
# Single bump point for the web-companion version.
#
#   ./bump-web-version.sh <new-version>      # set an explicit version
#   ./bump-web-version.sh                    # auto-increment current + 1
#
# Keeps all three version markers in lock-step (drift is what causes a stuck
# "update available" banner):
#   - src/main/assets/web-companion/index.html   ?v=<N> on every asset URL
#   - src/main/assets/web-companion/sw.js        const CACHE_NAME = 'companion-v<N>'
#   - src/main/assets/web-companion/version.json  { "version": <N> }  (server-polled "latest")
#
# The app compares the ?v= it booted with against version.json; they must match
# or a long-lived tab prompts to refresh. This script sets ALL markers to the
# same value, so it also repairs any existing mismatch.
set -euo pipefail

dir="$(cd "$(dirname "$0")" && pwd)/src/main/assets/web-companion"
index="$dir/index.html"
sw="$dir/sw.js"
version_json="$dir/version.json"

cur="$(grep -oE '[0-9]+' "$version_json" | head -1)"
new="${1:-$((cur + 1))}"

if ! [[ "$new" =~ ^[0-9]+$ ]]; then
    echo "error: version must be an integer (got '$new')" >&2
    exit 1
fi

echo "web-companion version: $cur -> $new"

sed -i -E "s/([?&]v=)[0-9]+/\1$new/g" "$index"
sed -i -E "s/(companion-v)[0-9]+/\1$new/g" "$sw"
printf '{ "version": %s }\n' "$new" > "$version_json"

echo "updated:"
grep -n "?v=" "$index"
grep -n "companion-v" "$sw"
echo -n "version.json: "; cat "$version_json"
