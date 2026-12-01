# Counselor desk (Windows)

The call-centre desk for staff on a keyphone seat: ring popup, memo, quote, call log and search, keyphone link
(LG U+ OCX through `helper/`), recordings and the Centrex back-office. Ported from the counselor project and
re-pointed at the Uzipsa server:

- REST: `/v1/desk/*` (staff rank, behind `feature.call_desk`), staff sign-in `/v1/auth/staff/login` with the
  authenticator-app code when the account has one.
- Live calls: the Uzipsa hub (`POST /v1/realtime/ticket`, then `/v1/ws`), `desk.call` frames
  (`packages/api/src/realtime/realtime.ts`).
- Updates: `/v1/desk/update/latest.yml` + a manifest the owner signs offline; the desk installs a download only when
  the Ed25519 signature matches the public key built into it and the file's SHA-512 matches
  (`apps/desktop/src/main/update-signature.ts`).

## Develop

```sh
pnpm install            # Node 26, pnpm 10.15
pnpm typecheck && pnpm lint && pnpm test
pnpm dev:desktop        # VITE_API_BASE_URL=https://work.example.com (default http://localhost:8080)
```

CI (`.github/workflows/desk.yml`) runs the checks and builds an **unsigned dev installer** as a workflow artifact.
Dev builds carry no update key, so they never update themselves.

## Release (owner)

1. Once: `node scripts/sign-update.mjs keygen <offline folder>`; keep `desk-update.key` offline and backed up.
2. Build on Windows with `VITE_API_BASE_URL` (the work host, `https://WORK_HOST`: once `EDGE_SPLIT` is on, `/v1/desk/*`
   answers only there; only the signed update feed `/v1/desk/update/*` stays on the public host), `VITE_DESK_UPDATE_PUBLIC_KEY` (the printed key) and, once the cloud
   code-signing certificate exists, its signing setup plus `DESK_PUBLISHER_NAME`:
   `pnpm --filter @desk/desktop package`.
3. Upload `uzipsa-desk-setup-x.y.z.exe` to an https location.
4. `node scripts/sign-update.mjs sign <key> <exe> x.y.z <https url>` and send the printed JSON to
   `PUT /v1/admin/desk/update` (developer, step-up). `DELETE` withdraws it.
