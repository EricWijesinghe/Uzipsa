// What the payment WebView does with each navigation (ported from the Flutter pay_webview.dart, same test cases).

/** Return scheme for ISP and app-card apps (Toss `card.appScheme`); registered in app.config.ts. */
export const PAY_APP_SCHEME = 'uzipsapay://';

/** Where the hosted page ends: `/pay/done.html?…` (a `code` there means failed or cancelled). */
export const DONE_PATH = '/pay/done.html';

/** Codes Toss puts on the redirect when the customer backs out (older pages used the others). */
const CANCEL_CODES = new Set(['PAY_PROCESS_CANCELED', 'USER_CANCEL', 'FAILURE_TYPE_USER_CANCEL']);

export type PayOutcome = { kind: 'approved'; paymentId: string } | { kind: 'failed'; code: string } | null;

/**
 * Reads the redirect to done.html; null when the customer cancelled. Approved only means "ask the server": the payment
 * id is always the checkout id, and the server's confirm asks Toss for the real status and amount.
 */
export function outcomeFromRedirect(url: string, checkoutId: string): PayOutcome {
  const code = new URL(url).searchParams.get('code');
  if (!code) return { kind: 'approved', paymentId: checkoutId };
  if (CANCEL_CODES.has(code)) return null;
  return { kind: 'failed', code: 'payment_failed' };
}

/** True for the hosted page's last stop on our own server. */
export function isDoneUrl(url: string, apiBase: string): boolean {
  return url.startsWith(`${apiBase}${DONE_PATH}`);
}

const SCHEME = /^[A-Za-z][A-Za-z0-9+.-]*:/;
const ANDROID_PACKAGE = /^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z][A-Za-z0-9_]*)+$/;
const WEB_SCHEMES = new Set(['http', 'https', 'about', 'data', 'blob', 'javascript']);

/**
 * Schemes a payment page may never hand to the OS: this app's own links (they would drive the router mid-payment),
 * local files and content, and calls or messages. Card apps use their own schemes, which differ per card company and
 * platform, so the rest is allowed rather than listed (an allowlist of the iOS schemes would break Android card apps).
 */
const BLOCKED_SCHEMES = new Set(['uzipsa', 'uzipsapay', 'file', 'content', 'tel', 'sms', 'smsto', 'mms', 'mailto']);

const schemeOf = (url: string) => SCHEME.exec(url)?.[0].slice(0, -1).toLowerCase() ?? null;

/** True for a target the OS may open: an app link with a scheme that is not blocked. */
const openable = (url: string) => {
  const scheme = schemeOf(url);
  return scheme !== null && scheme !== 'intent' && !BLOCKED_SCHEMES.has(scheme) && !WEB_SCHEMES.has(scheme);
};

/** True for a URL the WebView itself loads; anything else goes to the OS (card apps, wallets, the store). */
export function isWebUrl(url: string): boolean {
  const m = SCHEME.exec(url);
  return !m || WEB_SCHEMES.has(m[0].slice(0, -1).toLowerCase());
}

/** The intent's percent-encoded `S.browser_fallback_url`, kept only when it is https or market. */
function fallbackOf(raw: string | undefined): string | null {
  if (raw === undefined) return null;
  try {
    const url = decodeURIComponent(raw);
    return url.startsWith('https://') || url.startsWith('market://') ? url : null;
  } catch {
    return null; // malformed percent-encoding
  }
}

/**
 * What to open for a non-web navigation, in order; the first that opens wins. Blocked schemes are dropped. App links (`ispmobile://TID=…`) go as
 * they are (some card apps read the host's case). Android `intent:` links become the app link, then the https
 * fallback, then the app's Play Store page. Empty when nothing can be opened.
 */
export function appLinkTargets(url: string): string[] {
  const hash = url.indexOf('#Intent;');
  if (!url.startsWith('intent:') || hash < 0) return openable(url) ? [url] : [];
  const params: Record<string, string> = {};
  for (const part of url.slice(hash + 8).split(';')) {
    const eq = part.indexOf('=');
    if (eq > 0) params[part.slice(0, eq)] = part.slice(eq + 1);
  }
  const body = url.slice('intent:'.length, hash);
  const app = params.scheme ? `${params.scheme}:${body}` : body;
  const fallback = fallbackOf(params['S.browser_fallback_url']);
  const pkg = params.package;
  return [
    ...(openable(app) ? [app] : []),
    ...(fallback ? [fallback] : []),
    ...(pkg && ANDROID_PACKAGE.test(pkg) ? [`market://details?id=${pkg}`] : []),
  ];
}

/** Tries each target until one opens. False when none did (the app is not installed and there is no fallback). */
export async function openFirst(targets: readonly string[], open: (url: string) => Promise<unknown>): Promise<boolean> {
  for (const target of targets) {
    try {
      await open(target);
      return true;
    } catch {
      // not installed: try the next one
    }
  }
  return false;
}
