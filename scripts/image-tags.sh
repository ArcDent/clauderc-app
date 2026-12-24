#!/usr/bin/env bash
# Run scripts/image-tags.sh <image> <version> with REGISTRY_USER and REGISTRY_TOKEN set.
# Prints which floating tags of a ghcr.io image this version may take, as
# minor=true|false and latest=true|false: a tag never goes back to an older release.
set -euo pipefail

repo=${1#ghcr.io/}
version=$2
body=$(mktemp)
trap 'rm -f "$body"' EXIT

fail() {
  echo "::error::$*" >&2
  exit 1
}

fetch() {
  code=$(curl -sSL --retry 3 --connect-timeout 5 --max-time 30 -o "$body" -w '%{http_code}' "$@") || fail "无法连接 ghcr.io"
}

# A prerelease has only its own tag.
if [[ $version == *-* ]]; then
  printf 'minor=false\nlatest=false\n'
  exit 0
fi

fetch -u "$REGISTRY_USER:$REGISTRY_TOKEN" "https://ghcr.io/token?service=ghcr.io&scope=repository:$repo:pull"
token=$(jq -er .token "$body") || fail "拿不到读取 $repo 的凭证：HTTP $code"

tags= last=
while :; do
  fetch -H "Authorization: Bearer $token" "https://ghcr.io/v2/$repo/tags/list?n=1000&last=$last"
  # Nothing has been pushed yet.
  if [[ $code == 404 ]]; then break; fi
  [[ $code == 200 ]] || fail "无法读取 $repo 已有的标签：HTTP $code"
  page=$(jq -r '.tags // [] | .[]' "$body") || fail "无法解析 $repo 已有的标签"
  next=${page##*$'\n'}
  if [[ -z $page || $next == "$last" ]]; then break; fi
  tags+=$page$'\n'
  last=$next
done

# The highest release among this version and the pushed ones that start with $1.
highest() {
  { echo "$version"; printf '%s' "$tags"; } | grep -E '^[0-9]+\.[0-9]+\.[0-9]+$' | awk -v p="$1" 'index($0, p) == 1' | sort -V | tail -1
}

[[ $(highest "${version%.*}.") == "$version" ]] && echo minor=true || echo minor=false
[[ $(highest "") == "$version" ]] && echo latest=true || echo latest=false
