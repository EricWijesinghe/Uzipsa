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

# 7. the api image is built from the server deploy/api-impl names, under the same name, labels and signer (Step 5)
IMPL_OUT=$(bash scripts/ci/api-impl.sh) || fail "deploy/api-impl does not say java or rust"
case "$IMPL_OUT" in
  *impl=java*) printf '%s' "$IMPL_OUT" | grep -qx 'file=backend-java/docker/Dockerfile' || fail "api-impl java does not build backend-java/docker/Dockerfile" ;;
  *impl=rust*) printf '%s' "$IMPL_OUT" | grep -qx 'file=backend/Dockerfile' || fail "api-impl rust does not build backend/Dockerfile" ;;
esac
printf 'kotlin\n' > "${TMPDIR:-/tmp}/api-impl.$$"
bash scripts/ci/api-impl.sh "${TMPDIR:-/tmp}/api-impl.$$" >/dev/null 2>&1 && fail "api-impl.sh accepts a value other than java or rust"
rm -f "${TMPDIR:-/tmp}/api-impl.$$"
grep -qF '{ name: malkkeum-api }' "$REL" || fail "release.yml api matrix entry is not the malkkeum-api name"
grep -qF 'bash scripts/ci/api-impl.sh >> "$GITHUB_OUTPUT"' "$REL" || fail "release.yml does not read deploy/api-impl"
grep -qF 'context: ${{ steps.src.outputs.context }}' "$REL" || fail "release.yml image build does not take its context from the api-impl step"
grep -qF 'file: ${{ steps.src.outputs.file }}' "$REL" || fail "release.yml image build does not take its Dockerfile from the api-impl step"
grep -qF 'file: backend/Dockerfile' "$REL" && fail "release.yml hard-codes the Rust Dockerfile instead of deploy/api-impl"
grep -qF 'platforms: linux/amd64,linux/arm64' "$REL" || fail "release.yml images are not multi-arch"
grep -qF 'APP_VERSION=${{ steps.meta.outputs.version }}' "$REL" || fail "release.yml does not pass the tag as APP_VERSION"
grep -qF 'needs: [test, e2e, java]' "$REL" || fail "release.yml images do not wait for the Java tests (java-expo.yml)"
for df in backend/Dockerfile backend-java/docker/Dockerfile; do
  grep -qF 'org.opencontainers.image.version=$APP_VERSION' "$df" || fail "$df does not label the image version from APP_VERSION"
done
E2E=.github/workflows/e2e.yml
grep -qF 'bash scripts/ci/api-impl.sh >> "$GITHUB_OUTPUT"' "$E2E" || fail "e2e.yml does not build the api-impl server"
grep -qF "E2E_CROSS: \"\${{ steps.impl.outputs.impl == 'java' && '1' || '' }}\"" "$E2E" || fail "e2e.yml does not run the Java <-> Rust 2.0.0 steps"
grep -qF 'dahae rollback' deploy/e2e-install.sh || fail "e2e-install.sh does not roll back Java -> Rust"

if [ "$FAILS" -gt 0 ]; then echo "update-path-check: $FAILS failure(s)"; exit 1; fi
echo "update-path-check: ok"
