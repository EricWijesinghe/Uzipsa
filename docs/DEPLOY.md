# Delivery runbook (developer)

The source repo (github.com/EricWijesinghe/Dahae) is public but proprietary: reading it grants no right to use it (LICENSE §1.4, §3.1); a client uses it under a signed licence agreement. Servers install from the **public delivery repo** (installer + Korean guides),
public server images, and store apps that the developer builds with GitHub Actions and uploads to the client's own
store accounts (guide 11).

| Piece | Built by | Client receives |
|---|---|---|
| API image, web image (website, customer web at `/app/`, Expo console at `/admin/`, former Flutter console at `/admin-legacy/`) | `release.yml` → GHCR | `docker pull` via install.sh |
| install.sh + `SHA256SUMS` + `guide/` + `store/` | `release.yml` → `DIST_REPO` (branches `main` = stable, `beta`; annotated tag `v<VER>` on the release's channel commit) | one `curl … \| sudo bash` line |
| Customer app (the partner app is retired in Uzipsa) | GitHub Actions `store-apps` in the public repository ([guide 11](guide/11-앱-직접-빌드.md)) | TestFlight / Play internal test, then stores |

**Console (이전 콘솔).** From the release after 3.0.0 the web image serves the Expo console (`apps-expo/apps/console`,
built in `deploy/web.Dockerfile` with `npm ci` and `npm run build:console`) at `/admin/`, under its own strict CSP.
The Flutter console is still in the image at `/admin-legacy/`: open it there for a screen the Expo console does not
have yet. Both keep the sign-in in the same browser storage (flutter_secure_storage web format), so a signed-in owner
stays signed in across the switch, in either console, and after a rollback to an image with the Flutter console at
`/admin/`. To remove the fallback later, drop the Flutter console build and the `/srv/console-legacy` copy from
`deploy/web.Dockerfile` and the `/admin-legacy` route and CSP paths from `deploy/Caddyfile` together
(`scripts/ci/check-native.py` and `deploy/e2e-install.sh` check them). Until then the developer closes it from the
developer console on the developer host (`feature.legacy_admin_off`, off by default; Caddy asks the API before every
file, docs/OPERATIONS.md "개발자 주소와 이전 콘솔 끄기"). The developer console itself is served at `/dev/`: on the main and
work hosts while no `DEV_HOST` is set (`dahae devhost`); with one, on the developer host to the addresses in `DEV_ALLOW`,
and on the main and work hosts too until the developer has closed the former console there (the self-test), after which
the API also takes developer calls only through the developer host (`guard.developer()`).

The customer web app at `/app/` is the Flutter build (`/srv/app`) by default. The same image also carries the Expo
customer web export (`apps-expo/apps/customer`, `expo export -p web` with base `/app`, in `/srv/app-expo`); Caddy asks the
API before every file under `/app/` (`/internal/customer-web`, always 204 with `X-Customer-Web: expo` or `flutter`,
copied over any copy the client sent; an API that cannot answer the question, such as an older or Rust image, gets the
Flutter build) and serves the Expo export only for `expo`, i.e. once the developer turned on
`feature.customer_web_expo` (off by default, so an update never changes `/app/`). The switch goes on only after the
developer's check (`POST /v1/admin/customer-web/check`) passed within the last 24 hours: the API reads the export's shell
(scripts under `/app/_expo/`) and health page (`/app/health.json`) from the web container's check site, plain HTTP on
port 2023 inside the compose network (never published). Payments work the same in both builds: the web app sends the
customer to the hosted Toss page (`/pay/`), which loads Toss's browser SDK with the client key only; the payment is
confirmed by the server with the secret key. Turning the switch off brings the Flutter build back with the next request
(docs/OPERATIONS.md "새 고객 웹앱").

## 0. Release gate

A `v<VER>` tag runs `release.yml`, which first calls `ci.yml` (lint, tests, analyzers, goldens,
migrations, native and supply-chain checks), `java-expo.yml` and `e2e.yml` on the tagged commit, every job of each. `e2e.yml` builds and
scans both server images on a GitHub-hosted VM and runs the real `deploy/install.sh` against them as
root (`deploy/e2e-install.sh`: install, backup and restore, re-run upgrade, broken release → automatic
rollback, update, uninstall). Images are pushed and signed, and the installer is published, only after
all pass (`images: needs: [test, e2e, java]`). All three also run on every push to `master`, every pull
request and nightly at 03:00 KST; on a pull request or a master push only the jobs the change can affect
run (`scripts/ci/changes.sh`, [OPERATIONS.md](OPERATIONS.md) §4 CI).

## 1. One-time setup (developer)

1. Source repo `EricWijesinghe/Dahae` is public (proprietary licence) and already exists; push `master` only.
2. Public delivery repo: `gh repo create Dahae-install --public --add-readme`; make sure it has a
   `main` branch (the default branch of the new repo).
3. Deploy key: `ssh-keygen -t ed25519 -N '' -f malkkeum-dist` → add `malkkeum-dist.pub` to
   `Dahae-install` under *Settings → Deploy keys* with **Allow write access** ticked.
   In the private repo: secret `DIST_DEPLOY_KEY` = contents of `malkkeum-dist` (then delete the local
   files). Variable `DIST_REPO=<owner>/Dahae-install`.
4. Release: `git tag v1.0.0 && git push --tags`.
5. **GHCR packages Public (developer, one time; never the owner).** A package pushed under a user
   account starts private, and the installer pulls without logging in. Until both packages are
   public every install stops at "새 버전을 내려받지 못했어요". After the first release, for each of
   `malkkeum-api` and `malkkeum-web`: GitHub → your profile → **Packages** → the package →
   **Package settings** → Danger Zone → **Change visibility → Public** → type the package name.
   Visibility sticks for later tags, so this is not repeated per release.
   The packages link to the public delivery repo through the OCI source label.
   Images contain compiled binaries and minified web assets only.
6. Check from a logged-out machine (`docker logout ghcr.io` first):
   `docker pull ghcr.io/<owner>/malkkeum-api:stable` and `…/malkkeum-web:stable`.
7. **Release environments (before the first tag; GitHub makes a missing environment with no
   rules, so a release would run unprotected).** Settings → Environments, create each one with
   *Required reviewers* (the owner; *Prevent self-review* off), *Allow administrators to bypass* off and
   *Deployment branches and tags* → *Selected* → tag `v*`:
   - `release-cosign`: the image push and signing job. No secrets. Also a 60-minute *Wait timer*: this job
     moves `:stable` before delivery, so its gate is what holds back what servers pull.
   - `release-delivery`: the publish job. Move `DIST_DEPLOY_KEY` and `DAHAE_MANIFEST_KEY` here (remove the
     repo-level copies). Keep `DIST_REPO` as a repository variable.
   Check: a `v*` tag run waits for approval at the store job. The store builds run in environment `store` (§3). The servers update themselves from the signed release; there is no deploy job (guide 10 C-1).

Send the client the delivery repo link. Guides 00 (one page) and 01 contain the exact install line
(`https://raw.githubusercontent.com/<owner>/Dahae-install/main/install.sh`, the stable channel's
latest). In the delivery repo the copies on the release's own branch carry the pinned line instead,
`…/Dahae-install/v<VER>/install.sh`: `publish-delivery.sh` commits `install.sh` + `SHA256SUMS` and
pushes an annotated tag `v<VER>` with the same deploy key (no token). Tags are never moved: a re-run on
the same commit is a no-op, anything else fails the job. Branches keep moving as the channels.

### Image signatures

`release.yml` signs both images by digest with cosign keyless signing (GitHub OIDC, `id-token: write`),
and `pull-check` verifies them anonymously with the installer's own code before anything is delivered.
The installer downloads a pinned cosign (`COSIGN_VERSION`, SHA-256 per CPU type in `install.sh`) to
`/opt/malkkeum/bin/cosign`. Every install and `dahae update` verifies `<repo>/malkkeum-*:<tag>` against
`--certificate-identity-regexp ^https://github.com/<SIGNER_REPO>/.github/workflows/release.yml@refs/tags/v`
and `--certificate-oidc-issuer https://token.actions.githubusercontent.com`, then pulls and runs the
verified digest. No valid signature = no switch, with a Korean error; the running version stays.
`SIGNER_REPO` defaults to this repo (`publish-delivery.sh` writes `$GITHUB_REPOSITORY` into
`SIGNER_REPO_DEFAULT`, like `IMAGE_REPO_DEFAULT`); `MALKKEUM_SIGNER` overrides it. Images loaded from a
tar (`MALKKEUM_IMAGES_TAR`, `dahae load`) are not signature-checked (the installer says so).
`MALKKEUM_SKIP_SIGNATURE=1` turns the check off for unsigned test registries only (e2e); re-running
the installer without it turns it back on. The signing certificate in the public transparency log
(Rekor) names this repo, the workflow and the commit: the private repo's name is not secret.
Servers installed before this change keep their old `dahae` until the installer is run once more.

### Database roles

Postgres keeps `app` as the superuser (backups, admin). The API connects as `dahae_api`: it owns the
`cleaning` database and every object in it, and has no SUPERUSER / CREATEDB / CREATEROLE, so a
compromised API or a tampered backup cannot `COPY … PROGRAM`. `dahae` creates the role and moves
ownership before every install, update and restore (idempotent; an older install is converted on its
first re-run, with `API_DB_PASSWORD` added to `.env`). `pgcrypto` and `pg_trgm` are created by the
superuser first. Restores run as `dahae_api` in a throwaway postgres container without volumes;
owner and extension lines of older dumps are dropped on the way in.

The owner never edits a file on the server. Everything after the install line is either the console
wizard or a `dahae` command (`guide/07-운영-명령어.md`); `/opt/malkkeum/.env` is only copied somewhere
safe. Brand: the user-visible name here is 우리집사 / Uzipsa (the Korean edition of the Dahae platform); the CLI is `dahae` (`malkkeum` stays as a
symlink). Internal ids keep the old name: `/opt/malkkeum`, image names, the
`Dahae-install` repo, `MALKKEUM_*` installer variables (`DAHAE_*` is accepted too).

### Server sizing (what the guides tell the owner)

Ubuntu 24.04 (22.04 and Debian 12 also install), x86_64 or arm64. Recommended 2 vCPU / 4 GB RAM,
minimum 2 GB. The installer refuses below about 1 GB, creates a 2 GB `/swapfile` when RAM is under
2 GB and there is no swap, needs 5 GB free disk (2 GB on a re-run), and stops if a non-Docker
process holds port 80 or 443.

### Outside the server (owner checklist, mirrored in guide 01)

1. Domain and an A record for the bare domain pointing at the server IP.
2. Ports 22/80/443 open in the cloud firewall. The installer also installs `ufw`, fail2ban and
   unattended security upgrades. It asks before turning `ufw` on (only 22, 80, 443 allowed;
   `MALKKEUM_FIREWALL=on|off` skips the question). fail2ban bans an address for 1 hour after 5
   failed SSH logins in 10 minutes. If the account you sign in with (the sudo user, or root) already
   has a public key in its `authorized_keys`, the installer offers to turn off SSH password login.
   Docker-published ports bypass `ufw`, so keep the cloud
   firewall rules too.
3. Toss Payments merchant contract (and auto-billing for saved cards); keys go into the console wizard.
4. Solapi account, sender-number registration, Kakao channel and approved AlimTalk templates (guide 06).
5. Kakao / Naver / Google / Apple developer apps for sign-in; Apple Developer and Google Play accounts (guide 03).
6. Firebase project for push; address-search key in the wizard.
7. 사업자등록, 통신판매업 신고, privacy-policy contact.
8. Optional: offsite backup bucket (wizard), uptime check URL (`dahae heartbeat`, §8).

## 2. Releases and channels

| Tag | Images (GHCR) | Delivery branch |
|---|---|---|
| `v1.2.3` | `1.2.3`, `beta`, `stable`, `latest` | `beta` and `main` |
| `v1.3.0-beta.1` | `1.3.0-beta.1`, `beta` | `beta` only |

- `stable` (client default) and `beta` are image tags; `sudo dahae channel beta|stable` switches a server.
- Every installed server keeps its channel tag in `/opt/malkkeum/.env` (`VERSION=stable`). Each
  Monday 04:00 KST it backs up, pulls the tag, checks health, and rolls back to the recorded previous
  image digests if the new one does not answer within 3 minutes. After such an automatic rollback it
  holds that build (`host/rollback-hold`) and tries again only when a newer release ships.
- `dahae update <tag>` (console update-tag, the self-update chain) pins `VERSION` to that tag (`host.json`
  `"pinned":true`). The next auto-update reads the channel's `VERSION` in the delivery repo: at or above
  the pin, the server goes back to its channel; below it, the server keeps the pin and skips that week.
- Every update first checks free disk on the install folder and on `/var/lib/docker`: twice the photo
  volume plus 3 GB, or it stops before the backup with nothing changed.
- `sudo dahae rollback` returns to the images recorded by the last update (a registry digest, or a
  local `keep-…` tag for tar installs). It swaps the program only: migrations are not undone and
  no data is removed. To go back in time as well, `sudo dahae restore <backup>` (guide 07).
- **Migrations stay additive (expand/contract).** A rollback, automatic or manual, runs the previous
  binary against the already-migrated schema. So a release may add tables, columns and indexes, but
  must not drop, rename or tighten anything the previous release still reads or writes. Remove the
  old shape one release later, once no rollback target uses it. `scripts/ci/check-migrations.py` enforces
  this: a new migration with `DROP TABLE/COLUMN/TYPE/FUNCTION/TRIGGER/CONSTRAINT`, `RENAME`,
  `ALTER COLUMN … TYPE` or `ALTER COLUMN … SET NOT NULL` fails CI unless it has a line
  `-- contract: unused since vX.Y.Z` naming a release at or below the last one (the release that stopped
  using it). Objects the same file creates, and a constraint it adds again under the same name, are exempt.
- **Saved cards are a one-way step (migration 0326).** On first start the server seals every saved-card
  billing key (`billing_keys::seal_stored`). The previous binary reads plaintext keys, so after that start
  a rollback breaks saved-card charges and account-deletion key cleanup. Roll forward, or restore the
  pre-update backup. Run one server instance during this update: stop the old container before the new
  one starts, so no old process writes a plaintext key after the seal. The old `payment_methods_billing_key_live`
  index is dropped in the contract migration of the next release.
- **History: Toss Payments only (migration 9001) changes column defaults only.** A rollback to a release from before 9001 offers PortOne again as an option; the rows stay on Toss, and this release never looks up, charges or refunds PortOne rows.
- **History: Toss Payments (migrations 0500-0502) is safe for the schema only.** A release from before Toss looks Toss
  checkouts up at PortOne, marks them expired, and cannot refund Toss payments. Before rolling back, switch off the
  Toss card's "Active: take payments with Toss Payments" (it stops only new Toss payments) and wait until no Toss checkout is pending or awaiting deposit and no Toss refund is queued.
- **Backups, RPO and RTO.** Every server takes a `pg_dump` daily at 03:30 KST and before every
  update, kept 14 days on the server's own disk. The disk copy is sealed in the same AES-256-GCM format
  as the offsite copy (`*.sql.gz.enc`, opened again by `dahae restore`), so no plaintext dump stays on
  the server. Plaintext dumps left by older installs are sealed on the next backup. The one exception:
  if sealing fails, the plaintext copy is kept (never deleted before its `.enc` exists), `dahae backup`
  exits with an error, and update, rollback and restore refuse to run until a backup completes. The optional offsite copy (setup wizard, S3-compatible) is sealed the same way. Without WAL archiving the recovery point objective is **24 hours**
  (up to one day of bookings can be lost). With WAL archiving on (engineer setup below) it drops to
  **about 5 minutes**. Recovery time on a fresh VPS is about **1 hour**: run the
  installer, put the old `.env` back, `sudo dahae restore-offsite <name>`. Without offsite backups a
  lost disk is a total loss: configure them before launch.
- **WAL archiving (engineer path, optional).** Point-in-time recovery to S3-compatible storage with
  pgBackRest, sealed with its own cipher. The owner sees no terminal step: restore is a setup-wizard
  step (in progress). Setup, on the server, in the install folder:
  1. Copy `deploy/wal` to `/opt/malkkeum/wal`. Put these in `.env` (never commit them):
     `WAL_S3_BUCKET`, `WAL_S3_ENDPOINT`, `WAL_S3_KEY`, `WAL_S3_SECRET`, `WAL_CIPHER_PASS` (a long random
     string; without it the archive cannot be read, so keep a copy off the server like `DATA_KEY`).
  2. `bash wal/wal-setup.sh`: builds the pgBackRest database image with archiving still off, then turns
     `WAL_ARCHIVE_MODE` on, creates the stanza, checks archiving and takes the first full base backup. If any
     step fails, archiving is turned back off. Once it succeeds, `dahae write-cron` adds the weekly base backup
     (Sunday 02:15, `wal/base-backup.sh`) to the cron table. The daily `pg_dump` stays as it is.
  - While `WAL_ARCHIVE_MODE=on` every `dahae` command (update, rollback, restore) also loads
    `wal/docker-compose.wal.yml`, so the database keeps the pgBackRest image. Never start the stock
    `postgres:17` image with archiving on: it cannot archive and WAL piles up on the disk.
  - `archive_timeout=300` makes Postgres close a WAL segment at least every 5 minutes, which is what gives the
    5-minute recovery point on a quiet platform.
  - `pg_stat_statements` is loaded on every database. Existing installs run once:
    `docker compose exec -T db psql -U app -d cleaning -c "CREATE EXTENSION IF NOT EXISTS pg_stat_statements"`.
  - If archiving fails, WAL piles up on the database disk: check `pgbackrest --stanza=malkkeum check`
    after every change and keep the disk alert on.
  - Restore drill (engineer): `bash scripts/ci/backup-drill.sh` with `WAL_DRILL=1` and `PGBACKREST_*` set
    takes a fresh full backup, checks that archiving delivers it, restores it, replays the archive and
    compares row counts with a seeded database. Run it on the server, while the database is idle.
    For a real recovery, run `pgbackrest --stanza=malkkeum --type=time "--target=<ISO time>" restore`
    into an empty data volume with the same image, then start the stack.
- **`DATA_KEY` and `.env` are not in any backup.** `/opt/malkkeum/.env` holds `DATA_KEY` (it encrypts
  integration keys, payout accounts and the offsite backups), `JWT_SECRET` and the database passwords.
  Offsite backups cannot be decrypted without the same `DATA_KEY`. Right after install, copy `.env` to
  a password manager or an encrypted USB stick kept away from the server, and copy it again after any
  key rotation. `sudo dahae keys-backup` makes a passphrase-locked copy and asks the owner to confirm it
  is stored off the server; `dahae status` warns until that confirmation is recorded. Rotating `DATA_KEY` makes older offsite backups unreadable with the new key, so keep the
  old value until those backups expire.
- Re-running the installer on an installed server is the same safe update (backup → new images →
  health check → rollback on failure); settings and data are kept.
- Apps bake in the API version floor: set `min_app_version` / `latest_app_version` per app in the
  console (사업장 정보). Below the minimum the app shows a blocking update screen.

### AWS server and GitHub deploys (per client)

The release also uploads `dahae-aws.yaml` (CloudFormation, pinned to the same `install.sh`) as a release asset, signed like the install page. The developer launches it in the client's AWS console, signed in as the deployer IAM user, or runs [`deploy/aws/launch.sh`](../deploy/aws/launch.sh) in CloudShell, which pins the latest release's `install.sh` into the same template; the deploy-aws workflow (not in this repository's `.github/workflows`) then runs `dahae update <tag>` (or `dahae rollback`) on that server through SSM. The client-facing steps are in [guide 10](guide/10-AWS-배포.md); the IAM policy is [deploy/aws/deployer-iam-policy.json](../deploy/aws/deployer-iam-policy.json).

## 3. Store apps (per client)

The developer builds the store apps with GitHub Actions in the public repository (workflow `store-apps`, manual
run, GitHub-hosted runners incl. macOS, free for public repos). The apps are uploaded to DODA's own store accounts
(DODA owns the Apple organization and the Play organization and grants the developer admin access). Follow
[guide 11](guide/11-앱-직접-빌드.md). Setup, in the repository:
1. Settings → Environments → `store`: deployment branch `master`; required reviewers optional.
2. Environment `store` → Variables: `API_BASE=https://<client domain>`, `APPLE_TEAM_ID` (10 characters),
   `APP_LINK_DOMAIN` (optional, bare host; after a domain move `new.host,old.host`, three at most),
   `CUSTOMER_APP_ID` (optional; default `kr.co.dahae.customer`; a licensee with its own store listing sets its own id
   here, before the first upload).
3. Environment `store` → Secrets: `ANDROID_KEYSTORE_B64` (base64 of the upload keystore), `ANDROID_KEYSTORE_PASSWORD`,
   `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`; `ASC_KEY_ID`, `ASC_ISSUER_ID`, `ASC_KEY_P8_B64` (App Store Connect key,
   role **Admin** (cloud signing needs it), base64 of the .p8); optional `GOOGLE_PLAY_SERVICE_ACCOUNT_JSON` (Play API, *Release* permission).
   Keep an offline copy of the keystore: losing it blocks Play updates (recoverable only via Play support).
4. Create the customer app in App Store Connect / Play Console (bundle id `kr.co.dahae.customer`). The very first Android upload is made by hand in Play Console (the API cannot create it);
   the first iOS build appears in App Store Connect after the first `store-apps` run with `upload` on.
   Firebase: the client's Firebase app must use the same id (Android package `kr.co.dahae.customer`,
   iOS bundle id). The google-services plugin fails the build when `google-services.json` has no client for the applicationId.
5. Store listing text: `docs/store/listing-{ko,en}.md` (check lengths with
   `python -I docs/store/check_listings.py`); data safety: `docs/store/data-safety.md` (Google) and
   `docs/store/app-privacy.md` (Apple); demo login from the client's console (guide 03 D).
6. Store images are generated, not hand-made: `scripts/store/generate.sh` renders the customer app at the store
   sizes (iPhone 6.9"/6.5", iPad 13", Android 1080x2400), frames them with captions in Korean and English, and
   writes the Play feature graphics and poster. Output: `docs/store/screenshots/<app>/<size>/<lang>/NN-name.png`,
   `docs/store/graphics/`. Re-run after app screen changes, then upload the folders. Captions:
   `docs/store/screenshots/captions.json`. Screen list and fake data: `app/apps/*/test/store_screenshots/`.

**Name, icons and app id come from the server.** Before the build, `scripts/store_brand.py` reads
`{API_BASE}/v1/brand`: the home-screen name (`short_name`), the launcher icons
(`store_1024`, adaptive foreground and themed layer from `icon_512`, background `primary_color`) and the iOS icon set
(flattened to RGB). Gradle and `Keys.xcconfig` take `APP_LABEL` / `APP_ID` from it. The build fails when the server
cannot be read or has no logo yet; run the workflow with `brand_from_server` off only for a build before the server is up.

**Domain changes.** The owner moves the domain in the console (설정 > 도메인; [guide 04](guide/04-사장님-가이드.md)).
The old domain keeps serving the API, payment pages, app links and the apps (only website and SEO pages get a 301, sent with no-store so browsers do not keep it), so
installed apps keep working. Apps bake in the first `API_BASE`; builds with runtime base discovery move to the new
address by themselves on their next start. After a move, set `API_BASE=https://<new>` and
`APP_LINK_DOMAIN=<new>,<old>` and run a store build; retire the old domain only after those builds are live and
`min_app_version` is raised above the last old build.

### Native keys (environment `store`, see `.github/workflows/store-apps.yml`)
`scripts/ci/native-keys.sh <app>` turns these into `keys.json` (dart-defines), `ios/Flutter/Keys.xcconfig`
and the Firebase files. All optional except `API_BASE`; a missing key hides that button / disables push.

| Var | Where to get it |
|---|---|
| `API_BASE` (variable) | `https://<client domain>` |
| `KAKAO_NATIVE_KEY` | developers.kakao.com → app → 앱 키 → 네이티브 앱 키. Register Android key hash (Play App Signing SHA-1 → base64) and iOS bundle id under 플랫폼 |
| `NAVER_CLIENT_ID` | developers.naver.com → 애플리케이션 → 네아로. Callback URL: `https://<APP_LINK_DOMAIN>/auth/naver/callback` (see Naver App Link below). The secret stays on the server |
| `APP_LINK_DOMAIN` (variable) | bare server host, same as the server `DOMAIN` (e.g. `myshop.co.kr`). Android App Link host and iOS `applinks:` domain. Naver is hidden without it |
| `GOOGLE_SERVER_CLIENT_ID` | Google Cloud console → Credentials → *Web* OAuth client id (also put it in the console wizard Google card) |
| `GOOGLE_IOS_CLIENT_ID` | Google Cloud console → *iOS* OAuth client of the customer bundle id (the reversed id is derived) |
| `GOOGLE_SERVICES_JSON_B64`, `GOOGLE_SERVICE_INFO_PLIST_B64` | Firebase project → customer Android/iOS app config files, `base64 -w0` |
| `SOCIAL_PROVIDERS` | optional override, e.g. `kakao,naver` |

**Naver App Link (M3).** Naver returns the login code to `https://<APP_LINK_DOMAIN>/auth/naver/callback`.
Android verifies an `android:autoVerify` intent filter (`https`, host, path) against
`/.well-known/assetlinks.json`; iOS 17.4+ uses ASWebAuthenticationSession with the `webcredentials:` (and `applinks:`) entitlement
against `/.well-known/apple-app-site-association` (both sections are served). iOS steps: `docs/store/ios-release.md`. Only the app can take that URL. Setup:
1. On the server (the API serves both files from these values; unset = 404, so the link does not verify):
   `sudo dahae applinks --android-sha256 AA:BB:…[,CC:DD:…] --apple-team-id ABCDE12345`.
   The fingerprint list is Play Console → Release → App integrity → *App signing key certificate* SHA-256,
   plus the upload key if you sideload. The command validates both values, stores them and restarts
   the API; either flag can be given alone. Send the owner this exact line; no file is edited.
   The owner can also save these values in the console under 설정 > 앱 링크 (check, then save). Saved values
   win over the server settings as a set, so after a console save a later `dahae applinks` changes nothing
   until the console values are cleared. The card says which source is in use.
2. Naver Developers app: add the callback URL `https://<APP_LINK_DOMAIN>/auth/naver/callback`.
3. Apple Developer portal: enable **Associated Domains** on the bundle id (`kr.co.dahae.customer`) so the entitlement can be signed. The iOS build fails without it.
4. Check: `curl -s https://<DOMAIN>/.well-known/assetlinks.json` and `…/apple-app-site-association` return JSON.
   On Android, `adb shell pm get-app-links kr.co.dahae.customer` must show `verified`.

**Residual risk (iOS below 17.4).** `ASWebAuthenticationSession` cannot finish an https callback there, so the
app keeps `dahaenaver://naverlogin` on those devices. Another app can register that scheme, and Naver has no
PKCE. The Naver Developers app must list `dahaenaver` as its iOS URL scheme or that path fails. Remove the scheme (`Info.plist` URL type, `social_native_io.dart::_naverLegacyScheme`) when the minimum iOS is 17.4.

iOS, once per bundle id in the Apple Developer portal: enable **Sign in with Apple** and **Push
Notifications**, upload an APNs key (.p8) to Firebase → Cloud Messaging. In Xcode the Runner target
needs both capabilities (automatic signing picks them up from the App ID).
Server side (console wizard): Firebase service-account key (Push card), Kakao REST key, Naver client id + secret,
Google + Apple client ids — these verify the tokens the apps send.

## 4. Before launch: real services to sign up for

The code has an adapter point for each. Dev mode uses safe fakes until then.

| Service | Purpose | Korean options | Where it plugs in |
|---|---|---|---|
| Payment gateway (Toss Payments, the only one) | One-off checkout (cards, KakaoPay, NaverPay, TossPay, PAYCO, Samsung Pay, Apple Pay, bank transfer, virtual account, phone billing), saved card billing on the 자동결제 MID, refunds | Toss Payments 개별 연동 keys entered by the owner in the console Toss Payments card (owner code on the first save); no env vars. Webhook URL `https://<API_DOMAIN>/v1/webhooks/tosspayments` (PAYMENT_STATUS_CHANGED, DEPOSIT_CALLBACK) | `providers/toss_payments.rs`, `routes/checkouts.rs`, `routes/webhooks.rs` |