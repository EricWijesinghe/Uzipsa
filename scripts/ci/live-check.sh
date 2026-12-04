#!/usr/bin/env bash
# Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
# SPDX-License-Identifier: LicenseRef-Proprietary
#
# Checks the live public site from outside, without logging in (run by .github/workflows/live-check.yml).
#   bash scripts/ci/live-check.sh [https://uzipsa.co.kr]
# Read-only GETs of public pages. Prints one line per check; exits 1 if any check fails.
set -uo pipefail

BASE="${1:-https://uzipsa.co.kr}"
BASE="${BASE%/}"
CERT_MIN_DAYS="${CERT_MIN_DAYS:-14}"
MIN_SITEMAP_PAGES=10
# Toss-era promises the consultation-first site must never show again (website/tests/site.test.mjs keeps the source clean).
FORBIDDEN=('결제 후 추가 금액이 발생하지 않습니다' '1분 만에 예약')

TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT
FAILED=0
BODY="$TMP/body"

# Site text is cut to one line before it is printed, so a page cannot start a workflow command of its own.
pass() { echo "ok   $1"; }
fail() { echo "FAIL $1"; [ -n "${GITHUB_ACTIONS:-}" ] && echo "::error title=live site::$1"; FAILED=1; }

# get PATH: writes the body to $BODY, prints the HTTP status (000 when the request failed).
get() {
  curl -sS -o "$BODY" -w '%{http_code}' --connect-timeout 5 --max-time 10 --retry 1 --retry-delay 3 --retry-all-errors \
    -A 'uzipsa-live-check/1.0' "$BASE$1" 2>"$TMP/err" || true
}

# expect_200 PATH: fetches PATH and returns 0 when it answered 200.
expect_200() {
  local code err
  code=$(get "$1")
  if [ "$code" = 200 ]; then return 0; fi
  err=$(head -c 200 "$TMP/err" | tr -d '[:cntrl:]')
  fail "$1 answered $code${err:+ ($err)}"
  return 1
}

if expect_200 /health; then
  version=$(grep -o '"version" *: *"[^"]*"' "$BODY" | sed 's/.*"\([^"]*\)"$/\1/')
  if grep -Eq '"ok" *: *true' "$BODY" && [ -n "$version" ]; then pass "/health ok, version $version"
  else fail "/health has no \"ok\":true and version: $(head -c 200 "$BODY" | tr -d '[:cntrl:]')"; fi
fi

if expect_200 /; then
  if grep -q 'id="services-grid"' "$BODY" && grep -q 'class="price"' "$BODY"; then pass "/ shows the price grid"
  else fail "/ has no price grid (services-grid with price lines)"; fi
  for bad in "${FORBIDDEN[@]}"; do
    if grep -qF "$bad" "$BODY"; then fail "/ shows the forbidden text '$bad'"; fi
  done
fi

expect_200 /app/ && pass "/app/ answers"
expect_200 /en/ && pass "/en/ answers"

if expect_200 /robots.txt; then
  if grep -q '^Sitemap:' "$BODY"; then pass "/robots.txt names the sitemap"; else fail "/robots.txt has no Sitemap line"; fi
fi

if expect_200 /sitemap.xml; then
  pages=$(grep -o '<loc>[^<]*</loc>' "$BODY" | sed 's#</*loc>##g')
  count=$(printf '%s\n' "$pages" | grep -c . || true)
  if [ "$count" -ge "$MIN_SITEMAP_PAGES" ]; then pass "/sitemap.xml lists $count pages"
  else fail "/sitemap.xml lists $count pages (needs $MIN_SITEMAP_PAGES)"; fi
  # The first service page in the sitemap, fetched from this host (the sitemap carries absolute URLs).
  cpath=$(printf '%s\n' "$pages" | sed -n 's#^https\{0,1\}://[^/]*\(/c/[^ ]*\)$#\1#p' | head -n 1)
  if [ -z "$cpath" ]; then fail "/sitemap.xml lists no /c/ page"
  else expect_200 "$cpath" && pass "$cpath answers"; fi
fi

case "$BASE" in
  https://*)
    host=${BASE#https://}; host=${host%%/*}
    if echo | timeout 20 openssl s_client -connect "$host:443" -servername "$host" 2>/dev/null \
        | openssl x509 -noout -checkend $((CERT_MIN_DAYS * 86400)) >/dev/null 2>&1; then
      pass "TLS certificate valid for more than $CERT_MIN_DAYS days"
    else fail "TLS certificate of $host expires within $CERT_MIN_DAYS days (or could not be read)"; fi ;;
  *) echo "skip TLS check ($BASE is not https)" ;;
esac

exit "$FAILED"
