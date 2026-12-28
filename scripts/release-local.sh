#!/usr/bin/env bash
# Builds the signed release APKs on this machine and publishes them as the GitHub release of the current version.
# Publishing creates the tag; CI then runs its tests on it and leaves the published APKs as they are.
# Usage: scripts/release-local.sh [--build-only | --publish-only]
set -euo pipefail
. "$(dirname "$0")/lib.sh"
cd "$ROOT"
setup_toolchain_env
mode="${1:-all}"
case "$mode" in all | --build-only | --publish-only) ;; *) die "unknown option: $mode" ;; esac
version=$(sed -n 's/^version=//p' backstage/version.properties)
tag="v$version"
commit=$(git rev-parse HEAD)
repo=$(gh api 'repos/{owner}/{repo}' --jq .full_name)
expected="${BACKSTAGE_EXPECT_CERT_SHA256:-f7deb2c28a5e45c9f1a13003d25766842bf6940b97116aa2bcc31a39b4976c73}"
export BACKSTAGE_EXPECT_CERT_SHA256="$expected" BACKSTAGE_TARGET_PLATFORM=android-arm64 BACKSTAGE_WRITE_SHA256SUMS=0
signer=$(find "$ANDROID_HOME/build-tools" -name apksigner | sort -V | tail -n 1)
[ -n "$signer" ] || die "apksigner not found in $ANDROID_HOME/build-tools"
apks=("backstage-$version-arm64-v8a-release.apk" "backstage-play-$version-arm64-v8a-release.apk" "backstage-play-agent-$version-release.apk")
out="$ROOT/build/release/$tag"

check_signatures() {
  local apk actual
  for apk in "${apks[@]}"; do
    actual=$("$signer" verify --print-certs "$1/$apk" | awk '/^Signer #[0-9]+ certificate SHA-256 digest:/ {print $NF}')
    [ "$actual" = "$expected" ] || die "$apk is signed with an unexpected certificate"
  done
}

[ -z "$(git status --porcelain)" ] || die "the work tree has uncommitted changes"
git fetch -q origin main
[ "$commit" = "$(git rev-parse origin/main)" ] || die "HEAD is not origin/main: push first"
tags=$(git ls-remote --tags origin "refs/tags/$tag")
[ -z "$tags" ] || die "$tag exists already"

if [ "$mode" != --publish-only ]; then
  scripts/build-apk.sh release
  scripts/verify-apk.sh "dist/${apks[0]}" --release
  scripts/build-companion.sh release
  scripts/build-apk.sh release --flavor play --no-prepare
  check_signatures dist
  rm -rf "$out"
  mkdir -p "$out"
  for apk in "${apks[@]}"; do cp "dist/$apk" "$out/"; done
  (cd "$out" && sha256sum -- "${apks[@]}" > SHA256SUMS)
  echo "$commit" > "$out/COMMIT"
fi

if [ "$mode" != --build-only ]; then
  [ "$(cat "$out/COMMIT")" = "$commit" ] || die "$out was built from another commit"
  check_signatures "$out"
  (cd "$out" && sha256sum -- "${apks[@]}" | diff - SHA256SUMS) || die "SHA256SUMS does not match the APKs"
  previous=$(gh api "repos/$repo/releases/latest" --jq .tag_name)
  scripts/release-notes.sh "$version" "$commit" > "$out/NOTES.md"
  printf '\n\n**Full Changelog**: https://github.com/%s/compare/%s...%s\n' "$repo" "$previous" "$tag" >> "$out/NOTES.md"
  # A draft until every file is there, so nobody (and no CI run) ever sees the release without its APKs.
  gh release create "$tag" -R "$repo" --draft --target "$commit" --title "$tag" --notes-file "$out/NOTES.md" \
    "${apks[@]/#/$out/}" "$out/SHA256SUMS"
  id=$(gh api "repos/$repo/releases" --jq "[.[] | select(.draft and .tag_name == \"$tag\")][0].id")
  [ "$(gh api "repos/$repo/releases/$id" --jq '[.assets[] | select(.state == "uploaded")] | length')" = 4 ] ||
    die "the draft release $id lacks files"
  gh api -X PATCH "repos/$repo/releases/$id" -F draft=false -f make_latest=true --jq .html_url
fi
