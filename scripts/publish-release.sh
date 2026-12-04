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

sha256() {
  local sum
  sum=$(shasum -a 256) || return 1
  printf 'sha256:%s\n' "${sum%% *}"
}

release=$(find_release)
if [[ -z "$release" ]]; then
  echo "创建 Release $tag 的草稿"
  create_flags=(--verify-tag --generate-notes --title "$tag" --draft)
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
    echo "上传草稿附件：${file#./}"
    gh release upload "$tag" --clobber "$file" || fail "无法上传附件：${file#./}"
  done
fi

assets=$(gh api "repos/$GH_REPO/releases/$release_id/assets" --paginate --slurp) || fail "无法读取 Release $tag 的附件"
if [[ "$is_draft" == false ]]; then
  incomplete=$(jq -c 'first(.[][] | select(.state != "uploaded"))' <<<"$assets")
  if [[ -n "$incomplete" ]]; then
    name=$(jq -r '.name' <<<"$incomplete")
    fail "附件没有传完：$name，请到 Release 网页删掉它再重跑"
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
  echo "附件核对通过，公开 Release $tag"
  gh release edit "$tag" --draft=false "--prerelease=$PRERELEASE" || fail "无法公开 Release $tag"
elif [[ "${#missing[@]}" -gt 0 ]]; then
  # Check every existing file before changing a published release.
  for file in "${missing[@]}"; do
    echo "补传附件：${file#./}"
    gh release upload "$tag" "$file" || fail "无法上传附件：${file#./}"
  done
else
  echo "Release $tag 的附件已齐全，未修改"
fi
