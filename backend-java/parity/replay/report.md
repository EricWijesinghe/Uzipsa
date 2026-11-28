# Differential replay report

Run 2026-11-28T12:32:32.249292800Z. Rust (reference) vs Java, each on its own clone of one seeded template database.

| | count |
|---|---|
| operations (Rust router) | 316 |
| operations with no unexplained diff | 316 |
| operations skipped (reason in table) | 0 |
| requests replayed (each to both servers) | 1475 |
| identical after normalisation | 1475 |
| explained differences | 0 |
| **unexplained differences** | 0 |
| operations whose happy case got a 2xx from Rust | 194 |

Cell format: `case status` (one number when both servers agree, `rust/java` when not).

## Explained (intentional) differences


## Every operation

| operation | role | cases | result |
|---|---|---|---|
| `GET /.well-known/apple-app-site-association` | none | happy 200, head 200, method-POST 405 | clean |
| `GET /.well-known/assetlinks.json` | none | happy 200, head 200, method-POST 405 | clean |
| `GET /c/{service}/{district}` | none | happy 200, head 200, method-POST 405 | clean |
| `GET /c/{service}/{district}/og.svg` | none | happy 200, head 200, method-POST 405 | clean |
| `GET /health` | none | happy 200, head 200, method-POST 405 | clean |
| `GET /internal/tls-ask` | none | happy 404 not_found, head 404, method-POST 405 | clean |
| `GET /metrics` | none | happy 200, head 200, method-POST 405 | clean |
| `GET /notices.xml` | none | happy 200, head 200, method-POST 405 | clean |
| `GET /ready` | none | happy 200, head 200, method-POST 405 | clean |
| `GET /robots.txt` | none | happy 200, head 200, method-POST 405 | clean |
| `GET /sitemap.xml` | none | happy 200, head 200, method-POST 405 | clean |
| `GET /v1/address/search` | any | anon 401, happy 503 provider_not_configured, head 503, method-POST 405 | clean |
| `GET /v1/admin/acquisition` | admin | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `GET /v1/admin/analytics/cohorts` | staff | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `GET /v1/admin/analytics/funnel` | staff | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `GET /v1/admin/app-links` | staff | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `PUT /v1/admin/app-links` | owner | anon 401, wrong-role 403, bad-json 400, happy 200 | clean |
| `POST /v1/admin/app-links/verify` | admin | anon 401, wrong-role 403, bad-json 400, method-GET 405, happy 200 | clean |
| `GET /v1/admin/audit` | admin | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `GET /v1/admin/bookings` | staff | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `GET /v1/admin/bookings/{id}` | staff | anon 401, wrong-role 403, missing 404, happy 200, head 200, method-POST 405 | clean |
| `POST /v1/admin/bookings/{id}/cancel` | staff | anon 401, wrong-role 403, bad-json 400, missing 404, method-GET 405, happy 402 payment_failed | clean |
| `GET /v1/admin/bookings/{id}/quotes` | staff | anon 401, wrong-role 403, missing 200, happy 200, head 200, method-POST 405 | clean |
| `POST /v1/admin/bookings/{id}/resend-quote` | staff | anon 401, wrong-role 403, missing 404, method-GET 405, happy 409 not_open_quote | clean |
| `POST /v1/admin/bookings/{id}/send-quote` | staff | anon 401, wrong-role 403, bad-json 400, missing 404, method-GET 405, happy 409 not_open_quote | clean |
| `POST /v1/admin/bookings/{id}/status` | staff | anon 401, wrong-role 403, bad-json 400, missing 404, method-GET 405, happy 200 | clean |
| `GET /v1/admin/campaigns` | admin | anon 401, wrong-role 403, happy 200, head 200, method-PUT 405 | clean |
| `POST /v1/admin/campaigns` | admin | anon 401, wrong-role 403, bad-json 400, happy 400 channel | clean |
| `POST /v1/admin/campaigns/preview` | admin | anon 401, wrong-role 403, bad-json 400, method-GET 405, happy 200 | clean |
| `POST /v1/admin/campaigns/test` | admin | anon 401, wrong-role 403, bad-json 400, method-GET 405, happy 400 body_or_optout | clean |
| `GET /v1/admin/campaigns/{id}` | admin | anon 401, wrong-role 403, missing 404, happy 404 not_found, head 404, method-POST 405 | clean |
| `POST /v1/admin/campaigns/{id}/cancel` | admin | anon 401, wrong-role 403, missing 409, method-GET 405, happy 409 campaign_closed | clean |
| `POST /v1/admin/campaigns/{id}/schedule` | admin | anon 401, wrong-role 403, bad-json 400, missing 409, method-GET 405, happy 409 campaign_closed | clean |
| `PUT /v1/admin/cancel-policy` | admin | anon 401, wrong-role 403, bad-json 400, method-GET 405, happy 400 invalid_policy | clean |
| `GET /v1/admin/cases` | staff | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `GET /v1/admin/cases/{id}` | staff | anon 401, wrong-role 403, missing 404, happy 200, head 200, method-POST 405 | clean |
| `PUT /v1/admin/cases/{id}` | staff | anon 401, wrong-role 403, bad-json 400, missing 404, happy 200 | clean |
| `POST /v1/admin/cases/{id}/reassign` | staff | anon 401, wrong-role 403, bad-json 400, missing 404, method-GET 405, happy 409 reassign_by_hand | clean |
| `GET /v1/admin/checkouts` | staff | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `GET /v1/admin/client-errors` | admin | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `GET /v1/admin/config` | admin | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `PUT /v1/admin/config` | admin | anon 401, wrong-role 403, bad-json 400, happy 200 | clean |
| `GET /v1/admin/content` | staff | anon 401, wrong-role 403, happy 200, head 200, method-PUT 405 | clean |
| `POST /v1/admin/content` | admin | anon 401, wrong-role 403, bad-json 400, happy 200 | clean |
| `DELETE /v1/admin/content/{id}` | admin | anon 401, wrong-role 403, missing 200, method-GET 405, happy 200 | clean |
| `PUT /v1/admin/content/{id}` | admin | anon 401, wrong-role 403, bad-json 400, missing 200, happy 200 | clean |
| `POST /v1/admin/coupons` | admin | anon 401, wrong-role 403, bad-json 400, method-GET 405, happy 200 | clean |
| `GET /v1/admin/customers` | admin | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `GET /v1/admin/dashboard` | staff | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `POST /v1/admin/demo/clear` | owner | anon 401, wrong-role 403, method-GET 405, happy 500 internal | clean |
| `POST /v1/admin/demo/load` | admin | anon 401, wrong-role 403, method-GET 405, happy 409 demo_already_loaded | clean |
| `GET /v1/admin/domains` | admin | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `PUT /v1/admin/domains/checklist/{id}` | admin | anon 401, wrong-role 403, bad-json 400, method-GET 405, happy 404 not_found | clean |
| `DELETE /v1/admin/domains/{host}` | owner | anon 401, wrong-role 403, method-GET 405, happy 404 not_found | clean |
| `GET /v1/admin/finance/export/ledger` | admin | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `GET /v1/admin/finance/export/monthly` | admin | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `GET /v1/admin/finance/export/payroll` | admin | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `GET /v1/admin/finance/export/settlements` | admin | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `GET /v1/admin/finance/export/tax-invoices` | admin | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `POST /v1/admin/finance/export/tax-invoices/re-export` | admin | anon 401, wrong-role 403, method-GET 405, happy 400 confirm_required | clean |
| `GET /v1/admin/finance/export/vat` | admin | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `GET /v1/admin/finance/export/withholding` | admin | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `GET /v1/admin/finance/partners` | admin | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `GET /v1/admin/finance/series` | admin | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `GET /v1/admin/finance/services` | admin | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `GET /v1/admin/finance/summary` | admin | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `GET /v1/admin/finance/tax-invoices` | admin | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `POST /v1/admin/finance/tax-invoices/{id}/issued` | admin | anon 401, wrong-role 403, bad-json 400, missing 409, method-GET 405, happy 409 not_requested | clean |
| `GET /v1/admin/growth` | staff | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `PUT /v1/admin/growth/points` | admin | anon 401, wrong-role 403, bad-json 400, method-GET 405, happy 200 | clean |
| `POST /v1/admin/growth/points/adjust` | admin | anon 401, wrong-role 403, bad-json 400, method-GET 405, happy 200 | clean |
| `GET /v1/admin/growth/points/{user_id}` | admin | anon 401, wrong-role 403, missing 200, happy 200, head 200, method-POST 405 | clean |
| `PUT /v1/admin/growth/referral` | admin | anon 401, wrong-role 403, bad-json 400, method-GET 405, happy 200 | clean |
| `PUT /v1/admin/growth/welcome` | admin | anon 401, wrong-role 403, bad-json 400, method-GET 405, happy 200 | clean |
| `PUT /v1/admin/growth/welcome-pack` | admin | anon 401, wrong-role 403, bad-json 422, method-GET 405, happy 422 invalid_body | clean |
| `GET /v1/admin/host/jobs` | admin | anon 401, wrong-role 403, happy 200, head 200, method-PUT 405 | clean |
| `POST /v1/admin/host/jobs` | owner | anon 401, wrong-role 400, bad-json 400, happy 400 idempotency_key_required | clean |
| `GET /v1/admin/host/jobs/{id}` | admin | anon 401, wrong-role 403, missing 404, happy 404 not_found, head 404, method-POST 405 | clean |
| `POST /v1/admin/host/jobs/{id}/kept` | admin | anon 401, wrong-role 403, missing 404, method-GET 405, happy 404 not_found | clean |
| `GET /v1/admin/host/jobs/{id}/output` | admin | anon 401, wrong-role 403, missing 404, happy 404 not_found, head 404, method-POST 405 | clean |
| `POST /v1/admin/keys/bundle` | owner | anon 401, wrong-role 403, method-GET 405, happy 200 | clean |
| `GET /v1/admin/keys/status` | admin | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `POST /v1/admin/keys/verify` | owner | anon 401, wrong-role 403, bad-json 400, method-GET 405, happy 400 keys_not_opened | clean |
| `GET /v1/admin/me/account` | admin | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `PUT /v1/admin/me/alert-phone` | owner | anon 401, wrong-role 403, bad-json 400, method-GET 405, happy 200 | clean |
| `POST /v1/admin/me/password` | admin | anon 401, wrong-role 403, bad-json 400, method-GET 405, happy 400 wrong_password | clean |
| `POST /v1/admin/me/sign-out-all` | owner | anon 401, wrong-role 403, method-GET 405, happy 200 | clean |
| `GET /v1/admin/notify-templates` | admin | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `POST /v1/admin/notify-templates/preview` | admin | anon 401, wrong-role 403, bad-json 400, method-GET 405, happy 400 unknown_kind | clean |
| `DELETE /v1/admin/notify-templates/{kind}/{locale}` | admin | anon 401, wrong-role 403, method-GET 405, happy 200 | clean |
| `PUT /v1/admin/notify-templates/{kind}/{locale}` | admin | anon 401, wrong-role 403, bad-json 400, happy 200 | clean |
| `GET /v1/admin/ops/alerts` | staff | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `PUT /v1/admin/ops/alerts` | admin | anon 401, wrong-role 403, bad-json 400, happy 200 | clean |
| `GET /v1/admin/ops/status` | staff | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `POST /v1/admin/owner/claim` | admin | anon 401, wrong-role 403, method-GET 405, happy 409 owner_exists | clean |
| `POST /v1/admin/owner/transfer` | owner | anon 401, wrong-role 403, bad-json 400, method-GET 405, happy 401 unauthorized | clean |
| `GET /v1/admin/payment-methods` | admin | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `PUT /v1/admin/payment-methods` | admin | anon 401, wrong-role 403, bad-json 400, happy 400 payment_methods_empty | clean |
| `GET /v1/admin/peak-pricing` | staff | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `PUT /v1/admin/peak-pricing` | admin | anon 401, wrong-role 403, bad-json 400, happy 400 apply_to_fixed_required | clean |
| `GET /v1/admin/privacy/customers` | admin | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `POST /v1/admin/privacy/customers/{id}/delete` | admin | anon 401, wrong-role 403, bad-json 400, missing 404, method-GET 405, happy 400 phone_confirmation_mismatch | clean |
| `GET /v1/admin/privacy/customers/{id}/export` | admin | anon 401, wrong-role 403, missing 404, happy 200, head 200, method-POST 405 | clean |
| `GET /v1/admin/privacy/requests` | staff | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `GET /v1/admin/pros` | staff | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `POST /v1/admin/pros/{id}/payee-identifier/reveal` | admin | anon 401, wrong-role 403, missing 404, method-GET 405, happy 404 not_found | clean |
| `GET /v1/admin/pros/{id}/profile` | admin | anon 401, wrong-role 403, missing 404, happy 200, head 200, method-POST 405 | clean |
| `PUT /v1/admin/pros/{id}/profile` | admin | anon 401, wrong-role 403, bad-json 400, missing 404, happy 200 | clean |
| `GET /v1/admin/pros/{id}/quality` | staff | anon 401, wrong-role 403, missing 200, happy 200, head 200, method-POST 405 | clean |
| `POST /v1/admin/pros/{id}/status` | admin | anon 401, wrong-role 403, bad-json 400, missing 400, method-GET 405, happy 400 invalid_status | clean |
| `GET /v1/admin/quality-thresholds` | staff | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `PUT /v1/admin/quality-thresholds` | admin | anon 401, wrong-role 403, bad-json 400, happy 200 | clean |
| `GET /v1/admin/quote-formula` | staff | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `PUT /v1/admin/quote-formula` | admin | anon 401, wrong-role 403, bad-json 400, happy 200 | clean |
| `GET /v1/admin/renewals` | admin | anon 401, wrong-role 403, happy 200, head 200, method-PUT 405 | clean |
| `POST /v1/admin/renewals` | admin | anon 401, wrong-role 403, bad-json 400, happy 200 | clean |
| `DELETE /v1/admin/renewals/{id}` | admin | anon 401, wrong-role 403, missing 404, method-GET 405, happy 404 not_found | clean |
| `PUT /v1/admin/renewals/{id}` | admin | anon 401, wrong-role 403, bad-json 400, missing 404, happy 404 not_found | clean |
| `GET /v1/admin/reviews` | staff | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `GET /v1/admin/reviews/reports` | staff | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `PUT /v1/admin/reviews/{booking_id}` | admin | anon 401, wrong-role 403, bad-json 400, missing 404, method-GET 405, happy 200 | clean |
| `PUT /v1/admin/reviews/{booking_id}/author` | admin | anon 401, wrong-role 403, bad-json 400, missing 404, method-GET 405, happy 200 | clean |
| `PUT /v1/admin/reviews/{booking_id}/decision` | admin | anon 401, wrong-role 403, bad-json 400, missing 400, method-GET 405, happy 400 invalid_action | clean |
| `GET /v1/admin/service-groups` | staff | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `PUT /v1/admin/service-groups/{code}` | admin | anon 401, wrong-role 403, bad-json 400, method-GET 405, happy 400 invalid_group | clean |
| `GET /v1/admin/services` | staff | anon 401, wrong-role 403, happy 200, head 200, method-PUT 405 | clean |
| `POST /v1/admin/services` | admin | anon 401, wrong-role 403, bad-json 400, happy 200 | clean |
| `PUT /v1/admin/services/{code}` | admin | anon 401, wrong-role 403, bad-json 400, method-GET 405, happy 200 | clean |
| `GET /v1/admin/settings/{group}` | admin | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `PUT /v1/admin/settings/{group}` | admin | anon 401, wrong-role 403, bad-json 400, happy 200 | clean |
| `GET /v1/admin/settlements` | admin | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `POST /v1/admin/settlements/partners/{pro_id}/tax-type` | admin | anon 401, wrong-role 403, bad-json 400, missing 400, method-GET 405, happy 400 tax_type | clean |
| `GET /v1/admin/settlements/payouts` | admin | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `GET /v1/admin/settlements/payouts/{id}/account` | admin | anon 401, wrong-role 403, missing 404, happy 404 not_found, head 404, method-POST 405 | clean |
| `POST /v1/admin/settlements/payouts/{id}/not-sent` | owner | anon 401, wrong-role 403, missing 409, method-GET 405, happy 404 not_found | clean |
| `POST /v1/admin/settlements/payouts/{id}/{action}` | admin | anon 401, wrong-role 403, bad-json 400, missing 404, method-GET 405, happy 404 not_found | clean |
| `POST /v1/admin/settlements/run-payouts` | admin | anon 401, wrong-role 403, bad-json 400, method-GET 405, happy 400 future_date | clean |
| `POST /v1/admin/settlements/toss-sellers/{pro_id}` | admin | anon 401, wrong-role 403, bad-json 400, missing 409, method-GET 405, happy 409 payout_provider | clean |
| `POST /v1/admin/settlements/{id}/hold` | admin | anon 401, wrong-role 403, bad-json 400, missing 409, method-GET 405, happy 409 settlement_state | clean |
| `GET /v1/admin/setup` | admin | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `PUT /v1/admin/setup/business` | admin | anon 401, wrong-role 403, bad-json 400, method-GET 405, happy 400 missing_field | clean |
| `PUT /v1/admin/setup/payout/switch` | owner | anon 401, wrong-role 403, bad-json 400, method-GET 405, happy 200 | clean |
| `DELETE /v1/admin/setup/review` | owner | anon 401, wrong-role 403, method-GET 405, happy 200 | clean |
| `PUT /v1/admin/setup/review` | owner | anon 401, wrong-role 403, bad-json 400, happy 400 invalid_code | clean |
| `POST /v1/admin/setup/store-build/ack` | admin | anon 401, wrong-role 403, bad-json 400, method-GET 405, happy 200 | clean |
| `DELETE /v1/admin/setup/{section}` | admin | anon 401, wrong-role 403, method-GET 405, happy 200 | clean |
| `PUT /v1/admin/setup/{section}` | owner | anon 401, wrong-role 400, bad-json 400, happy 400 missing_field | clean |
| `POST /v1/admin/setup/{section}/lock` | admin | anon 401, wrong-role 403, method-GET 405, happy 200 | clean |
| `POST /v1/admin/setup/{section}/test` | admin | anon 401, wrong-role 403, method-GET 405, happy 200 | clean |
| `POST /v1/admin/setup/{section}/unlock` | admin | anon 401, wrong-role 403, method-GET 405, happy 409 nothing_saved | clean |
| `GET /v1/admin/slot-capacity` | staff | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `PUT /v1/admin/slot-capacity` | admin | anon 401, wrong-role 403, bad-json 422, happy 200 | clean |
| `GET /v1/admin/staff` | admin | anon 401, wrong-role 403, happy 200, head 200, method-PUT 405 | clean |
| `POST /v1/admin/staff` | owner | anon 401, wrong-role 200, bad-json 400, happy 409 email_taken | clean |
| `POST /v1/admin/staff/invite` | owner | anon 401, wrong-role 400, bad-json 400, method-GET 405, happy 400 invalid_staff | clean |
| `POST /v1/admin/staff/{id}/active` | owner | anon 401, wrong-role 200, bad-json 400, missing 409, method-GET 405, happy 200 | clean |
| `POST /v1/admin/staff/{id}/password-reset` | owner | anon 401, wrong-role 400, bad-json 400, missing 404, method-GET 405, happy 400 sms_required | clean |
| `GET /v1/admin/subscriptions` | admin | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `GET /v1/admin/subscriptions/metrics` | admin | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `GET /v1/admin/subscriptions/policy` | admin | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `PUT /v1/admin/subscriptions/policy` | admin | anon 401, wrong-role 403, bad-json 400, happy 200 | clean |
| `GET /v1/admin/subscriptions/{id}` | admin | anon 401, wrong-role 403, missing 404, happy 404 not_found, head 404, method-POST 405 | clean |
| `PUT /v1/admin/subscriptions/{id}` | admin | anon 401, wrong-role 403, bad-json 400, missing 404, happy 404 not_found | clean |
| `POST /v1/admin/subscriptions/{id}/pause` | admin | anon 401, wrong-role 403, missing 409, method-GET 405, happy 409 invalid_subscription_state | clean |
| `POST /v1/admin/subscriptions/{id}/resume` | admin | anon 401, wrong-role 403, missing 409, method-GET 405, happy 409 invalid_subscription_state | clean |
| `GET /v1/admin/team-members/pending` | admin | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `POST /v1/admin/team-members/{id}/approve` | admin | anon 401, wrong-role 403, missing 404, method-GET 405, happy 200 | clean |
| `GET /v1/admin/threads` | staff | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `GET /v1/admin/threads/{id}/messages` | any | anon 401, wrong-role 404, missing 200, happy 200, head 200, method-PUT 405 | clean |
| `POST /v1/admin/threads/{id}/messages` | any | anon 401, wrong-role 404, bad-json 400, missing 500, happy 200 | clean |
| `POST /v1/admin/threads/{id}/read` | any | anon 401, wrong-role 404, missing 200, method-GET 405, happy 200 | clean |
| `POST /v1/auth/apple/notifications` | none | method-GET 405, happy 400 invalid_payload | clean |
| `POST /v1/auth/logout` | none | bad-json 400, method-GET 405, happy 200 | clean |
| `POST /v1/auth/logout-all` | any | anon 401, method-GET 405, happy 200 | clean |
| `POST /v1/auth/otp` | none | bad-json 400, method-GET 405, happy 500 internal | clean |
| `POST /v1/auth/refresh` | none | bad-json 400, method-GET 405, happy 401 unauthorized | clean |
| `GET /v1/auth/sessions` | any | anon 401, happy 200, head 200, method-POST 405 | clean |
| `DELETE /v1/auth/sessions/{family}` | any | anon 401, missing 404, method-GET 405, happy 404 not_found | clean |
| `POST /v1/auth/social` | none | bad-json 400, method-GET 405, happy 400 invalid_provider | clean |
| `POST /v1/auth/staff/code/redeem` | none | bad-json 400, method-GET 405, happy 400 code_invalid | clean |
| `POST /v1/auth/staff/login` | none | bad-json 400, method-GET 405, happy 401 unauthorized | clean |
| `POST /v1/auth/staff/owner-reset` | none | bad-json 400, method-GET 405, happy 400 reset_code_invalid | clean |
| `POST /v1/auth/staff/step-up` | staff | anon 401, wrong-role 403, bad-json 400, method-GET 405, happy 400 wrong_password | clean |
| `POST /v1/auth/verify` | none | bad-json 400, method-GET 405, happy 400 otp_invalid | clean |
| `GET /v1/bookings` | customer | anon 401, wrong-role 403, happy 200, head 200, method-PUT 405 | clean |
| `POST /v1/bookings` | customer | anon 401, wrong-role 403, bad-json 400, happy 422 invalid_slot | clean |
| `POST /v1/bookings/price` | customer | anon 401, wrong-role 403, bad-json 400, method-GET 405, happy 422 invalid_slot | clean |
| `GET /v1/bookings/{id}` | customer | anon 401, wrong-role 403, missing 404, happy 200, head 200, method-POST 405 | clean |
| `POST /v1/bookings/{id}/balance` | customer | anon 401, wrong-role 403, bad-json 400, missing 404, method-GET 405, happy 409 balance_not_due | clean |
| `POST /v1/bookings/{id}/cancel` | customer | anon 401, wrong-role 403, bad-json 400, missing 404, method-GET 405, happy 402 payment_failed | clean |
| `GET /v1/bookings/{id}/cancel-preview` | customer | anon 401, wrong-role 403, missing 404, happy 200, head 200, method-POST 405 | clean |
| `POST /v1/bookings/{id}/cases` | customer | anon 401, wrong-role 403, bad-json 400, missing 400, method-GET 405, happy 400 invalid_case | clean |
| `POST /v1/bookings/{id}/coupon` | customer | anon 401, wrong-role 403, bad-json 400, missing 404, method-GET 405, happy 409 already_confirmed | clean |
| `POST /v1/bookings/{id}/deposit` | customer | anon 401, wrong-role 403, bad-json 400, missing 404, method-GET 405, happy 409 already_confirmed | clean |
| `PUT /v1/bookings/{id}/household` | customer | anon 401, wrong-role 403, bad-json 400, missing 404, method-GET 405, happy 200 | clean |
| `PUT /v1/bookings/{id}/notes` | customer | anon 401, wrong-role 403, bad-json 400, missing 404, method-GET 405, happy 200 | clean |
| `POST /v1/bookings/{id}/reschedule` | customer | anon 401, wrong-role 403, bad-json 400, missing 404, method-GET 405, happy 409 reschedule_closed | clean |
| `POST /v1/bookings/{id}/review` | customer | anon 401, wrong-role 403, bad-json 400, missing 404, method-GET 405, happy 409 not_completed | clean |
| `POST /v1/bookings/{id}/tip` | customer | anon 401, wrong-role 403, bad-json 400, missing 404, method-GET 405, happy 409 tip_unavailable | clean |
| `GET /v1/brand` | none | happy 200, head 200, method-POST 405 | clean |
| `GET /v1/brand/manifest/{app}` | none | happy 200, head 200, method-POST 405 | clean |
| `GET /v1/chat/threads` | any | anon 401, happy 200, head 200, method-PUT 405 | clean |
| `POST /v1/chat/threads` | any | anon 401, bad-json 400, happy 200 | clean |
| `GET /v1/chat/threads/{id}/messages` | any | anon 401, missing 404, happy 200, head 200, method-PUT 405 | clean |
| `POST /v1/chat/threads/{id}/messages` | any | anon 401, bad-json 400, missing 404, happy 200 | clean |
| `POST /v1/chat/threads/{id}/read` | any | anon 401, missing 404, method-GET 405, happy 200 | clean |
| `GET /v1/checkouts` | customer | anon 401, wrong-role 403, happy 200, head 200, method-PUT 405 | clean |
| `POST /v1/checkouts` | customer | anon 401, wrong-role 403, bad-json 400, happy 400 invalid_payment_method | clean |
| `POST /v1/checkouts/{id}/confirm` | customer | anon 401, wrong-role 403, bad-json 400, missing 404, method-GET 405, happy 400 payment_not_for_checkout | clean |
| `PUT /v1/checkouts/{id}/tax-invoice` | customer | anon 401, wrong-role 403, bad-json 400, missing 404, method-GET 405, happy 409 checkout_not_open | clean |
| `POST /v1/checkouts/{id}/toss-confirm` | none | bad-json 400, missing 404, method-GET 405, happy 400 amount_mismatch | clean |
| `POST /v1/client-errors` | none | bad-json 400, method-GET 405, happy 204 | clean |
| `GET /v1/config` | none | happy 200, head 200, method-POST 405 | clean |
| `GET /v1/content` | none | happy 200, head 200, method-POST 405 | clean |
| `POST /v1/events` | none | bad-json 400, method-GET 405, happy 422 invalid_body | clean |
| `GET /v1/features` | none | happy 200, head 200, method-POST 405 | clean |
| `GET /v1/feed` | none | happy 200, head 200, method-POST 405 | clean |
| `GET /v1/files/{name}` | none | happy 403 forbidden, head 403, method-POST 405 | clean |
| `DELETE /v1/me` | customer | anon 401, wrong-role 403, method-POST 405, happy 503 billing_key_delete_failed | clean |
| `GET /v1/me` | customer | anon 401, wrong-role 403, happy 200, head 200 | clean |
| `PATCH /v1/me` | customer | anon 401, wrong-role 403, bad-json 400, happy 200 | clean |
| `GET /v1/me/addresses` | customer | anon 401, wrong-role 403, happy 200, head 200, method-PUT 405 | clean |
| `POST /v1/me/addresses` | customer | anon 401, wrong-role 403, bad-json 400, happy 200 | clean |
| `DELETE /v1/me/addresses/{id}` | customer | anon 401, wrong-role 403, missing 404, method-GET 405, happy 200 | clean |
| `PUT /v1/me/addresses/{id}` | customer | anon 401, wrong-role 403, bad-json 400, missing 404, happy 200 | clean |
| `GET /v1/me/consents` | customer | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `PUT /v1/me/consents` | customer | anon 401, wrong-role 403, bad-json 400, happy 400 required_consent | clean |
| `GET /v1/me/coupons` | customer | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `GET /v1/me/export` | customer | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `GET /v1/me/feed` | customer | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `GET /v1/me/notifications` | any | anon 401, happy 200, head 200, method-POST 405 | clean |
| `POST /v1/me/notifications/read` | any | anon 401, method-GET 405, happy 200 | clean |
| `GET /v1/me/payment-methods` | customer | anon 401, wrong-role 403, happy 200, head 200, method-PUT 405 | clean |
| `POST /v1/me/payment-methods` | customer | anon 401, wrong-role 403, bad-json 400, happy 400 invalid_payment_method | clean |
| `GET /v1/me/payment-methods/setup` | customer | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `DELETE /v1/me/payment-methods/{id}` | customer | anon 401, wrong-role 403, missing 200, method-GET 405, happy 503 billing_key_delete_failed | clean |
| `POST /v1/me/phone` | customer | anon 401, wrong-role 403, bad-json 400, method-GET 405, happy 400 otp_invalid | clean |
| `GET /v1/me/points` | customer | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `GET /v1/me/points/ledger` | customer | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `DELETE /v1/me/push-token` | any | anon 401, bad-json 400, method-GET 405, happy 200 | clean |
| `POST /v1/me/push-token` | any | anon 401, bad-json 400, happy 400 invalid_push_token | clean |
| `GET /v1/me/referral` | customer | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `POST /v1/me/referral/claim` | customer | anon 401, wrong-role 403, bad-json 400, method-GET 405, happy 400 invalid_referral_code | clean |
| `GET /v1/member/jobs` | member | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `GET /v1/member/jobs/{id}` | member | anon 401, wrong-role 403, missing 404, happy 200, head 200, method-POST 405 | clean |
| `POST /v1/member/jobs/{id}/check-in` | member | anon 401, wrong-role 403, missing 404, method-GET 405, happy 409 not_visit_day | clean |
| `POST /v1/member/jobs/{id}/check-out` | member | anon 401, wrong-role 403, missing 404, method-GET 405, happy 409 not_visit_day | clean |
| `POST /v1/member/jobs/{id}/complete` | member | anon 401, wrong-role 403, bad-json 400, missing 404, method-GET 405, happy 400 completion_incomplete | clean |
| `GET /v1/member/me` | member | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `GET /v1/openapi.json` | admin | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `GET /v1/partner/earnings` | pro | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `GET /v1/partner/export` | pro | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `GET /v1/partner/jobs` | pro | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `GET /v1/partner/jobs/{id}` | pro | anon 401, wrong-role 403, missing 404, happy 200, head 200, method-POST 405 | clean |
| `POST /v1/partner/jobs/{id}/accept` | pro | anon 401, wrong-role 403, missing 404, method-GET 405, happy 404 not_found | clean |
| `POST /v1/partner/jobs/{id}/assign` | pro | anon 401, wrong-role 403, bad-json 400, missing 404, method-GET 405, happy 200 | clean |
| `POST /v1/partner/jobs/{id}/cases` | pro | anon 401, wrong-role 403, bad-json 400, missing 400, method-GET 405, happy 400 invalid_case | clean |
| `POST /v1/partner/jobs/{id}/check-in` | pro | anon 401, wrong-role 403, missing 404, method-GET 405, happy 409 not_visit_day | clean |
| `POST /v1/partner/jobs/{id}/check-out` | pro | anon 401, wrong-role 403, missing 404, method-GET 405, happy 409 not_visit_day | clean |
| `POST /v1/partner/jobs/{id}/complete` | pro | anon 401, wrong-role 403, bad-json 400, missing 404, method-GET 405, happy 400 completion_incomplete | clean |
| `GET /v1/partner/jobs/{id}/entry-code` | pro | anon 401, wrong-role 403, missing 404, happy 409 entry_code_not_today, head 409, method-POST 405 | clean |
| `PUT /v1/partner/jobs/{id}/memo` | pro | anon 401, wrong-role 403, bad-json 400, missing 404, method-GET 405, happy 200 | clean |
| `DELETE /v1/partner/jobs/{id}/quote` | pro | anon 401, wrong-role 403, missing 409, method-GET 405, happy 409 quote_locked | clean |
| `POST /v1/partner/jobs/{id}/quote` | pro | anon 401, wrong-role 403, bad-json 400, missing 409, happy 409 request_closed | clean |
| `PUT /v1/partner/jobs/{id}/quote` | pro | anon 401, wrong-role 403, bad-json 400, missing 409, happy 409 quote_locked | clean |
| `POST /v1/partner/jobs/{id}/reschedule` | pro | anon 401, wrong-role 403, bad-json 400, missing 404, method-GET 405, happy 404 not_found | clean |
| `DELETE /v1/partner/me` | pro | anon 401, wrong-role 403, method-POST 405, happy 409 has_active_jobs | clean |
| `GET /v1/partner/me` | pro | anon 401, wrong-role 403, happy 200, head 200 | clean |
| `PATCH /v1/partner/me` | pro | anon 401, wrong-role 403, bad-json 400, happy 200 | clean |
| `POST /v1/partner/me/phone` | pro | anon 401, wrong-role 403, bad-json 400, method-GET 405, happy 400 otp_invalid | clean |
| `GET /v1/partner/payout-account` | pro | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `PUT /v1/partner/payout-account` | pro | anon 401, wrong-role 403, bad-json 400, happy 400 invalid_account | clean |
| `GET /v1/partner/prefs` | pro | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `PUT /v1/partner/prefs` | pro | anon 401, wrong-role 403, bad-json 400, happy 200 | clean |
| `GET /v1/partner/quality` | pro | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `GET /v1/partner/quotes` | pro | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `GET /v1/partner/reviews` | pro | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `GET /v1/partner/schedule` | pro | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `GET /v1/partner/settlements` | pro | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `GET /v1/partner/subscriptions` | pro | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `GET /v1/partner/team` | pro | anon 401, wrong-role 403, happy 200, head 200, method-PUT 405 | clean |
| `POST /v1/partner/team` | pro | anon 401, wrong-role 403, bad-json 400, happy 200 | clean |
| `DELETE /v1/partner/team/{id}` | pro | anon 401, wrong-role 403, missing 404, method-GET 405, happy 404 not_found | clean |
| `GET /v1/partner/threads` | pro | anon 401, wrong-role 403, happy 200, head 200, method-POST 405 | clean |
| `GET /v1/payments/methods` | none | happy 200, head 200, method-POST 405 | clean |
| `GET /v1/policy/cancellation` | none | happy 200, head 200, method-POST 405 | clean |
| `GET /v1/policy/subscription` | none | happy 200, head 200, method-POST 405 | clean |
| `GET /v1/public/offers` | none | happy 200, head 200, method-POST 405 | clean |
| `GET /v1/public/proof` | none | happy 200, head 200, method-POST 405 | clean |
| `GET /v1/public/reviews` | none | happy 200, head 200, method-POST 405 | clean |
| `GET /v1/public/seller-info` | none | happy 200, head 200, method-POST 405 | clean |
| `POST /v1/quote/estimate` | none | bad-json 400, method-GET 405, happy 200 | clean |
| `POST /v1/realtime/ticket` | any | anon 401, method-GET 405, happy 200 | clean |
| `POST /v1/reviews/{booking_id}/report` | customer | anon 401, wrong-role 403, bad-json 400, missing 400, method-GET 405, happy 400 invalid_report | clean |
| `GET /v1/service-groups` | none | happy 200, head 200, method-POST 405 | clean |
| `GET /v1/services` | none | happy 200, head 200, method-POST 405 | clean |
| `GET /v1/setup` | none | happy 200, head 200, method-POST 405 | clean |
| `POST /v1/setup/admin` | none | bad-json 400, method-GET 405, happy 409 already_set_up | clean |
| `GET /v1/slots` | none | happy 200, head 200, method-POST 405 | clean |
| `GET /v1/subscriptions` | customer | anon 401, wrong-role 403, happy 200, head 200, method-PUT 405 | clean |
| `POST /v1/subscriptions` | customer | anon 401, wrong-role 403, bad-json 400, happy 422 invalid_slot | clean |
| `GET /v1/subscriptions/{id}` | customer | anon 401, wrong-role 403, missing 404, happy 404 not_found, head 404, method-POST 405 | clean |
| `POST /v1/subscriptions/{id}/cancel` | customer | anon 401, wrong-role 403, missing 404, method-GET 405, happy 404 not_found | clean |
| `POST /v1/subscriptions/{id}/pause` | customer | anon 401, wrong-role 403, missing 404, method-GET 405, happy 404 not_found | clean |
| `POST /v1/subscriptions/{id}/resume` | customer | anon 401, wrong-role 403, bad-json 400, missing 404, method-GET 405, happy 404 not_found | clean |
| `POST /v1/subscriptions/{id}/visits/{visit}/reschedule` | customer | anon 401, wrong-role 403, bad-json 400, missing 404, method-GET 405, happy 404 not_found | clean |
| `POST /v1/subscriptions/{id}/visits/{visit}/skip` | customer | anon 401, wrong-role 403, bad-json 400, missing 404, method-GET 405, happy 404 not_found | clean |
| `POST /v1/uploads` | any | anon 401, method-GET 405, happy 400 bad_request | clean |
| `GET /v1/waitlist` | customer | anon 401, wrong-role 403, happy 200, head 200, method-PUT 405 | clean |
| `POST /v1/waitlist` | customer | anon 401, wrong-role 403, bad-json 400, happy 400 consultation_required | clean |
| `DELETE /v1/waitlist/{id}` | customer | anon 401, wrong-role 403, missing 404, method-GET 405, happy 404 not_found | clean |
| `POST /v1/waitlist/{id}/accept` | customer | anon 401, wrong-role 403, bad-json 400, missing 404, method-GET 405, happy 404 not_found | clean |
| `POST /v1/webhooks/toss` | none | method-GET 405, happy 503 provider_not_configured | clean |
| `POST /v1/webhooks/tosspayments` | none | method-GET 405, happy 503 provider_not_configured | clean |
| `GET /v1/ws` | none | happy 400 bad_request, head 405, method-POST 405 | clean |
| `GET /{file}` | none | happy 404 not_found, head 404, method-POST 405 | clean |
