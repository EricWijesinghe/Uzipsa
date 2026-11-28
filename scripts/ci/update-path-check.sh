#!/usr/bin/env bash
# Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
# SPDX-License-Identifier: LicenseRef-Proprietary

# Static checks for the update chain Dahae 1.6.5 -> Dahae 1.6.6 (edition bridge) -> Uzipsa. No Docker, no network.
# Usage: bash scripts/ci/update-path-check.sh   (run from anywhere; exits 1 on the first group that fails)
# shellcheck disable=SC2016,SC2018,SC2019 # GitHub ${{ }} expressions are matched as literal text; ASCII-only lowercase is enough here
set -uo pipefail
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
cd "$ROOT" || exit 1
FAILS=0
fail() { echo "FAIL: $*"; FAILS=$((FAILS + 1)); }

# 1. editions rows parse with the installer's own rule; dahae is listed but offered to no Uzipsa domain
DAHAE_SELFTEST=1 . deploy/install.sh
set +e
EDITIONS=$(cat deploy/editions)
while IFS= read -r row; do
  case "$row" in ''|'#'*) continue ;; esac
  edition_row_ok "$row" || fail "editions row does not parse: $row"
done < deploy/editions
awk '$1 == "dahae" { for (i = 5; i <= NF; i++) if ($i == "*" || $i ~ /uzipsa|sslip|scratch/) bad = 1 } END { exit bad }' deploy/editions \
  || fail "dahae row must not be offered to Uzipsa domains"
UZ_ROW=$(awk '$1 == "uzipsa"' deploy/editions)
[ -n "$UZ_ROW" ] || fail "editions has no uzipsa row"

# 2. the GHCR path in release.yml is the row's image repo, and the row's signer is this repo (the signature identity)
IMG=$(printf '%s' "$UZ_ROW" | cut -d' ' -f2); SIGNER=$(printf '%s' "$UZ_ROW" | cut -d' ' -f3)
OWNER=$(printf '%s' "$SIGNER" | cut -d/ -f1 | tr 'A-Z' 'a-z')
[ "$IMG" = "ghcr.io/$OWNER/uzipsa" ] || fail "uzipsa row image repo '$IMG' is not ghcr.io/$OWNER/uzipsa"
[ "$SIGNER" = "$(sed -n 's/^SIGNER_REPO_DEFAULT=//p' deploy/install.sh)" ] || fail "uzipsa row signer '$SIGNER' is not SIGNER_REPO_DEFAULT"
REL=.github/workflows/release.yml
grep -qF 'repo="ghcr.io/${GITHUB_REPOSITORY_OWNER,,}/uzipsa"' "$REL" || fail "release.yml tag repo is not the uzipsa path"
grep -qF 'IMAGE_REPO="ghcr.io/${GITHUB_REPOSITORY_OWNER,,}/uzipsa"' "$REL" || fail "release.yml publish IMAGE_REPO is not the uzipsa path"
grep -qF 'ghcr.io/$owner/uzipsa/$name:$ver' "$REL" || fail "release.yml anonymous-pull check is not the uzipsa path"
grep -Eq 'ghcr\.io/\$\{GITHUB_REPOSITORY_OWNER,,\}/\$NAME' "$REL" && fail "release.yml has a GHCR path without /uzipsa"

# 3. compose services, volumes and env references match the Dahae compose the live server runs
shape() { # shape file : services, volumes, and ${VAR} references, one per line
  awk '/^services:/{f=1;next} /^[a-z]/{f=0} f && /^  [a-z0-9_-]+:[ \t]*$/{gsub(/[ :\t]/,""); print "service " $0}' "$1"
  awk '/^volumes:/{f=1;next} /^[a-z]/{f=0} f && /^  [a-z0-9_-]+:/{sub(/:.*/,""); gsub(/ /,""); print "volume " $0}' "$1"
  grep -o '\${[A-Z_][A-Z0-9_]*' "$1" | sort -u | tr -d '${' | sed 's/^/envref /'
}
shape deploy/docker-compose.yml | sort > "${TMPDIR:-/tmp}/up-shape.$$"
grep -v '^#' scripts/ci/update-path-baseline.txt | sort | diff - "${TMPDIR:-/tmp}/up-shape.$$" >/dev/null \
  || fail "deploy/docker-compose.yml services, volumes or env refs differ from scripts/ci/update-path-baseline.txt (Dahae compose)"
rm -f "${TMPDIR:-/tmp}/up-shape.$$"

# 4. the rollback guard (D7) is wired before set_images, and its exit code agrees in install.sh and agent.sh
grep -qF 'v1_rollback_guard "$prev_api"' deploy/install.sh || fail "cmd_rollback does not call v1_rollback_guard"
grep -qF 'v1_rollback_guard "$NEW_API"' deploy/install.sh || fail "cmd_update does not guard an explicit downgrade (v1_rollback_guard NEW_API)"
grep -qF 'v1_rollback_guard "$cur_api"' deploy/install.sh || fail "the automatic revert in cmd_update is not guarded"
RC_I=$(sed -n 's/^RC_V1_ROLLBACK_BLOCKED=\([0-9]*\).*/\1/p' deploy/install.sh)
RC_A=$(sed -n 's/^RC_V1_ROLLBACK_BLOCKED=\([0-9]*\).*/\1/p' deploy/agent.sh)
if [ -z "$RC_I" ] || [ "$RC_I" != "$RC_A" ]; then fail "RC_V1_ROLLBACK_BLOCKED differs or is missing (install '$RC_I', agent '$RC_A')"; fi
grep -qF 'rollback:"$RC_V1_ROLLBACK_BLOCKED"' deploy/agent.sh || fail "agent.sh has no message for the V1 rollback refusal"

# 5. Dahae's own deploy workflow is gone, and nothing in CI or the installer still names it
[ ! -e .github/workflows/deploy-aws.yml ] || fail "deploy-aws.yml must be deleted (the self-update chain replaces it)"
grep -rq 'deploy-aws' .github deploy/install.sh deploy/agent.sh deploy/publish-delivery.sh 2>/dev/null && fail "a CI or installer file still names deploy-aws"

# 6. migrations: the 9000-9999 band and additive-only rules (check-migrations.py)
python3 -I scripts/ci/check-migrations.py >/dev/null 2>&1 || fail "scripts/ci/check-migrations.py failed (band or additive rule)"

if [ "$FAILS" -gt 0 ]; then echo "update-path-check: $FAILS failure(s)"; exit 1; fi
echo "update-path-check: ok"
