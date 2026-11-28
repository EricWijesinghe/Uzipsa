# Installer end-to-end test with the Java image (DoD 12.5)

00-plan.md §12 item 5: `deploy/e2e-install.sh` passes with the Java image. Run 2026-11-29 with the Java API image of
`port` 034a631b plus the startup fix of a87b4edf, and the `deploy/`, `scripts/` and web image of Uzipsa master 4ba2813f.
The image does not have fc0e2821, 0441c0c6 and a3ea180b, which landed on `port` while this job ran.

## Result

**Pass on amd64**, all twelve steps and 108 checks (`✔ install end-to-end test passed`). The steps were: first install,
HTTPS, owner and setup wizard, backup and restore, re-run as upgrade, a job run by the root agent, a broken release that
rolls back by itself, a good release, heartbeat and app links, `scripts/smoke.py` against the stack, domain move, and
uninstall. The pass needed two fixes in master's `deploy/install.sh`, described below. Both bugs are in the shell
installer, not in the server.

arm64 was not run: this host has no arm64 machine or emulator set up for it.

## Two bugs in `deploy/install.sh` (Uzipsa master), fixes for master

1. **`dahae heartbeat` does not wait for the API it restarts.** `cmd_heartbeat` runs `dc up -d api` and returns at
   once. `cmd_applinks` does the same and then calls `wait_healthy`. The e2e check right after it ("wizard shows heartbeat
   on") signs in to the console while the new API container is still starting. That fails with any server that takes
   more than a moment to start, and Java takes about 3 s. A real owner who runs `dahae heartbeat` gets about 3 s of
   downtime on Java (under a second on Rust) with no wait. Fix, the line `cmd_applinks` already has:

   ```sh
     env_set HEARTBEAT_URL "$url"
     dc up -d api >/dev/null
   + wait_healthy || die "설정 후 앱이 응답하지 않아요. 'dahae logs' 를 확인하세요."
   ```

2. **`dahae domain` can never move a domain: the API cannot read the pending-domain file.** `main()` sets `umask 077`
   (backups are root-only), so `cmd_domain` writes `jobs/out/domain-pending` (and `domain-rolled-back`) as root with mode
   0600. The API container runs as uid 10001, the same in the Rust and the Java image. It cannot read the file, so
   `/internal/tls-ask` refuses the new host, Caddy gets no certificate, and the HTTPS pre-check gives up after 300 s:
   `✘ dahae2.test 이 https 로 응답하지 않아서 바꾸지 않았어요`. Rust reads the file with
   `read_to_string(..).unwrap_or_default()`, so it refuses the same way. Seen live: the file was `-rw------- root`
   and `cat` inside the API container answered `Permission denied`. The same check passes once the file is readable.
   Fix:

   ```sh
   - mkdir -p jobs/out && printf '%s\n' "$new" > jobs/out/domain-pending || die "…"
   + mkdir -p jobs/out && (umask 022; printf '%s\n' "$new" > jobs/out/domain-pending) || die "…"
   …
   - printf '%s\n' "$new" > jobs/out/domain-rolled-back || warn "…"
   + (umask 022; printf '%s\n' "$new" > jobs/out/domain-rolled-back) || warn "…"
   ```

Two more observations about master, not changed:

- Offline-tar mode (`E2E_IMAGES_TAR`, used by `scripts/e2e/wsl-e2e.sh`) stops at the image load. `e2e-install.sh` names
  the images `ghcr.io/ericwijesinghe/malkkeum-*`, while `install.sh` loads `ghcr.io/ericwijesinghe/uzipsa/malkkeum-*`
  (`IMAGE_REPO_DEFAULT`). Registry mode, which `.github/workflows/e2e.yml` uses, is not affected. This run used
  registry mode.

## How it was run

WSL Ubuntu-24.04 does not start on this host (`Wsl/Service/CreateInstance/E_UNEXPECTED`), so the "VPS" was a privileged
Ubuntu 24.04 container on Docker Desktop. It ran systemd as PID 1 and its own Docker engine, with `/var/lib/docker` and
`/var/lib/containerd` on volumes. The setup followed `.github/workflows/e2e.yml`:

1. Docker installed with `get.docker.com` and a `registry:2` on `localhost:5000`. The API image (this tree,
   `APP_VERSION=e2e`) and the web image were pushed as `localhost:5000/malkkeum-{api,web}:e2e`.
2. `E2E_LOG_DIR=/root/logs E2E_DOMAIN=dahae.test bash deploy/e2e-install.sh` as root. `install.sh` installed ufw,
   fail2ban, the agent units and the stack itself.

Two adjustments to the run that do not change what is tested:

- Web image: `deploy/web.Dockerfile` with its Flutter stage replaced by the same two `flutter build web --release --wasm
  --no-web-resources-cdn` outputs (Flutter 3.47.9, the same `app/` tree and `flutter_bootstrap.js`), built on the host,
  plus the same mirrored fallback fonts. The in-image Flutter build had taken Docker Desktop down when it ran next to
  the soak. The Caddy stages and the Caddyfile are master's.
- The cleanup step `drop_hosts_line` runs `sed -i` on `/etc/hosts`, which is a bind mount inside a container and cannot
  be renamed. It was rewritten to `grep -v … | tee /etc/hosts`. Only the exit code changes: the step removes the line
  either way.

The driver script, the systemd image and the logs are in the job's scratch folder, outside the repository. The runs
were: one in offline-tar mode (stopped at the image load), registry run 1 (failed at the heartbeat check, which led to
fix 1), runs 2 and 3 (failed at the domain move; run 3 logged `tls-ask` every 8 s and showed fix 2), and run 4 (pass).
