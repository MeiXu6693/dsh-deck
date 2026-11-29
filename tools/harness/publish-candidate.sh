#!/usr/bin/env bash
# Publish signed Harness candidates to GitHub Releases.
# Requires: GITHUB_TOKEN (repo contents:write) and RELEASE_DIR with the built artifacts.
# Expected layout: $RELEASE_DIR/latest/{Mika-Harness-latest.apk,Mika-Harness-AndroidTest.apk,harness-runtime.zip}
#                  $RELEASE_DIR/alpha/{harness-runtime.zip}
#                  $RELEASE_DIR/catalog-build/harness-catalog.zip
set -euo pipefail
: "${GITHUB_TOKEN:?Set GITHUB_TOKEN (repo contents:write)}"
: "${RELEASE_DIR:?Set RELEASE_DIR to the release root (contains latest/, alpha/, catalog-build/)}"
repo=${GITHUB_REPO:-MeiXu6693/Mika}
api=https://api.github.com/repos/$repo
upload=https://uploads.github.com/repos/$repo
auth=(-H "Authorization: Bearer $GITHUB_TOKEN" -H "Accept: application/vnd.github+json" -H "X-GitHub-Api-Version: 2022-11-28")

release_json() { curl -fsS "${auth[@]}" "$api/releases/tags/$1"; }

ensure_release() {
  local tag=$1 name=$2 body=$3 prerelease=$4
  if ! release_json "$tag" >/dev/null 2>&1; then
    curl -fsS -X POST "${auth[@]}" "$api/releases" \
      -d "{"tag_name":"$tag","name":"$name","body":"$body","prerelease":$prerelease,"target_commitish":"integration/harness"}" >/dev/null
    echo "created release $tag"
  else
    echo "release $tag exists"
  fi
}

upload_asset() {
  local tag=$1 file=$2 name id
  name=$(basename "$file")
  [ -f "$file" ] || { echo "missing $file" >&2; return 1; }
  id=$(release_json "$tag" | python3 -c 'import json,sys; print(json.load(sys.stdin)["id"])')
  local existing
  existing=$(release_json "$tag" | python3 -c "import json,sys; print(next((a['id'] for a in json.load(sys.stdin)['assets'] if a['name']=='$name'), ''))")
  if [ -n "$existing" ]; then
    curl -fsS -X DELETE "${auth[@]}" "$api/releases/assets/$existing" >/dev/null
    echo "replaced $name"
  fi
  echo "uploading $name ($(du -h "$file" | cut -f1))"
  curl -fsS -X POST "${auth[@]}" -H "Content-Type: application/octet-stream" \
    --data-binary @"$file" "$upload/releases/$id/assets?name=$name" >/dev/null
}

ensure_release harness-catalog "Mika Harness catalog" "Signed Harness release catalog (schema 2)." false
ensure_release harness-latest "Mika Harness latest" "latest runtime bundle and APK" false
ensure_release harness-alpha "Mika Harness alpha" "alpha runtime bundle" true

upload_asset harness-catalog "$RELEASE_DIR/catalog-build/harness-catalog.zip"
upload_asset harness-latest "$RELEASE_DIR/latest/harness-runtime.zip"
upload_asset harness-latest "$RELEASE_DIR/latest/Mika-Harness-latest.apk"
upload_asset harness-latest "$RELEASE_DIR/latest/Mika-Harness-AndroidTest.apk"
upload_asset harness-alpha "$RELEASE_DIR/alpha/harness-runtime.zip"
upload_asset harness-alpha "$RELEASE_DIR/latest/Mika-Harness-latest.apk"
upload_asset harness-alpha "$RELEASE_DIR/latest/Mika-Harness-AndroidTest.apk"

echo "done: https://github.com/$repo/releases"