#!/usr/bin/env bash
# The modules that go to Maven Central, one per line, read from the build rather than listed by hand.
set -euo pipefail
grep -l '^mavenPublishing {' -- */build.gradle.kts | xargs -n1 dirname
