#!/usr/bin/env bash
# Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
# SPDX-License-Identifier: LicenseRef-Proprietary

# Which server the api image (malkkeum-api) is built from. deploy/api-impl holds one line: java or rust.
# Prints impl=, context= and file= as GitHub step outputs for docker/build-push-action (release.yml, e2e.yml).
# Usage: bash scripts/ci/api-impl.sh [file]   (default deploy/api-impl; exits 1 on any other value)
set -euo pipefail
f=${1:-$(dirname "$0")/../../deploy/api-impl}
impl=$(tr -d '[:space:]' < "$f")
case "$impl" in
  java) printf 'impl=java\ncontext=.\nfile=backend-java/docker/Dockerfile\n' ;; # context = repo root, Dockerfile.dockerignore trims it
  rust) printf 'impl=rust\ncontext=backend\nfile=backend/Dockerfile\n' ;;
  *) echo "::error::deploy/api-impl must say java or rust, not '$impl'" >&2; exit 1 ;;
esac
