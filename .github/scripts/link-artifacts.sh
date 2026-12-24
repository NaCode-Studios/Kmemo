#!/usr/bin/env bash
# Records on GitHub which published artifacts this repository built and where they are, so that its
# Packages panel shows the publishing history. The files stay on Maven Central.
#
# It takes every released version, not only the new one: a version whose records are missing gets them on
# the next release. A record cannot be deleted, so one that exists is left alone.
#
# The digest is taken from the file Maven Central serves, which is the file the record is about.
#
# Usage: link-artifacts.sh [--dry-run] VERSION...
set -euo pipefail

DRY_RUN=""
if [ "${1:-}" = "--dry-run" ]; then DRY_RUN=1; shift; fi

OWNER="${GITHUB_REPOSITORY_OWNER:-NaCode-Studios}"
REPOSITORY="${GITHUB_REPOSITORY:-NaCode-Studios/Kmemo}"
GROUP="io.github.nacode-studios"
REGISTRY="https://repo1.maven.org/maven2/"
API="X-GitHub-Api-Version: 2026-03-10"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
recorded=0 present=0 failed=0

for version in "$@"; do
  for module in $("$(dirname "$0")/published-modules.sh"); do
    url="$REGISTRY${GROUP//.//}/$module/$version/$module-$version.jar"
    # A download cut short still reports the 200 it began with, and its digest would be of half a file.
    # `--retry-all-errors` is what keeps the exit code: with `--retry` alone curl 8.14.1 exits 0 there.
    if ! status="$(curl -s --retry 3 --retry-all-errors -o "$work/jar" -w '%{http_code}' "$url")"; then
      echo "::error::$url could not be downloaded"
      failed=$((failed + 1))
      continue
    fi
    case "$status" in
      200) ;;
      # The BOM has no jar, and a module that did not exist yet has nothing at that version.
      404) continue ;;
      *) echo "::error::$url answered $status"; failed=$((failed + 1)); continue ;;
    esac
    digest="sha256:$(shasum -a 256 "$work/jar" | cut -d' ' -f1)"
    # A digest nobody has recorded answers 404, which is the case this step exists for. The answer goes to
    # a file first: `grep -q` stops reading at a match, and under pipefail that would hide the match.
    if gh api -H "$API" "/orgs/$OWNER/artifacts/$digest/metadata/storage-records" \
        --jq '.storage_records[].artifact_url' > "$work/records" 2> "$work/error"; then
      if grep -qxF "$url" "$work/records"; then
        present=$((present + 1))
        continue
      fi
    elif ! grep -q 'HTTP 404' "$work/error"; then
      echo "::error::could not read the records of $module $version: $(cat "$work/error")"
      failed=$((failed + 1))
      continue
    fi
    if [ -n "$DRY_RUN" ]; then
      echo "would record $module $version $digest"
      recorded=$((recorded + 1))
    elif gh api -X POST "/orgs/$OWNER/artifacts/metadata/storage-record" -H "$API" --silent \
        -f name="$module" \
        -f version="$version" \
        -f digest="$digest" \
        -f registry_url="$REGISTRY" \
        -f artifact_url="$url" \
        -f repository="$GROUP" \
        -f github_repository="${REPOSITORY#*/}" \
        -f status="active"; then
      echo "recorded $module $version"
      recorded=$((recorded + 1))
    else
      echo "::error::could not record $module $version"
      failed=$((failed + 1))
    fi
  done
done

echo "$recorded recorded, $present already there, $failed failed"
[ "$failed" -eq 0 ]
