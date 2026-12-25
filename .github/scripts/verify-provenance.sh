#!/usr/bin/env bash
# Checks a release the way somebody who depends on it would: downloads every file from where it is served,
# and asks GitHub for the build provenance of those bytes.
#
# CHECKSUMS is the list the release run signed, one `sha256  name` per line. A name is a path in the Maven
# repository, or a file attached to the GitHub Release.
#
# Usage: verify-provenance.sh TAG CHECKSUMS
set -euo pipefail

TAG="$1"
CHECKSUMS="$2"
export REPOSITORY="${GITHUB_REPOSITORY:-NaCode-Studios/Kmemo}"
export ASSETS="https://github.com/$REPOSITORY/releases/download/$TAG"
WORK="$(mktemp -d)"
export WORK
trap 'rm -rf "$WORK"' EXIT

# Without this an empty list would check nothing and pass.
[ -s "$CHECKSUMS" ] || { echo "::error::$CHECKSUMS lists no files"; exit 1; }

# The keys the signatures are checked against, fetched once. Left to itself, `verify` fetches them again for
# every file.
gh attestation trusted-root > "$WORK/trusted-root.jsonl"

check() {
  local digest="$1" name="$2" url file attempt
  case "$name" in
    */*) url="https://repo1.maven.org/maven2/$name" ;;
    *) url="$ASSETS/$name" ;;
  esac
  file="$WORK/$digest-${name##*/}"
  if ! curl -sfL --retry 5 --retry-delay 20 --retry-all-errors -o "$file" "$url"; then
    echo "::error::$url could not be downloaded"
    return
  fi
  if [ "$(shasum -a 256 "$file" | cut -d' ' -f1)" != "$digest" ]; then
    echo "::error::$url is not the file this release built"
    return
  fi
  for attempt in 1 2 3 4 5; do
    if gh attestation verify "$file" --repo "$REPOSITORY" \
        --custom-trusted-root "$WORK/trusted-root.jsonl" > /dev/null 2> "$file.error"; then
      echo "verified $name"
      rm -f "$file" "$file.error"
      return
    fi
    # GitHub answers 404 for a file nobody signed. Anything else may be the network, and a request that
    # timed out must not be reported as a missing signature.
    if grep -q 'HTTP 404' "$file.error"; then
      echo "::error::$name has no provenance"
      return
    fi
    sleep $((attempt * 5))
  done
  echo "::error::$name could not be verified: $(tr '\n' ' ' < "$file.error")"
}
export -f check

# shellcheck disable=SC2016  # expanded by the inner shell, once per line
xargs -P 8 -L 1 bash -c 'check "$0" "$1"' < "$CHECKSUMS" > "$WORK/result"
grep -v '^verified' "$WORK/result" || true
total="$(grep -c . "$CHECKSUMS")"
verified="$(grep -c '^verified' "$WORK/result" || true)"
echo "$verified of $total files verified"
[ "$verified" -eq "$total" ]
