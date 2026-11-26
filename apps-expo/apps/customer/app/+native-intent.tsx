/**
 * The card app's return (`uzipsapay://…`, src/paylinks.ts) only brings the app back to the front: the payment screen
 * stays where it is instead of the router opening a page for that address. A cold start from it opens home, where a
 * payment left unconfirmed is checked (src/pending.ts). Every other link (`uzipsa://booking/…`) opens as usual.
 */
export function redirectSystemPath({ path, initial }: { path: string; initial: boolean }): string | null {
  if (/^uzipsapay:/i.test(path)) return initial ? '/' : null;
  return path;
}
