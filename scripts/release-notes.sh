#!/usr/bin/env bash
# Prints the release notes of a version: its CHANGELOG.md section and where the source code is.
# Usage: scripts/release-notes.sh <version> <commit>
set -euo pipefail
cd "$(dirname "$0")/.."
version="${1:?version}" commit="${2:?commit}"
section=$(awk -v h="## $version" '$0 == h { on = 1; next } on && /^## / { exit } on' CHANGELOG.md | sed -e '/./,$!d')
if [ -n "$section" ]; then
  printf "## What's new in %s\n\n%s\n\n" "$version" "$section"
else
  echo "::warning::CHANGELOG.md has no '## $version' section: the release notes carry no change description" >&2
fi
cat <<NOTES
## Source code

Backstage is GPL-3.0-or-later (a modified version of Dextop). The corresponding source of these APKs is this
repository at tag \`v$version\` (commit \`$commit\`): the "Source code" archives of this release.
The main app APKs name that commit in \`assets/backstage/THIRD_PARTY_NOTICES.txt\`.

Prebuilt third-party binaries inside the APK are redistributed unchanged; NOTICE.md and
\`licenses/third-party-sources.tsv\` name each one and where its source is published.

The APK also contains closed-source Google SDKs inherited from upstream Dextop (see NOTICE.md).
NOTES
