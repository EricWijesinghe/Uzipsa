import { z } from 'zod';

import { unwrap, type Api } from './client';
import { ApiError, isApiError } from './errors';
import { parseTokens } from './session';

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

/** Staff sign-in: email and password only (Uzipsa has no second factor). */
export async function staffLogin(api: Api, email: string, password: string): Promise<void> {
  const tokens = parseTokens(await unwrap(api.client.POST('/v1/auth/staff/login', { body: { email, password } })), 200);
  await api.session.save(tokens);
}

const stepUpAnswer = z.object({
  stepup_token: z.string().min(1),
  valid_minutes: z.number().positive().optional(),
});

/**
 * Re-enters the password for sensitive actions: `POST /auth/staff/step-up {password}` answers a short-lived token
 * that the client then sends as `X-Step-Up` until it expires.
 */
export async function staffStepUp(api: Api, password: string): Promise<void> {
  const res = await api.request('/v1/auth/staff/step-up', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ password }),
  });
  const body: unknown = await res.json().catch(() => undefined);
  if (!res.ok) throw ApiError.from(res.status, body);
  const answer = stepUpAnswer.safeParse(body);
  if (!answer.success) throw new ApiError(res.status, 'bad_response');
  api.setStepUp(answer.data.stepup_token, answer.data.valid_minutes ?? 5);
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
  try {
    // The spec does not list this body yet (spec gap, plan §4.1).
    await api.request('/v1/auth/logout', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ refresh_token: refreshToken }),
    });
  } catch {
    // offline: the token expires on the server by itself
  }
}
