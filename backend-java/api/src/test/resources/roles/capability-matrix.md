
| Capability | D | A | S | T | W | C |
|---|---|---|---|---|---|---|
| Integration keys (Toss, Solapi, FCM, social, S3, juso, Centrex/Delphicom): first save, edit, unlock, test | ✓ⓢ | – | – | – | – | – |
| Server: update channel/now/skip/schedule, restart, backups, restore, domains, app links, key bundle, host-job output | ✓ⓢ | read status | – | – | – | – |
| Security settings: session policy, edge allow-lists, passkey policy, admin role grants, owner transfer, listener enforcement | ✓ⓢ | – | – | – | – | – |
| Feature flags / kill switches | ✓ⓢ | – | – | – | – | – |
| Demo load/clear, migration import jobs | ✓ⓢ | – | – | – | – | – |
| Audit log | ✓ | ✓ minus secret diffs | – | – | – | – |
| Staff accounts: create/deactivate; password reset (code sent only to the staff phone, forces TOTP re-enrolment, audited) | ✓ | ✓ⓢ | – | – | – | – |
| Admin accounts: create/revive/reset/**deactivate** | ✓ⓢ | deactivate another admin ②ⓢ | – | – | – | – |
| Team leaders: approve, suspend, fee/settlement terms | ✓ | ✓ⓢ | read | – | – | – |
| Payee bank account change (leader/worker) | ✓ | approve ⓢ; 24 h cooldown; `Owner.notify` | – | request own | request own | – |
| Workers (pool): invite, approve, remove, base day wage | ✓ | ✓ | read | propose wage change, approve sign-ups referred by self | – | – |
| Business settings (business info, marketing, points, quality, alerts, payment methods, cancel policy, quote formula, price matrix, slot capacity, templates, tags, contracts, brands, channels, 050 mapping) | ✓ | ✓ (templates: `{account}` variables only) | read | – | – | – |
| Leads: work the pool | ✓ | ✓ | ✓ | – | – | create (public form) |
| Calls: live board, log, memo, brand/answered-by fix | ✓ | ✓ | ✓ (memo edits audited) | – | – | – |
| Keyphones / 050 / Centrex callback registration | ✓ⓢ | ✓ (no password read) | own desk only | – | – | – |
| Booking: phone order, edit, intake link, templates, quote | ✓ | ✓ | ✓ | – | – | own (app) |
| Booking: cancel / refund | ✓ | ✓ⓢ | cancel; refund **queued** for admin | – | – | own (policy) |
| Manual refund to a typed bank account | ✓② | ✓ⓢ② (holder must match depositor) | – | – | – | – |
| Deposit confirm (manual transfer, only if Q1 keeps it) | ✓ | ✓ⓢ (staff may only *request*) | request | – | – | – |
| Assignment: booking → leader; day board; worker-day → leader | ✓ | ✓ | ✓ | – | – | – |
| Crew for a job/day | read | ✓ | ✓ | ○ own jobs (request workers) | accept/reject own offers | – |
| Job progress, photos, inspection signature, 잔금 request + 추가금, **job completion** | read | read + correct | read | ○ assigned jobs | check-in/out own days only (**no completion**) | sign on leader's device |
| Leader daily settle (leader_collected / office_collected / expense) | ✓ | approve/undo ⓢ | read | ○ own | – | – |
| Payout runs, payout actions, Toss seller registration | ✓ⓢ | ✓ⓢ; first payout to a payee or to an account changed < 7 d ② | – | own statements | own wage statement | – |
| Finance reports + CSV exports | ✓ⓢ | ✓ⓢ (already admin + live check + step-up, `FinanceRoutes.java:361-366`) | – | own revenue | – | – |
| Tax invoices, cash receipts | ✓ | ✓ | read | – | – | request own |
| Subscriptions, renewals, coupons, points, campaigns | ✓ | ✓ | read (subscriptions) | – | – | own |
| Chat | ✓ | ✓ | ✓ | ○ crew thread with office | ○ crew thread | own threads |
| Reviews moderation, cases | ✓ | ✓ | ✓ cases, read reviews | ○ open case on own job | – | own |
| Privacy export/delete of a customer | ✓ⓢ | ✓ⓢ | – | – | – | own (self-service) |
| Notices / FAQ / worker Q&A | ✓ | ✓ | ✓ answer | read + ask | read + ask | public FAQ |
| Team stats (realtime) | all | all | all | ○ own crew | ○ own days/pay | – |

