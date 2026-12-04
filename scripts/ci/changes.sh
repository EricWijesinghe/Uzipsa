#!/usr/bin/env bash
# Which job groups a change needs: the job-level path filters of ci.yml, java-expo.yml and e2e.yml.
#   changes.sh                 in CI: EVENT, REF, BASE_REF, BEFORE from the env; prints group=true|false lines
#   changes.sh --files < list  dry run: the changed paths on stdin, no git (pull request rules)
#   changes.sh --self-test     the cases below
# Everything runs (every group true) on a schedule, workflow_dispatch, any tag (release.yml calls these workflows
# with the tag's push event), a push whose previous commit is unknown, a diff that fails, or a change to this file
# or to one of the three workflows. A pull request diffs against its base branch, a master push against the commit
# before it. A job skipped here still leaves its workflow run green, which is what the release gate reads.
set -euo pipefail

JOB_GROUPS=(backend app java expo android ios install)
declare -A RE
# Rust server tests (ci.yml backend, supply-chain).
RE[backend]='^(backend/|scripts/smoke\.py$|scripts/ci/(backup-drill\.sh|check-notices\.py)$)'
# Flutter apps (ci.yml app-analyze, app-test, goldens).
RE[app]='^(app/|\.github/actions/|scripts/ci/(goldens\.sh|check-notices\.py)$)'
# Java build, database tests and parity: the Java build reads backend/ (migrations, Rust reference), and the
# Expo apps' API contract (the OpenAPI copy and its generated types) is shared with the server.
RE[java]='^(backend-java/|backend/|apps-expo/packages/api/openapi\.json$|apps-expo/packages/api/src/gen/)'
# Expo type check, lint, jest, web bundles; the job also tests website/.
RE[expo]='^(apps-expo/|website/)'
# Android APKs and the console store bundles.
RE[android]='^apps-expo/'
# iOS simulator builds (macOS runner): native code, config (and the files app.config.ts imports), plugins, native
# dependencies (an app's or a shared package's package.json).
RE[ios]='^apps-expo/(package(-lock)?\.json$|packages/[^/]+/package\.json$|apps/[^/]+/(app\.config\.|eas\.json$|package\.json$|privacy-manifest\.|variants\.|modules/|plugins/))|^apps-expo/.*/ios/'
# Install end to end: what goes into the images or the installer (the paths e2e.yml filtered pull requests on).
RE[install]='^(deploy/|backend/(crates/|migrations/|Dockerfile$|\.dockerignore$|Cargo\.lock$|rust-toolchain\.toml$)|backend-java/|apps-expo/|\.dockerignore$|scripts/e2e/|scripts/ci/api-impl\.sh$|scripts/smoke\.py$)'
RE_ALL='^(scripts/ci/(changes|retry-net)\.sh$|\.github/workflows/(ci|java-expo|e2e)\.yml$)'

all() { for g in "${JOB_GROUPS[@]}"; do echo "$g=true"; done; }

# Changed paths (stdin) -> group lines.
classify() {
  local files g
  files=$(cat)
  if grep -Eq "$RE_ALL" <<< "$files"; then all; return; fi
  for g in "${JOB_GROUPS[@]}"; do
    if grep -Eq "${RE[$g]}" <<< "$files"; then echo "$g=true"; else echo "$g=false"; fi
  done
}

from_git() {
  local range
  case "${EVENT:-}:${REF:-}" in
    pull_request:*) range="origin/${BASE_REF:?}...HEAD" ;;
    push:refs/heads/*)
      # A new branch or a force push: no usable previous commit.
      if [ -z "${BEFORE:-}" ] || [ -z "${BEFORE//0/}" ] || ! git cat-file -e "$BEFORE^{commit}" 2>/dev/null; then all; return; fi
      range="$BEFORE..HEAD" ;;
    *) all; return ;;
  esac
  local files
  files=$(git diff --name-only "$range") || { all; return; }
  classify <<< "$files"
}

self_test() {
  local fail=0
  check() { # $1 = paths (newline separated), $2 = expected true groups (space separated)
    local got
    got=$(classify <<< "$1" | sed -n 's/=true$//p' | tr '\n' ' ' | sed 's/ $//')
    if [ "$got" = "$2" ]; then echo "ok   $2"; else echo "FAIL $(tr '\n' ' ' <<< "$1"): got '$got', want '$2'"; fail=1; fi
  }
  check 'docs/OPERATIONS.md
CHANGELOG.md' ''
  check 'website/index.html' 'expo'
  check 'backend-java/api/src/main/java/A.java' 'java install'
  check 'backend/migrations/0100_x.sql' 'backend java install'
  check 'apps-expo/apps/team/app/index.tsx' 'expo android install'
  check 'apps-expo/packages/api/openapi.json' 'java expo android install'
  check 'apps-expo/apps/customer/modules/legacy-session/ios/LegacySessionModule.swift' 'expo android ios install'
  check 'apps-expo/apps/console/app.config.ts' 'expo android ios install'
  check 'apps-expo/package-lock.json' 'expo android ios install'
  check 'deploy/install.sh' 'install'
  check 'apps-expo/packages/ui/package.json' 'expo android ios install'
  check 'apps-expo/apps/team/privacy-manifest.js' 'expo android ios install'
  check 'scripts/ci/check-notices.py' 'backend app'
  check 'scripts/ci/retry-net.sh' 'backend app java expo android ios install'
  check 'app/apps/customer/lib/main.dart' 'app'
  check '.github/workflows/java-expo.yml' 'backend app java expo android ios install'
  check 'scripts/ci/changes.sh' 'backend app java expo android ios install'
  everything() { # $1 = label; the env of from_git comes from the caller
    local n
    n=$(from_git | grep -c '=true$')
    if [ "$n" = "${#JOB_GROUPS[@]}" ]; then echo "ok   $1 runs everything"; else echo "FAIL $1: $n groups"; fail=1; fi
  }
  EVENT=schedule REF=refs/heads/master everything schedule
  EVENT=push REF=refs/tags/v3.10.3 everything tag
  EVENT=workflow_dispatch REF=refs/heads/eco/x everything workflow_dispatch
  EVENT=push REF=refs/heads/master BEFORE=0000000000000000000000000000000000000000 everything "new branch"
  return "$fail"
}

case "${1:-}" in
  --files) classify ;;
  --self-test) self_test ;;
  "") from_git ;;
  *) echo "usage: $0 [--files|--self-test]" >&2; exit 2 ;;
esac
