#!/usr/bin/env bash
# publish-npm.sh publish <version> <tgz dir>: upload the five packages under the
#   candidate tag, then wait until every one of them can be downloaded.
# publish-npm.sh promote <version>: move latest, or next for a prerelease.
set -euo pipefail

version=$2
deadline=0
names=(clauderc-{darwin,linux}-{arm64,x64} clauderc)
body=$(mktemp)
trap 'rm -f "$body"' EXIT

fail() {
  echo "::error::$*" >&2
  exit 1
}

# A slow request or the last sleep must not extend the shared deadline.
limit_time() {
  local left j pending=
  limit=$1
  (( deadline )) || return 0
  left=$((deadline - $(date +%s)))
  if (( left <= 0 )); then
    for j in "${!names[@]}"; do
      pending="${pending:+$pending、}@arcdent/${names[j]} ${last[j]}"
    done
    fail "五个包都已上传，但等了 60 分钟仍没全部就绪：$pending。不用重新发版，运行 gh run rerun $GITHUB_RUN_ID --failed 接着等"
  fi
  if (( left < limit )); then limit=$left; fi
}

fetch() {
  local code retry=3
  limit_time 30
  # The wait loop asks again by itself, and curl's retries could outlast the deadline.
  if (( deadline )); then retry=0; fi
  code=$(curl -sSL --retry "$retry" --retry-max-time "$limit" --connect-timeout 5 --max-time "$limit" -o "$body" -w '%{http_code}' "$@") ||
    { status="curl 退出码 $?"; return 1; }
  status="HTTP $code"
  [[ $code == 200 ]]
}

sha512() { openssl dgst -sha512 -binary "$1" | openssl base64 -A; }

verify() {
  [[ $1 == "${want[i]}" ]] || fail "@arcdent/$name@$version 在 registry 上的内容和这次构建的包不一致：registry $1，本地 ${want[i]}"
}

# This endpoint and dist-tags below are not cached by the CDN.
read_dist() {
  local fields
  integrity= url=
  if ! fetch "https://registry.npmjs.org/@arcdent%2f$name/$version"; then
    [[ $status == 'HTTP 404' ]] || return 1
    status="还查不到"
    return 0
  fi
  status="无法解析版本信息"
  fields=$(jq -er '.dist | [.integrity // error, .tarball // error] | @tsv' "$body") || return 1
  read -r integrity url <<<"$fields"
  verify "$integrity"
}

# What npm install reads, cached for up to five minutes. A platform package
# missing here is skipped without an error, leaving a clauderc that cannot start.
listed() {
  fetch -H 'Accept: application/vnd.npm.install-v1+json' "https://registry.npmjs.org/@arcdent%2f$name" || return 1
  status="npm i 还看不到"
  jq -e --arg v "$version" '.versions[$v]' "$body" >/dev/null
}

read_tag() {
  fetch "https://registry.npmjs.org/-/package/@arcdent%2f$1/dist-tags" &&
    jq -er --arg tag "$tag" 'objects | .[$tag] // ""' "$body" ||
    fail "无法读取 @arcdent/$1 的 $tag 标签"
}

higher() {
  [[ -n $1 && $1 != "$version" && $(printf '%s\n' "$1" "$version" | sort -V | tail -1) == "$1" ]]
}

if [[ $1 == publish ]]; then
  for i in "${!names[@]}"; do
    tgz[i]="$3/arcdent-${names[i]}-$version.tgz"
    want[i]="sha512-$(sha512 "${tgz[i]}")" || fail "读不到 ${tgz[i]}"
  done
  # Check even the last package before uploading the first one on a rerun.
  for i in "${!names[@]}"; do
    name=${names[i]}
    read_dist || fail "无法核对 @arcdent/$name@$version：$status"
    if [[ -n $integrity ]]; then unset 'tgz[i]'; fi
  done
  for i in "${!tgz[@]}"; do
    if ! output=$(npm publish --access public --tag candidate "${tgz[i]}" 2>&1); then
      [[ $output =~ previously\ (published|staged)\ version ]] && continue
      printf '%s\n' "$output"
      fail "上传 @arcdent/${names[i]}@$version 失败"
    fi
    echo "已上传 @arcdent/${names[i]}@$version"
  done

  deadline=$(( $(date +%s) + 3600 ))
  while :; do
    for i in "${!names[@]}"; do
      name=${names[i]}
      if read_dist && [[ -n $url ]] && listed && { fetch "$url" || { status="tgz $status"; false; }; }; then
        actual="sha512-$(sha512 "$body")"
        verify "$actual"
        echo "@arcdent/$name@$version 可以安装了，内容和这次构建一致"
        unset 'names[i]'
      else
        last[i]=$status
      fi
    done
    (( ${#names[@]} )) || exit 0
    limit_time 10
    sleep "$limit"
  done
elif [[ $1 == promote ]]; then
  tag=latest
  if [[ $version == *-* ]]; then tag=next; fi
  current=$(read_tag clauderc)
  if higher "$current"; then
    echo "@arcdent/clauderc 的 $tag 已经是更高的 $current，这次不改"
    exit 0
  fi
  for name in "${names[@]}"; do
    current=$(read_tag "$name")
    if [[ $current == "$version" ]] || higher "$current"; then continue; fi
    message="@arcdent/$name 的 $tag 没能切到 $version，检查 npm 网站上这个包的 trusted publisher 是否勾选了 Allow npm dist-tag，改好后重跑失败的任务"
    npm dist-tag add "@arcdent/$name@$version" "$tag" || fail "$message"
    current=$(read_tag "$name")
    for attempt in {1..6}; do
      [[ $current == "$version" ]] && break
      sleep 5
      current=$(read_tag "$name")
    done
    [[ $current == "$version" ]] || fail "$message"
  done
fi
