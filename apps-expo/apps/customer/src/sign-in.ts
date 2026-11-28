import type { useRouter } from 'expo-router';

import type { Session } from '@uzipsa/api';

type Router = ReturnType<typeof useRouter>;

export type SignInReason = 'generic' | 'quote' | 'book' | 'chat' | 'account';

let pending: ((signedIn: boolean) => void) | null = null;

/**
 * Guests browse freely; a protected action calls this. It opens the sign-in sheet and resolves true once signed in,
 * so the caller carries on with what the guest had entered (state stays in the screen underneath).
 */
export function requireSignIn(router: Router, session: Session, reason: SignInReason = 'generic'): Promise<boolean> {
  if (session.snapshot().signedIn) return Promise.resolve(true);
  pending?.(false);
  return new Promise((resolve) => {
    pending = resolve;
    router.push({ pathname: '/sign-in', params: { reason } });
  });
}

/** Called by the sign-in sheet when it closes. */
export function finishSignIn(signedIn: boolean) {
  const resolve = pending;
  pending = null;
  resolve?.(signedIn);
}
