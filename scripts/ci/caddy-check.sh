#!/usr/bin/env bash
# Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
# SPDX-License-Identifier: LicenseRef-Proprietary

# deploy/Caddyfile parses with every environment the installer can write (ACME_EMAIL empty or set,
# TLS_MODE empty or internal, WORK_HOST unset or set with each EDGE_SPLIT), with the Caddy binary deploy/web.Dockerfile
# builds (its caddy stage: caddy-ratelimit included). The install e2e only covers the internal-CA case, so a
# public-HTTPS parse error would otherwise first show up on a real server.
# Needs Docker. Usage: bash scripts/ci/caddy-check.sh
set -euo pipefail
cd "$(dirname "$0")/../.."
base=$(sed -n 's/^FROM \(caddy:[^ ]*\)$/\1/p' deploy/web.Dockerfile)
[ -n "$base" ] || { echo "::error::no FROM caddy line in deploy/web.Dockerfile"; exit 1; }
img=caddy-check:edge
ctx=$(mktemp -d); trap 'rm -rf "$ctx"' EXIT # the caddy stage copies nothing from the repository
# The web image's own pairing: the runtime base with the binary its caddy stage builds.
{ DOCKER_BUILDKIT=1 docker build -q --target caddy -t caddy-check:bin -f deploy/web.Dockerfile "$ctx" >/dev/null \
  && printf 'FROM %s\nCOPY --from=caddy-check:bin /usr/bin/caddy /usr/bin/caddy\n' "$base" | docker build -q -t "$img" - >/dev/null; } \
  || { echo "::error::the caddy stage of deploy/web.Dockerfile does not build"; exit 1; }
fail=0
for email in "" owner@example.com; do
  for mode in "" internal; do
   for split in "-" "work.shop.example.com-" "work.shop.example.com-console" "work.shop.example.com-all"; do
    work=${split%-*}; edge=${split##*-}
    wenv=(); [ -z "$work" ] || wenv=(-e "WORK_SITE=$work")
    if ! json=$(docker run --rm -e DOMAIN=shop.example.com -e "ACME_EMAIL=$email" -e "TLS_MODE=$mode" -e "EDGE_SPLIT=$edge" ${wenv[@]+"${wenv[@]}"} \
        -v "$PWD/deploy/Caddyfile:/etc/caddy/Caddyfile:ro" "$img" caddy adapt --config /etc/caddy/Caddyfile 2>/dev/null); then
      echo "::error::deploy/Caddyfile does not parse with ACME_EMAIL='$email' TLS_MODE='$mode' WORK_SITE='$work' EDGE_SPLIT='$edge'"; fail=1; continue
    fi
    internal=0; grep -q '"module":"internal"' <<< "$json" && internal=1
    if [ "$mode" = internal ] && [ "$internal" = 0 ]; then echo "::error::TLS_MODE=internal but no internal issuer"; fail=1; fi
    if [ -z "$mode" ] && [ "$internal" = 1 ]; then echo "::error::TLS_MODE empty but the internal CA is used"; fail=1; fi
    echo "ok: ACME_EMAIL='$email' TLS_MODE='$mode' WORK_SITE='$work' EDGE_SPLIT='$edge'"
   done
  done
done

# Behaviour, not only parsing: requests carrying the secrets must reach the access log redacted, and /ready must be
# 404 from outside. TLS_MODE=internal because CI has no public DNS; the parse loop above covers the public case.
ticket=SECRETTICKET123 token=SECRETTOKEN456 sig=SECRETSIG789 progress=0123456789abcdef0123456789abcdef
phone=01099998888 name=ZZNAMEQUERY
stepup=SECRETSTEPUP314159 bearer=SECRETBEARER271 cookie=SECRETCOOKIE161 referer=ZZREFERERPAGE
# shellcheck disable=SC2016 # expanded by the shell inside the container
probe='mkdir -p /var/log/caddy
caddy run --config /etc/caddy/Caddyfile --adapter caddyfile >/tmp/caddy.log 2>&1 &
st() { wget -S -O /dev/null --no-check-certificate "https://shop.example.com$1" 2>&1 | sed -n "s/^ *HTTP\/[0-9.]* \([0-9]*\).*/\1/p" | head -1; }
i=0; while [ -z "$(st /health)" ] && [ "$i" -lt 30 ]; do sleep 1; i=$((i + 1)); done
st "/v1/ws?ticket=$TICKET" >/dev/null
st "/v1/files?token=$TOKEN&sig=$SIG" >/dev/null
st "/ops-progress/$PROGRESS" >/dev/null
st "/v1/admin/privacy/customers?phone=$PHONE" >/dev/null
st "/v1/admin/customers?q=$NAME" >/dev/null
wget -q -O /dev/null --no-check-certificate --header "X-Step-Up: $STEPUP" --header "Authorization: Bearer $BEARER" \
  --header "Cookie: s=$COOKIE" --header "Referer: https://shop.example.com/admin/$REFERER" "https://shop.example.com/v1/admin/setup" 2>/dev/null
echo "READY=$(st /ready)"
hst() { wget -S -O /dev/null "http://shop.example.com$1" 2>&1 | sed -n "s/^ *HTTP\/[0-9.]* \([0-9]*\).*/\1/p" | head -1; }
echo "RING=$(hst "/v1/webhooks/centrex/ring.html?t=$TOKEN")"
# busybox wget follows the redirect and fails on the internal CA; the first status is the redirect.
echo "PLAIN=$(hst /v1/admin/setup)"
echo "DEVOUT=$(wget -S -O /dev/null --no-check-certificate https://dev.shop.example.com/v1/admin/setup 2>&1 | sed -n "s/^ *HTTP\/[0-9.]* \([0-9]*\).*/\1/p" | head -1)"
cat /var/log/caddy/access.log'
# The developer host here admits only 192.0.2.1, so this loopback client is outside: every path is 404.
if ! out=$(docker run --rm --add-host shop.example.com:127.0.0.1 --add-host dev.shop.example.com:127.0.0.1 \
    -e DOMAIN=shop.example.com -e ACME_EMAIL=owner@example.com -e TLS_MODE=internal \
    -e DEV_SITE=dev.shop.example.com -e DEV_ONLY=on -e DEV_ALLOW=192.0.2.1/32 \
    -e "TICKET=$ticket" -e "TOKEN=$token" -e "SIG=$sig" -e "PROGRESS=$progress" -e "PHONE=$phone" -e "NAME=$name" \
    -e "STEPUP=$stepup" -e "BEARER=$bearer" -e "COOKIE=$cookie" -e "REFERER=$referer" \
    -v "$PWD/deploy/Caddyfile:/etc/caddy/Caddyfile:ro" "$img" sh -c "$probe"); then
  echo "::error::edge redaction check could not run Caddy"; exit 1
fi
for s in "$ticket" "$token" "$sig" "$progress" "$phone" "$name" "$stepup" "$bearer" "$cookie" "$referer"; do
  if grep -qF "$s" <<< "$out"; then echo "::error::edge access log keeps secret $s"; fail=1; fi
done
for r in '/v1/ws?REDACTED' '/v1/files?REDACTED' '/ops-progress/REDACTED' '/v1/admin/customers?REDACTED'; do
  grep -qF "$r" <<< "$out" || { echo "::error::edge access log lacks $r"; fail=1; }
done
# The header probe must have reached Caddy, or the secret-absence loop above passed without exercising its headers.
grep -qF '/v1/admin/setup' <<< "$out" || { echo "::error::header probe request missing from the access log"; fail=1; }
grep -qxF 'READY=404' <<< "$out" || { echo "::error::/ready is not 404 at the edge"; fail=1; }
# The Centrex ring path reaches the API over plain HTTP (502 here: no API behind it); anything else goes to HTTPS.
grep -qxF 'RING=502' <<< "$out" || { echo "::error::the Centrex ring callback does not reach the API over HTTP"; fail=1; }
grep -qxF 'PLAIN=308' <<< "$out" || { echo "::error::plain HTTP is not redirected to HTTPS"; fail=1; }
grep -qxF 'DEVOUT=404' <<< "$out" || { echo "::error::the developer host answers a client outside DEV_ALLOW"; fail=1; }
[ "$fail" = 0 ] && echo "ok: edge access log redacts secrets, /ready is 404, plain HTTP serves only the Centrex ring, the developer host refuses outside clients"

# Host split (EDGE_SPLIT=all): the public host sends the console to WORK_HOST and 404s the staff and partner API, the
# work host serves them (502 here: no API behind it), and the edge limit answers 429 after 30 sign-ins a minute.
# shellcheck disable=SC2016 # expanded by the shell inside the container
split_probe='mkdir -p /var/log/caddy
caddy run --config /etc/caddy/Caddyfile --adapter caddyfile >/tmp/caddy.log 2>&1 &
st() { wget -S -O /dev/null --no-check-certificate "$@" 2>&1 | sed -n "s/^ *HTTP\/[0-9.]* \([0-9]*\).*/\1/p" | head -1; }
i=0; while [ -z "$(st https://shop.example.com/health)" ] && [ "$i" -lt 30 ]; do sleep 1; i=$((i + 1)); done
echo "CONSOLE=$(st https://shop.example.com/admin/)"
echo "ADMIN=$(st https://shop.example.com/v1/admin/setup)"
echo "STAFF=$(st --post-data=x https://shop.example.com/v1/auth/staff/login)"
echo "PARTNER=$(st https://shop.example.com/v1/partner/jobs)"
echo "WORK=$(st https://work.shop.example.com/v1/admin/setup)"
n=0; while [ "$n" -lt 31 ]; do last=$(st --post-data=x https://work.shop.example.com/v1/auth/staff/login); n=$((n + 1)); done
echo "LIMIT=$last"
echo "DEVIN=$(st https://dev.shop.example.com/v1/admin/setup)"
echo "DEVPUB=$(st https://work.shop.example.com/dev/)"
echo "DEVMAIN=$(st https://shop.example.com/dev/)"
echo "LEGACY=$(st https://work.shop.example.com/admin-legacy/)"'
# The developer host admits loopback here: its API paths reach the (missing) API. /dev/ on the work host and the former
# console first ask the API (forward_auth, until the developer host's self-test), so with no API each is an error,
# never a served file. /dev/ on the main host asks the API too before it goes to the work host like the console
# (forward_auth runs before redir since M7.5, so an old company domain's 301 wins on the former-domain site).
if ! out=$(docker run --rm --add-host shop.example.com:127.0.0.1 --add-host work.shop.example.com:127.0.0.1 \
    --add-host dev.shop.example.com:127.0.0.1 \
    -e DOMAIN=shop.example.com -e ACME_EMAIL=owner@example.com -e TLS_MODE=internal \
    -e WORK_SITE=work.shop.example.com -e EDGE_SPLIT=all -e DEV_SITE=dev.shop.example.com -e DEV_ONLY=on -e DEV_ALLOW=127.0.0.0/8 \
    -v "$PWD/deploy/Caddyfile:/etc/caddy/Caddyfile:ro" "$img" sh -c "$split_probe"); then
  echo "::error::host split check could not run Caddy"; exit 1
fi
for want in CONSOLE=302 ADMIN=404 STAFF=404 PARTNER=404 WORK=502 LIMIT=429 DEVIN=502; do
  grep -qxF "$want" <<< "$out" || { echo "::error::host split: expected $want, got: $(tr '\n' ' ' <<< "$out")"; fail=1; }
done
grep -Eqx 'LEGACY=50[23]' <<< "$out" || { echo "::error::/admin-legacy/ is served without asking the API: $(tr '\n' ' ' <<< "$out")"; fail=1; }
grep -Eqx 'DEVMAIN=50[23]' <<< "$out" || { echo "::error::/dev/ on the main host is redirected without asking the API: $(tr '\n' ' ' <<< "$out")"; fail=1; }
grep -Eqx 'DEVPUB=50[23]' <<< "$out" || { echo "::error::/dev/ off the developer host is served without asking the API: $(tr '\n' ' ' <<< "$out")"; fail=1; }
[ "$fail" = 0 ] && echo "ok: host split closes the public host and rate-limits sign-in; the developer host and the former console's switch hold"

# Customer web switch (feature.customer_web_expo): a stand-in API on api:8080 answers X-Customer-Web flutter, or expo once
# /tmp/pick/expo exists, a bare 404 (an API without the question) once /tmp/pick/none does. /app/ must serve the Flutter
# build until then, whatever header the client sends, the Expo export after (a gone hashed file a 404, not the shell), the
# Flutter build again when the API cannot answer, and the internal check site (port 2023) the Expo export always.
# shellcheck disable=SC2016 # expanded by the shell inside the container
app_probe='mkdir -p /var/log/caddy /srv/app /srv/app-expo/_expo /tmp/pick
echo FLUTTER-SHELL > /srv/app/index.html
echo "<script src=\"/app/_expo/entry.js\"></script>EXPO-SHELL" > /srv/app-expo/index.html
echo "{\"app\":\"customer\"}" > /srv/app-expo/health.json
cat > /tmp/api.caddy <<EOF
{
	admin off
}
:8080 {
	@none file {
		root /tmp/pick
		try_files none
	}
	handle @none {
		respond 404
	}
	@expo file {
		root /tmp/pick
		try_files expo
	}
	handle @expo {
		header X-Customer-Web expo
		respond 204
	}
	handle {
		header X-Customer-Web flutter
		respond 204
	}
}
EOF
caddy run --config /tmp/api.caddy --adapter caddyfile >/tmp/api.log 2>&1 &
caddy run --config /etc/caddy/Caddyfile --adapter caddyfile >/tmp/caddy.log 2>&1 &
get() { wget -q -O - --no-check-certificate "$@" 2>/dev/null; }
st() { wget -S -O /dev/null --no-check-certificate "$@" 2>&1 | sed -n "s/^ *HTTP\/[0-9.]* \([0-9]*\).*/\1/p" | head -1; }
i=0; while ! get https://shop.example.com/app/ >/dev/null && [ "$i" -lt 30 ]; do sleep 1; i=$((i + 1)); done
echo "OFF=$(get https://shop.example.com/app/booking/1 | grep -o "[A-Z]*-SHELL")"
echo "SPOOF=$(get --header "X-Customer-Web: expo" https://shop.example.com/app/ | grep -o "[A-Z]*-SHELL")"
echo "CHECK=$(get http://127.0.0.1:2023/app/health.json)"
touch /tmp/pick/expo
echo "ON=$(get https://shop.example.com/app/booking/1 | grep -o "[A-Z]*-SHELL")"
echo "HEALTH=$(get https://shop.example.com/app/health.json)"
echo "GONE=$(st https://shop.example.com/app/_expo/old.js)"
touch /tmp/pick/none
echo "NOAPI=$(get https://shop.example.com/app/booking/1 | grep -o "[A-Z]*-SHELL")"'
if ! out=$(docker run --rm --add-host shop.example.com:127.0.0.1 --add-host api:127.0.0.1 \
    -e DOMAIN=shop.example.com -e ACME_EMAIL=owner@example.com -e TLS_MODE=internal \
    -v "$PWD/deploy/Caddyfile:/etc/caddy/Caddyfile:ro" "$img" sh -c "$app_probe"); then
  echo "::error::customer web check could not run Caddy"; exit 1
fi
for want in OFF=FLUTTER-SHELL SPOOF=FLUTTER-SHELL 'CHECK={"app":"customer"}' ON=EXPO-SHELL 'HEALTH={"app":"customer"}' GONE=404 NOAPI=FLUTTER-SHELL; do
  grep -qxF "$want" <<< "$out" || { echo "::error::customer web switch: expected $want, got: $(tr '\n' ' ' <<< "$out")"; fail=1; }
done
[ "$fail" = 0 ] && echo "ok: /app/ serves the Flutter build until the API says expo, then the Expo export, and Flutter again without an answer; the check site serves the export"
exit "$fail"
