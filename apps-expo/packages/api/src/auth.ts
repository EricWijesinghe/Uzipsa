import { z } from 'zod';

import { unwrap, type Api } from './client';
import { ApiError, isApiError } from './errors';
import {
  loginPasskeyOptions,
  parseChallenge,
  passkeyAssertion,
  postJson,
  type MfaChallenge,
  type MfaProof,
} from './mfa';
import { COOKIE_REFRESH, parseTokens } from './session';

/** Policy version the signup consents name. Must match the server's CONSENT_VERSION: bump both together. */
export const SIGNUP_CONSENT_VERSION = '2026-11-17';

/** Asked at signup, in display order. Terms and privacy open an account; push abroad and marketing are optional. */
export const SIGNUP_CONSENT_KINDS = ['terms', 'privacy', 'overseas_transfer', 'marketing'] as const;
export type ConsentKind = (typeof SIGNUP_CONSENT_KINDS)[number];
export const SIGNUP_REQUIRED: readonly ConsentKind[] = ['terms', 'privacy'];

export const requiredAgreed = (granted: Partial<Record<ConsentKind, boolean>>) =>
  SIGNUP_REQUIRED.every((k) => granted[k] === true);

export const consentPayload = (granted: Partial<Record<ConsentKind, boolean>>) =>
  SIGNUP_CONSENT_KINDS.map((kind) => ({ kind, granted: granted[kind] ?? false, version: SIGNUP_CONSENT_VERSION }));

/** Sends a sign-in code by SMS. Returns the code itself only on a development server. */
export async function requestOtp(api: Api, phone: string, locale?: string): Promise<string | null> {
  const r = await unwrap<{ dev_code?: string } | undefined>(
    api.client.POST('/v1/auth/otp', { body: { phone, ...(locale ? { locale } : {}) } }),
  );
  return r?.dev_code ?? null;
}

/** Exchanges the code for tokens and stores them. True for a brand-new account (ask for a name next). */
export async function verifyOtp(
  api: Api,
  input: { phone: string; code: string; consents: ReturnType<typeof consentPayload> },
): Promise<boolean> {
  const tokens = parseTokens(
    await unwrap(api.client.POST('/v1/auth/verify', { body: { ...input, audience: 'customer', attribution: null } })),
    200,
  );
  await api.session.save(tokens);
  return tokens.is_new ?? false;
}

/**
 * A temporary password signed in, or (M10.3) the password was found in a breach: the account sets its own first. Keep
 * the token in memory only.
 */
export interface PasswordChange {
  changeToken: string;
  breached: boolean;
}

const passwordChangeSchema = z.object({
  password_change_required: z.literal(true),
  change_token: z.string().min(1),
  reason: z.string().optional(),
});

const passwordChange = (body: unknown): PasswordChange | null => {
  const c = passwordChangeSchema.safeParse(body);
  return c.success ? { changeToken: c.data.change_token, breached: c.data.reason === 'breached' } : null;
};

/**
 * Staff sign-in with the password. Null when signed in; otherwise the second step the server asks for (a factor, the
 * authenticator set-up the developer made mandatory for admins, or a new password after a temporary one).
 */
export async function staffLogin(
  api: Api,
  email: string,
  password: string,
): Promise<MfaChallenge | PasswordChange | null> {
  const body = await postJson(api, '/v1/auth/staff/login', { email, password }, api.tokenHeaders());
  const change = passwordChange(body);
  if (change) return change;
  const challenge = parseChallenge(body);
  if (challenge) return challenge;
  await api.session.save(api.parseTokens(body, 200));
  return null;
}

const stepUpAnswer = z.object({
  stepup_token: z.string().min(1),
  valid_minutes: z.number().positive().optional(),
});

/**
 * Finishes a sign-in with an authenticator code, a recovery code or a passkey assertion. A recovery code also brings a
 * step-up for the account's own sign-in factors, so a lost authenticator can be replaced right away. A password found in
 * a breach answers a new-password step instead of the session.
 */
export async function staffLoginVerify(api: Api, mfaToken: string, proof: MfaProof): Promise<PasswordChange | null> {
  const body = await postJson(
    api,
    '/v1/auth/staff/login/verify',
    { mfa_token: mfaToken, ...proof },
    api.tokenHeaders(),
  );
  const change = passwordChange(body);
  if (change) return change;
  await api.session.save(api.parseTokens(body, 200));
  const stepUp = stepUpAnswer.safeParse(body);
  if (stepUp.success) api.setStepUp(stepUp.data.stepup_token, stepUp.data.valid_minutes ?? 5);
  return null;
}

/** Finishes a sign-in with a passkey on this browser. */
export async function staffLoginPasskey(api: Api, mfaToken: string): Promise<PasswordChange | null> {
  const options = await loginPasskeyOptions(api, mfaToken);
  return staffLoginVerify(api, mfaToken, { passkey: await passkeyAssertion(options) });
}

/**
 * Finishes the mandatory set-up with the first authenticator code. The session is kept back until `finish`, so the
 * screen can show the recovery codes once before it moves on.
 */
export async function staffLoginTotpEnrol(
  api: Api,
  mfaToken: string,
  code: string,
): Promise<{ codes: string[]; finish: () => Promise<void> }> {
  const body = await postJson(
    api,
    '/v1/auth/staff/login/totp-enrol',
    { mfa_token: mfaToken, code },
    api.tokenHeaders(),
  );
  const tokens = api.parseTokens(body, 200);
  const codes = z.object({ recovery_codes: z.array(z.string()) }).safeParse(body).data?.recovery_codes ?? [];
  return {
    codes,
    finish: async () => {
      await api.session.save(tokens);
    },
  };
}

/**
 * Proves the caller again for sensitive actions: `POST /auth/staff/step-up` with the password (a string), or with the
 * second factor once the account has one, answers a short-lived token that the client then sends as `X-Step-Up`
 * until it expires.
 */
export async function staffStepUp(
  api: Api,
  proof: string | Exclude<MfaProof, { recovery_code: string }>,
): Promise<void> {
  const res = await api.request('/v1/auth/staff/step-up', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(typeof proof === 'string' ? { password: proof } : proof),
  });
  const body: unknown = await res.json().catch(() => undefined);
  if (!res.ok) throw ApiError.from(res.status, body);
  const answer = stepUpAnswer.safeParse(body);
  if (!answer.success) throw new ApiError(res.status, 'bad_response');
  api.setStepUp(answer.data.stepup_token, answer.data.valid_minutes ?? 5);
}

/** Step-up with a passkey on this browser. */
export async function staffStepUpPasskey(api: Api): Promise<void> {
  const options = (await postJson(api, '/v1/auth/staff/step-up/passkey-options')) as Parameters<
    typeof passkeyAssertion
  >[0];
  await staffStepUp(api, { passkey: await passkeyAssertion(options) });
}

/**
 * Runs a sensitive staff call. When the server answers 403 `stepup_required`, `confirmPassword` asks for the password
 * and runs `staffStepUp` (false = cancelled, which rethrows), then the call runs once more.
 */
export async function withStepUp<T>(action: () => Promise<T>, confirmPassword: () => Promise<boolean>): Promise<T> {
  try {
    return await action();
  } catch (e) {
    if (!isApiError(e, 'stepup_required') || !(await confirmPassword())) throw e;
    return action();
  }
}

/**
 * Clears locally first, then tells the server (best effort: the local sign-out stands either way). Runs under the
 * refresh lock and reads the stored token there, so it never sends a token a refresh in this or another tab has
 * already rotated (the server would take that as token theft).
 */
export async function logout(api: Api): Promise<void> {
  api.clearStepUp();
  const refreshToken = await api.exclusive(async () => {
    await api.session.restore();
    const token = api.session.refreshToken;
    await api.session.clear();
    return token;
  });
  if (!refreshToken) return;
  // The web console's refresh token is an HttpOnly cookie: the server reads it and clears it.
  const cookie = refreshToken === COOKIE_REFRESH;
  try {
    // The spec does not list this body yet (spec gap, plan §4.1).
    await api.request('/v1/auth/logout', {
      method: 'POST',
      headers: cookie ? api.tokenHeaders() : { 'Content-Type': 'application/json', ...api.tokenHeaders() },
      body: cookie ? undefined : JSON.stringify({ refresh_token: refreshToken }),
    });
  } catch {
    // offline: the token expires on the server by itself
  }
}
