#!/usr/bin/env bash
# Runs a build command, and runs it again (at most twice more) only when it failed downloading from a Maven
# repository: Maven Central sometimes refuses or drops a download (HTTP 429, resets, time-outs). Any other failure,
# such as a failing test or a compile error, fails at once, also when a download failed in the same run.
#   .github/scripts/retry-downloads.sh mvn -B -ntp install
#   .github/scripts/retry-downloads.sh ./build.sh
set -uo pipefail

DOWNLOAD='Could not transfer (artifact|metadata)|Failed to read artifact descriptor|Could not resolve dependencies|could not be resolved|status code: (408|429|5[0-9][0-9])|Connection reset|Connect(ion)? timed out|Read timed out|Remote host terminated the handshake|Premature end of Content-Length'
OTHER='There are test failures|Tests run: [0-9]+, Failures: [1-9]|Tests run: [0-9]+, Failures: [0-9]+, Errors: [1-9]|COMPILATION ERROR|Test Files .*[0-9]+ failed|Tests .*[0-9]+ failed|error TS[0-9]+'
ATTEMPTS=3

log="$(mktemp)"
trap 'rm -f "$log"' EXIT
for (( attempt = 1; ; attempt++ )); do
  "$@" 2>&1 | tee "$log"
  status=${PIPESTATUS[0]}
  (( status == 0 )) && exit 0
  if (( attempt >= ATTEMPTS )) || ! grep -qE "$DOWNLOAD" "$log" || grep -qE "$OTHER" "$log"; then
    exit "$status"
  fi
  wait=$(( attempt * ${RETRY_PAUSE:-30} ))
  echo "::warning::A download from a Maven repository failed (attempt $attempt of $ATTEMPTS); trying again in $wait s"
  # Maven records a failed download and won't try it again in a later run; forget those records first.
  find "${MAVEN_REPO:-$HOME/.m2/repository}" \( -name '*.lastUpdated' -o -name 'resolver-status.properties' \) \
    -delete 2>/dev/null || true
  sleep "$wait"
done
