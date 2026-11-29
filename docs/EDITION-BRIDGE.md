# Edition bridge: how a Dahae server becomes Uzipsa

Status: Uzipsa 2.0.0 is the first release on the Uzipsa stream (2026-11-29). uzipsa.co.kr switches once it runs Dahae 1.6.6 (the bridge release) on the stable channel. This page describes the path and the rules that the Uzipsa code enforces.

## 요약 (한국어)

- 다시 설치하지 않아요. 지금 Dahae 서버는 같은 업데이트 길로 Uzipsa 판을 받아요. 설정, 키(`DATA_KEY`), 데이터베이스, 사진, 백업, 도메인, 인증서는 그대로예요.
- 되돌리기는 **예약이 생기기 전까지만** 돼요 (D7). 첫 V1 예약이 생긴 뒤에는 Dahae 로 되돌리지 않아요. Uzipsa 서버가 이 규칙을 강제해요.

## 1. Steps

| Step | Release | What changes on the server |
|---|---|---|
| 1 | Dahae 1.6.6 (bridge) | Adds the edition idea: `.env` `EDITION` (default `dahae`), the signed edition table, and an edition card in the console. The card is offered only on the domains the table lists for Uzipsa. Nothing changes until an owner switches. |
| 2 | Uzipsa Rust edition (v2.x) | First Uzipsa release on the stream: no AI replies, Toss Payments only, no second factor, the V1 consultation-first flow. |
| 3 | Uzipsa Java server (v3.0) | Normal update inside the Uzipsa stream. |
| 4 | Uzipsa console and web (v3.1) | Normal update. Staff stay signed in. |
| 5 | Customer app 2.0.0 | A store update over the Flutter 1.6.x app. Same app IDs and signing keys. |

The owner switches the edition once, in the console (서버 > 업데이트 판 > Uzipsa). The server then follows the Uzipsa `stable` channel. Each later step is an ordinary update.

## 2. Edition table

File: [`deploy/editions`](../deploy/editions). One edition per line: name, image repository, signer repository (the GitHub repository whose release workflow signs the images), delivery URL (the public install repository), and the domains allowed to switch to it (`*` means any, and is never offered).

- `dahae` row: kept so a 1.6.6 bridge server reads the same table. No domain is listed, so nothing offers it in Uzipsa.
- `uzipsa` row: the default. A server with no `EDITION` in `.env` follows Uzipsa.

The table is listed in `SHA256SUMS`, so the release signature covers it. A row must pass the same format check as the baked copy in `install.sh`; a bad row stops the change before anything is written.

## 3. Switch journal

While the edition changes, the installer writes the old values to `host/edition.prev` and ends the record with `#complete`. A record without that last line was cut off before `.env` changed, so the next command clears it. A record with the line is restored on the next run if the switch broke partway.

## 4. Rollback rule (D7)

- Before the first V1 booking exists, a rollback to a Dahae image is allowed.
- After the first V1 booking exists, Dahae 1.6.x cannot read the V1 status values, so the rollback is refused. `cmd_rollback` and the automatic revert both run `v1_rollback_guard` and exit with code 7 (`RC_V1_ROLLBACK_BLOCKED`). The message says to keep the latest Uzipsa version.
- The check counts bookings with a payment-due time or status 0. It is a shortcut and can refuse too often; a V1-only column would remove that.
- If the count cannot be read, the rollback is refused too.

Rollback inside the Uzipsa stream (for example v3.1 to v3.0, or v2.x to an earlier v2.x) is an ordinary rollback and is not limited by D7.

## 5. Migrations that the bridge depends on

- `9000` clears the staff second-factor columns and recovery codes that Dahae 1.6.x wrote. It drops nothing. Dahae 1.6.5 starts on the migrated database because it ignores unknown rows. A Dahae admin with cleared columns must enrol an authenticator app again on 1.6.5. Uzipsa has no second factor: staff sign in with email and password, and sensitive actions ask for the password again.
- `9001`, `9002` are the Uzipsa migrations renumbered from the Uzipsa 0503 and 0504 files to avoid a collision with Dahae's 0503 to 0511. Their contents are unchanged.
- `9003` marks the state before the first V1 booking.

Migrations in the 9000 to 9999 range are additive. Existing migration contents are never edited.

## 6. What stays the same

Same `.env` secrets and `DATA_KEY`, same database and uploads, same backup and key-bundle formats, same domains and certificates, same store app ID (`kr.co.uzipsa.customer`) and signing keys, and users stay signed in.

## 7. Before a live switch

The acceptance drill runs on scratch data first: update to the bridge, switch to Uzipsa, roll back to the bridge, and update again. The rehearsal on 2026-11-28 on scratch databases passed with the renumbered migrations. Back up before each step; the console asks for it.

See also: [RUNBOOK](RUNBOOK.md), [OPERATIONS](OPERATIONS.md) (rollback section), [ARCHITECTURE](ARCHITECTURE.md).

## 8. Partner app retired in Uzipsa

Owner decision of 2026-11-29: Uzipsa ships no partner (cleaning team) app. In V1 staff assign partners by hand in the console, so the Flutter partner app (`app/apps/partner`), its store build jobs, release kit entries, store listings, website download links and manual chapters were removed.

Kept as they are: partner records, partner management and assignment in both consoles (Expo console and the Flutter console at `/admin-legacy`), and the server's partner API in `backend/` and `backend-java/`. The API stays dormant and unchanged, so parity, migrations and the update path are not affected.

If DODA asks for the partner app again, it comes back from Dahae with the full Dahae features. The `우집사 파트너` entries in App Store Connect and Google Play are outside the repository; the owner decides what happens to them.
