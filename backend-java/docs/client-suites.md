# Client suites against the Java server (DoD 12.6)

00-plan.md §12 item 6: the Flutter customer, partner and console integration runs pass against Java with no app change.
Run 2026-11-28 on the `port` branch (034a631b plus the startup fix below), against the apps of Uzipsa master 4ba2813f
(the commit the Java tree is synced to).

## Result

| Suite | As committed (`integration_test/app_flow_test.dart`) | Updated copy, no app change |
|---|---|---|
| customer | fails at its first step: the app no longer opens on the intro screen | **pass**: guest home → More → sign in with the dev code (consents ticked) → profile name → signed-in home → service group opens |
| partner | fails after "send code": the phone screen now holds two text fields | **pass**: sign in as a new pro with the dev code → relaunch → Gate → onboarding, waiting screen or jobs tab (the test accepts any of them) |
| console | fails at the command palette: the bookings section is now labelled `navSchedule` | **pass**: owner login → relaunch → shell → palette → bookings screen |

The Java server log has no error over the three runs (its one warning is a probe of a wrong path made by hand during setup). No app code was changed. The three committed
tests are out of date against the apps they test, independent of the server: each one fails on a widget that the
current app no longer has. The failing steps are the first screen, the layout of the phone screen and a palette label.
None of them depends on a server answer. The tests need these updates in Uzipsa master (`app/apps/*/integration_test/`):

- customer: the app starts guest-first on the home tab (`Shell`). Sign-in starts from the More tab's guest card
  (`requireSignIn` sheet). The phone screen needs the required signup consents ticked before "send code"
  (`SignupConsentChecks`). Home shows service groups (`/v1/service-groups`), and `studio` is `hidden_from_home`, so the
  old "tap the studio service" step has nothing to tap.
- partner: the phone and code fields are on one screen, so the code field is `find.byType(TextField).last`.
- console: the bookings section is `t.navSchedule` (V1 console), not `t.cBookings`.

Done in Uzipsa master f9b58f11 (the three files are the updated copies, still skipped unless `E2E=true`). Re-run
2026-11-29 against the Java jar of `port` 72f5e5de on a fresh database (owner created with the printed setup code),
Android 14 emulator, Flutter 3.47.9: customer, partner and console all pass, and the Java log has no error.

The Rust server was not run as a control. Docker Desktop stopped responding during this job, and the Rust server only
runs as a container on this host (no MSVC). The failures above happen in the app's widget tree before or after the
server calls, so they do not depend on which server is behind the app.

## Setup

- Java server: the boot jar of this tree (`-PrustBackend` = a clean `git archive` of Uzipsa master 4ba2813f `backend/`)
  on the host's JDK 21: `-XX:+UseParallelGC -Xmx208m`, `DEV_MODE=1`, `SETUP_CODE`, high rate limits,
  `BIND_ADDR=127.0.0.1:18190`. Postgres 17.7 on the host, a fresh database. The owner was created through
  `POST /v1/setup/admin` with the setup code that the server printed at startup.
- Apps: a clean `git archive` of Uzipsa master 4ba2813f, Flutter 3.47.9, debug builds on an Android 14 (API 34, x86_64)
  emulator. `--dart-define=API_BASE=http://10.0.2.2:18190`. The emulator reaches the host's loopback through 10.0.2.2.
- Commands (from `app/apps/<app>`):
  `flutter test integration_test/app_flow_test.dart -d <emulator> --dart-define=E2E=true --dart-define=API_BASE=...`
  plus `E2E_PHONE` (customer, partner) or `E2E_STAFF_EMAIL` / `E2E_STAFF_PASSWORD` (console).

## Found and fixed: a fresh Java install could not be set up

The first run against a fresh database showed `/v1/services` empty and `POST /v1/setup/admin` answering 403 to the
installer's code. `Main.serve` skipped four startup steps of `lib.rs::serve`: the seed (services, quote formula, payment
methods, slot capacity, welcome banner), moving legacy plaintext entry codes into `access_code_enc`, and issuing the
first-run setup code. A shortcut comment said they were not ported yet, but `Seed.run` and `Setup.ensureSetupCode`
already existed. Only `api demo` called the seed, and nothing called `ensureSetupCode`. So a new install on the Java
image had no catalogue and no way to create the owner. The replay and contract suites did not catch this: their
databases are seeded by Rust or by the tests.

`Main.serve` now runs them in Rust's order: migrate, seed, legacy entry codes (`Safety.encryptLegacyCodes`, new, a port
of `safety.rs::encrypt_legacy_codes`), billing keys, setup code, domain move. `SafetyDbTest` covers the entry-code move.
After the fix, a fresh database gets the catalogue, the server prints
`first-run setup: open the console and enter setup code …`, and the owner can be created with that code.

## Expo apps

The Expo apps (`apps-expo/`) have no tests that talk to a real server. Their Jest suites run against a fake API
(`packages/api/src/testing`). The closest check is static. Every call in the API contract table
(`packages/api/test/endpoints.test.ts`: 110 calls, 107 distinct method + path pairs) was matched against
`openapi.json` of Uzipsa master 4ba2813f, which the Java server serves byte-equal (`ServedSpecTest`): **0 missing**.

Note: `packages/api/src/gen/openapi.d.ts` was generated from the `port` branch's own `backend/` copy, which lags Uzipsa
master. It still lists routes that master removed, such as staff MFA, recovery codes, identity sessions, cash receipts
and the PortOne webhook. The app code does not call them. Regenerate the file from master's spec when `port` is
re-based.
