#!/usr/bin/env bash
# Run scripts/publish-release.sh <tag> from the asset directory with GH_REPO and PRERELEASE set.
set -euo pipefail

tag=$1

fail() {
  echo "::error::$*" >&2
  exit 1
}

find_release() {
  local output
  if output=$(gh release view "$tag" --json databaseId,isDraft 2>&1); then
    printf '%s\n' "$output"
  elif [[ "$output" == "release not found" ]]; then
    # A successful listing can confirm absence and includes drafts.
    gh api "repos/$GH_REPO/releases" --paginate --slurp |
      jq -cer --arg tag "$tag" 'first(.[][] | select(.tag_name == $tag) | {databaseId: .id, isDraft: .draft}) // ""' ||
      fail "无法列出 $GH_REPO 的 Release"
  else
    fail "查询 Release $tag 失败：$output"
  fi
}

confirm_draft() {
  local draft_status
  draft_status=$(gh api "repos/$GH_REPO/releases/$release_id" | jq -r --arg tag "$tag" '
    if .draft == false then "published"
    elif .draft == true then (if .tag_name == $tag then "draft" else "retagged" end)
    else empty end
  ') || fail "无法确认 Release $tag 仍是草稿"
  case "$draft_status" in
    draft) ;;
    published) fail "Release $tag 已公开，停止覆盖附件，请重跑" ;;
    retagged) fail "Release $tag 的草稿已改了标签，停止上传" ;;
    *) fail "无法确认 Release $tag 仍是草稿" ;;
  esac
}

confirm_published() {
  local status
  status=$(gh api "repos/$GH_REPO/releases/$release_id" | jq -r --arg tag "$tag" '
    if .tag_name != $tag then "retagged"
    elif .draft == false then "published"
    elif .draft == true then "draft"
    else empty end
  ') || fail "无法确认 Release $tag 仍是已公开状态"
  case "$status" in
    published) ;;
    retagged) fail "Release $tag 已改了标签，停止补传附件" ;;
    draft) fail "Release $tag 不再是已公开状态，停止补传附件" ;;
    *) fail "无法确认 Release $tag 仍是已公开状态" ;;
  esac
}

upload_asset() {
  local file=$1 name=${1#./} encoded
  encoded=$(jq -rn --arg n "$name" '$n|@uri')
  gh api -X POST "https://uploads.github.com/repos/$GH_REPO/releases/$release_id/assets?name=$encoded" \
    -H "Content-Type: application/octet-stream" --input "$file" >/dev/null || fail "无法上传附件：$name"
}

delete_asset() {
  gh api -X DELETE "repos/$GH_REPO/releases/assets/$1" || fail "无法删除草稿附件：$2"
}

sha256() {
  local sum
  sum=$(shasum -a 256) || return 1
  printf 'sha256:%s\n' "${sum%% *}"
}

release=$(find_release)
if [[ -z "$release" ]]; then
  echo "创建 Release $tag 的草稿"
  create_flags=(--verify-tag --notes-from-tag --title "$tag" --draft)
  if [[ "$PRERELEASE" == true ]]; then
    create_flags+=(--prerelease)
  fi
  gh release create "$tag" "${create_flags[@]}" || fail "无法创建 Release $tag 的草稿"
  release=$(find_release)
  [[ -n "$release" ]] || fail "新建草稿后查不到 Release $tag"
fi
release_id=$(jq -er '.databaseId' <<<"$release")
is_draft=$(jq -r '.isDraft' <<<"$release")

shopt -s nullglob dotglob
set --
for file in ./*; do
  if [[ -f "$file" && ! -L "$file" ]]; then
    set -- "$@" "$file"
  fi
done

if [[ "$is_draft" == true ]]; then
  for file do
    name=${file#./}
    confirm_draft
    assets=$(gh api "repos/$GH_REPO/releases/$release_id/assets" --paginate --slurp) || fail "无法读取 Release $tag 的附件"
    old_id=$(jq -r --arg name "$name" 'first(.[][] | select(.name == $name) | .id) // empty' <<<"$assets")
    if [[ -n "$old_id" ]]; then delete_asset "$old_id" "$name"; fi
    echo "上传草稿附件：$name"
    upload_asset "$file"
  done
fi

assets=$(gh api "repos/$GH_REPO/releases/$release_id/assets" --paginate --slurp) || fail "无法读取 Release $tag 的附件"
if [[ "$is_draft" == false ]]; then
  incomplete=$(jq -c '[.[][] | select(.state != "uploaded") | .name]' <<<"$assets")
  if [[ "$incomplete" != '[]' ]]; then
    names=$(jq -r 'join("、")' <<<"$incomplete")
    pronoun=它
    if [[ $(jq 'length' <<<"$incomplete") -gt 1 ]]; then pronoun=它们; fi
    fail "附件没有传完：$names，请到 Release 网页删掉${pronoun}再重跑"
  fi
fi
missing=()
for file do
  name=${file#./}
  asset=$(jq -c --arg name "$name" 'first(.[][] | select(.name == $name))' <<<"$assets")
  if [[ -z "$asset" && "$is_draft" == false ]]; then
    missing+=("$file")
    continue
  fi
  digest=$(jq -r '.digest // empty' <<<"$asset")
  if [[ -n "$asset" && -z "$digest" ]]; then
    echo "下载附件核对摘要：$name"
    asset_id=$(jq -er '.id' <<<"$asset")
    digest=$(gh api "repos/$GH_REPO/releases/assets/$asset_id" -H "Accept: application/octet-stream" | sha256) ||
      fail "无法下载附件并计算摘要：$name"
  fi
  expected=$(sha256 <"$file") || fail "无法计算附件摘要：$name"
  if [[ "$digest" != "$expected" ]]; then
    if [[ "$is_draft" == true ]]; then
      fail "草稿附件缺失或摘要不一致：$name"
    fi
    fail "已公开的附件内容不一致：$name"
  fi
done

if [[ "$is_draft" == true ]]; then
  flags=(-F draft=false -F "prerelease=$PRERELEASE")
  if [[ "$PRERELEASE" != true ]]; then
    # An old tag may be run again after a newer release, which stays the latest.
    versions=$(gh api "repos/$GH_REPO/releases" --paginate --slurp |
      jq -er '[.[][] | select(.draft == false and .prerelease == false) | .tag_name] | join("\n")') || fail "无法列出 $GH_REPO 的 Release"
    highest=$(printf '%s\n' "$tag" "$versions" | grep -E '^v[0-9]+\.[0-9]+\.[0-9]+$' | sort -V | tail -1)
    latest=true
    if [[ "$highest" != "$tag" ]]; then latest=false; fi
    flags+=(-f "make_latest=$latest")
  fi
  confirm_draft
  echo "附件核对通过，公开 Release $tag"
  gh api -X PATCH "repos/$GH_REPO/releases/$release_id" "${flags[@]}" >/dev/null ||
    fail "无法公开 Release $tag"
elif [[ "${#missing[@]}" -gt 0 ]]; then
  # Check every existing file before changing a published release.
  for file in "${missing[@]}"; do
    confirm_published
    echo "补传附件：${file#./}"
    upload_asset "$file"
  done
else
  echo "Release $tag 的附件已齐全，未修改"
fi
