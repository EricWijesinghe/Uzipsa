import { unwrap, type Api } from './client';
import { ApiError, isApiError } from './errors';
import type { TokenSet } from './session';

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
  const tokens = await unwrap<TokenSet>(
    api.client.POST('/v1/auth/verify', { body: { ...input, audience: 'customer', attribution: null } }),
  );
  await api.session.save(tokens);
  return tokens.is_new ?? false;
}

/** Staff sign-in: email and password only (Uzipsa has no second factor). */
export async function staffLogin(api: Api, email: string, password: string): Promise<void> {
  const tokens = await unwrap<TokenSet>(api.client.POST('/v1/auth/staff/login', { body: { email, password } }));
  await api.session.save(tokens);
}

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
  const { stepup_token, valid_minutes } = (body ?? {}) as { stepup_token?: unknown; valid_minutes?: unknown };
  if (typeof stepup_token !== 'string' || stepup_token === '') throw new ApiError(res.status, 'bad_response');
  api.setStepUp(stepup_token, typeof valid_minutes === 'number' && valid_minutes > 0 ? valid_minutes : 5);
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

/** Clears locally first, then tells the server (best effort: the local sign-out stands either way). */
export async function logout(api: Api): Promise<void> {
  const refreshToken = api.session.refreshToken;
  api.clearStepUp();
  await api.session.clear();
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
