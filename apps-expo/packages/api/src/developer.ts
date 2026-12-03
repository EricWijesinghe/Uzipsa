// Developer-only calls (developer rank + step-up), imported only by apps/console/src/sections/dev. Not re-exported from
// index.ts, so the console's store apps, which stub that folder, never bundle these routes (scripts/check-console-bundles.mjs).

import type { Api } from './client';
import type { AdminFeatures } from './console';
import { call } from './http';
import type { Json } from './v1';

const id = encodeURIComponent;

/** A server switch (`feature.<name>`) on or off. */
export const setFeature = (api: Api, name: string, on: boolean) =>
  call<AdminFeatures>(api, 'PUT', `/v1/admin/features/${id(name)}`, { body: { on } });

/** M10.3 self-test: looks up the literal "password" at the breach service; `hit` lets `breach_check` go on. */
export const breachTest = (api: Api) =>
  call<{ hit: boolean; reachable: boolean }>(api, 'POST', '/v1/admin/access/breach-test');

/** M6.1 self-test: the web server serves the Expo customer export (shell and health page); `ok` lets `customer_web_expo` go on. */
export const customerWebCheck = (api: Api) =>
  call<{ ok: boolean; shell: boolean; health: boolean }>(api, 'POST', '/v1/admin/customer-web/check');

/** The team app's fixed-code login for store reviewers (`{phone, code, days?}`); 409 phone_in_use. */
export const putTeamReview = (api: Api, body: { phone: string; code: string; days?: number }) =>
  call<Json>(api, 'PUT', '/v1/admin/setup/team-review', { body });
/** The fixed code stops working and the demo crew's sessions end. */
export const deleteTeamReview = (api: Api) => call<Json>(api, 'DELETE', '/v1/admin/setup/team-review');

/** The staff and admin console apps' Play app-signing SHA-256 fingerprints: the only keys their passkeys trust. */
export interface ConsoleAppKeys {
  android_cert_sha256: string[];
}
export const consoleAppKeys = (api: Api) => call<ConsoleAppKeys>(api, 'GET', '/v1/admin/console-app-keys');
/** At most 4; 400 app_link_fingerprint or app_link_too_many_certs. */
export const putConsoleAppKeys = (api: Api, body: ConsoleAppKeys) =>
  call<ConsoleAppKeys>(api, 'PUT', '/v1/admin/console-app-keys', { body });
