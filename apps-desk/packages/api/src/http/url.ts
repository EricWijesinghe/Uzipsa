// 비어 있는 값(undefined · null · 빈 글자)은 보내지 않는다 — 서버는 빠진 조건을 "거르지 않음"으로 읽는다.
function appendQuery(search: URLSearchParams, key: string, value: unknown): void {
  if (value === undefined || value === null || value === '') {
    return;
  }
  if (typeof value === 'string') {
    search.append(key, value);
    return;
  }
  if (typeof value === 'number' || typeof value === 'boolean') {
    search.append(key, String(value));
    return;
  }
  throw new TypeError(`쿼리에 넣을 수 없는 값이다: ${key}`);
}

export function buildUrl(baseUrl: string, path: string, query?: object): string {
  const search = new URLSearchParams();
  for (const [key, value] of Object.entries(query ?? {})) {
    appendQuery(search, key, value);
  }
  const queryText = search.toString();
  const origin = baseUrl.replace(/\/+$/, '');
  return queryText === '' ? `${origin}${path}` : `${origin}${path}?${queryText}`;
}
