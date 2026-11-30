// Staff sign-in factors (M1.2): the second sign-in step, TOTP and recovery codes, web passkeys, and the console's own
// factor settings. Factor changes answer 403 `stepup_required` like other sensitive calls: run them through `useStepUp`.

import { z } from 'zod';

import type { Api } from './client';
import { ApiError } from './errors';
import { call } from './http';

/** What the password sign-in asks next: a factor (`methods`), or a mandatory TOTP set-up (`enrol`). */
export interface MfaChallenge {
  mfaToken: string;
  methods: string[];
  enrol: boolean;
}

const challengeSchema = z.object({
  mfa_required: z.literal(true),
  mfa_token: z.string().min(1),
  methods: z.array(z.string()),
  enrol: z.boolean(),
});

/** The challenge in a sign-in answer, or null when the answer is something else (tokens). */
export function parseChallenge(body: unknown): MfaChallenge | null {
  const r = challengeSchema.safeParse(body);
  return r.success ? { mfaToken: r.data.mfa_token, methods: r.data.methods, enrol: r.data.enrol } : null;
}

/** A passkey assertion, every binary field base64url (server: StaffMfa.PasskeyProof). */
export interface PasskeyProof {
  challenge_id: string;
  credential_id: string;
  client_data_json: string;
  authenticator_data: string;
  signature: string;
}

/** One proof of a factor. A recovery code finishes a sign-in only, never a step-up. */
export type MfaProof = { code: string } | { recovery_code: string } | { passkey: PasskeyProof };

export interface TotpSetup {
  secret: string;
  otpauth_uri: string;
}

export interface PasskeyInfo {
  id: string;
  name: string;
  host: string;
  created_at: string;
  last_used_at: string | null;
}

export interface MfaStatus {
  totp: boolean;
  passkeys: PasskeyInfo[];
  recovery_codes_left: number;
  methods: string[];
  /** A factor is mandatory for this account now (feature.staff_mfa on, admin role). */
  required: boolean;
  passkeys_allowed: boolean;
  enforced: boolean;
}

/** Answer of a server call made with the auth helpers: the JSON body, or an `ApiError`. */
export async function postJson(
  api: Api,
  path: string,
  body?: unknown,
  headers: Record<string, string> = {},
): Promise<unknown> {
  const res = await api.request(path, {
    method: 'POST',
    headers: body === undefined ? headers : { 'Content-Type': 'application/json', ...headers },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const data: unknown = await res.json().catch(() => undefined);
  if (!res.ok) throw ApiError.from(res.status, data);
  return data;
}

// ---- base64url <-> bytes (WebAuthn hands over ArrayBuffers) ----

export function b64urlToBytes(text: string) {
  const b64 = text.replace(/-/g, '+').replace(/_/g, '/');
  const bin = atob(b64 + '='.repeat((4 - (b64.length % 4)) % 4));
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i += 1) out[i] = bin.charCodeAt(i);
  return out;
}

export function bytesToB64url(data: ArrayBuffer | ArrayBufferView): string {
  const bytes =
    data instanceof ArrayBuffer ? new Uint8Array(data) : new Uint8Array(data.buffer, data.byteOffset, data.byteLength);
  let bin = '';
  for (const b of bytes) bin += String.fromCharCode(b);
  return btoa(bin).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

// ---- browser passkeys ----

interface CredentialsLike {
  get(o: unknown): Promise<unknown>;
  create(o: unknown): Promise<unknown>;
}

const credentials = (): CredentialsLike | null => {
  const nav = globalThis.navigator as { credentials?: CredentialsLike } | undefined;
  const pkc = (globalThis as { PublicKeyCredential?: unknown }).PublicKeyCredential;
  return typeof pkc === 'function' && nav?.credentials ? nav.credentials : null;
};

/** Web passkeys need a browser with WebAuthn (native passkeys come with the console store build, M5.1). */
export const passkeysSupported = () => credentials() !== null;

type Options = { challenge_id: string; public_key: Record<string, unknown> };
type Cred = { type: string; id: string; transports?: string[] };

const withBytes = (list: unknown) =>
  ((list as Cred[] | undefined) ?? []).map((c) => ({ ...c, id: b64urlToBytes(c.id) }));

interface AssertionLike {
  rawId: ArrayBuffer;
  response: { clientDataJSON: ArrayBuffer; authenticatorData: ArrayBuffer; signature: ArrayBuffer };
}

/** The user closing the prompt (or a timeout) is a cancel; anything else is a failure the user should see. */
const browserRefusal = (e: unknown) => {
  const name = (e as { name?: unknown } | null)?.name;
  return new ApiError(0, name === 'NotAllowedError' || name === 'AbortError' ? 'cancelled' : 'passkey_failed');
};

/** Asks the browser for an assertion over the server's options (sign-in or step-up). Cancelled = ApiError(0, 'cancelled'). */
export async function passkeyAssertion(options: Options): Promise<PasskeyProof> {
  const creds = credentials();
  if (!creds) throw new ApiError(0, 'passkey_unsupported');
  const pk = options.public_key;
  let cred: AssertionLike | null;
  try {
    cred = (await creds.get({
      publicKey: {
        ...pk,
        challenge: b64urlToBytes(String(pk.challenge)),
        allowCredentials: withBytes(pk.allowCredentials),
      },
    })) as AssertionLike | null;
  } catch (e) {
    throw browserRefusal(e);
  }
  if (!cred) throw new ApiError(0, 'cancelled');
  return {
    challenge_id: options.challenge_id,
    credential_id: bytesToB64url(cred.rawId),
    client_data_json: bytesToB64url(cred.response.clientDataJSON),
    authenticator_data: bytesToB64url(cred.response.authenticatorData),
    signature: bytesToB64url(cred.response.signature),
  };
}

interface AttestationLike {
  rawId: ArrayBuffer;
  response: {
    clientDataJSON: ArrayBuffer;
    getAuthenticatorData(): ArrayBuffer;
    getPublicKey(): ArrayBuffer | null;
    getPublicKeyAlgorithm(): number;
    getTransports?(): string[];
  };
}

async function createPasskey(options: Options, name: string) {
  const creds = credentials();
  if (!creds) throw new ApiError(0, 'passkey_unsupported');
  const pk = options.public_key;
  const user = pk.user as { id: string };
  let cred: AttestationLike | null;
  try {
    cred = (await creds.create({
      publicKey: {
        ...pk,
        challenge: b64urlToBytes(String(pk.challenge)),
        user: { ...user, id: b64urlToBytes(user.id) },
        excludeCredentials: withBytes(pk.excludeCredentials),
      },
    })) as AttestationLike | null;
  } catch {
    throw new ApiError(0, 'cancelled');
  }
  if (!cred) throw new ApiError(0, 'cancelled');
  const key = cred.response.getPublicKey();
  if (!key) throw new ApiError(0, 'passkey_unsupported');
  return {
    challenge_id: options.challenge_id,
    credential_id: bytesToB64url(cred.rawId),
    client_data_json: bytesToB64url(cred.response.clientDataJSON),
    authenticator_data: bytesToB64url(cred.response.getAuthenticatorData()),
    public_key: bytesToB64url(key),
    public_key_algorithm: cred.response.getPublicKeyAlgorithm(),
    transports: cred.response.getTransports?.() ?? [],
    name,
  };
}

const codesSchema = z.object({ recovery_codes: z.array(z.string()) });
const codesOf = (body: unknown) => codesSchema.safeParse(body).data?.recovery_codes ?? [];

// ---- the second sign-in step (no session yet: the sign-in token stands in) ----

export const loginPasskeyOptions = async (api: Api, mfaToken: string) =>
  (await postJson(api, '/v1/auth/staff/login/passkey-options', { mfa_token: mfaToken })) as Options;

export const loginTotpSetup = async (api: Api, mfaToken: string) =>
  (await postJson(api, '/v1/auth/staff/login/totp-setup', { mfa_token: mfaToken })) as TotpSetup;

// ---- own factors (console 보안 card) ----

export const mfaStatus = (api: Api) => call<MfaStatus>(api, 'GET', '/v1/admin/me/mfa');
export const totpSetup = (api: Api) => call<TotpSetup>(api, 'POST', '/v1/admin/me/mfa/totp/setup');
export const totpEnable = async (api: Api, code: string) =>
  codesOf(await call(api, 'POST', '/v1/admin/me/mfa/totp/enable', { body: { code } }));
export const totpDisable = (api: Api) => call(api, 'DELETE', '/v1/admin/me/mfa/totp');
export const renewRecoveryCodes = async (api: Api) =>
  codesOf(await call(api, 'POST', '/v1/admin/me/mfa/recovery-codes'));
export const removePasskey = (api: Api, passkeyId: string) =>
  call(api, 'DELETE', `/v1/admin/me/mfa/passkeys/${encodeURIComponent(passkeyId)}`);

/** Adds a passkey on this device: options (step-up), the browser prompt, then the save. Returns new recovery codes, if any. */
export async function addPasskey(api: Api, name: string): Promise<string[]> {
  const options = await call<Options>(api, 'POST', '/v1/admin/me/mfa/passkeys/options');
  const body = await createPasskey(options, name);
  return codesOf(await call(api, 'POST', '/v1/admin/me/mfa/passkeys', { body }));
}

/** Developer only: clears a staff member's factors and ends their sessions. */
export const resetStaffMfa = (api: Api, staffId: string) =>
  call(api, 'POST', `/v1/admin/staff/${encodeURIComponent(staffId)}/mfa/reset`);
