/** `uzipsa://pay/…` or `/pay/…`: the payment screens, which only the app itself opens (with a saved checkout). */
const PAY_SCREEN = /^(?:[a-z][a-z0-9+.-]*:\/\/|\/)*pay(?:[/?#]|$)/i;

/**
 * The card app's return (`uzipsapay://…`, src/paylinks.ts) only brings the app back to the front: the payment screen
 * stays where it is instead of the router opening a page for that address. A cold start from it opens home, where a
 * payment left unconfirmed is checked (src/pending.ts). A link from outside to a payment screen opens home too, so no
 * page or app can start a confirmation. Every other link (`uzipsa://booking/…`) opens as usual.
 */
export function redirectSystemPath({ path, initial }: { path: string; initial: boolean }): string | null {
  if (/^uzipsapay:/i.test(path)) return initial ? '/' : null;
  if (PAY_SCREEN.test(path)) return '/';
  return path;
}
