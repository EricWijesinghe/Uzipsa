#!/usr/bin/env bash
# Runs a command (a Gradle build) and reruns it, up to 3 tries, only when it failed on a download (HTTP 429 or 5xx
# from Maven Central or the Gradle plugin portal, "Could not resolve/GET"); a test or compile failure fails at once.
#   retry-net.sh ./gradlew build
set -uo pipefail
TRIES=3
log=$(mktemp)
trap 'rm -f "$log"' EXIT
for try in $(seq 1 "$TRIES"); do
  "$@" 2>&1 | tee "$log"
  rc=${PIPESTATUS[0]}
  [ "$rc" = 0 ] && exit 0
  grep -Eq '(status code|Received status code|HTTP) (429|5[0-9][0-9])|Could not (resolve|GET|HEAD) |Read timed out|Connection reset' "$log" || exit "$rc"
  [ "$try" = "$TRIES" ] && exit "$rc"
  echo "::warning::download failure (try $try of $TRIES); retrying in $((try * 30)) s"
  sleep $((try * 30))
done
