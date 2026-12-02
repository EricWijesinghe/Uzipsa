// 우집사 서버의 JSON 은 snake_case 다(call_id). 화면의 모양(zod 스키마)은 상담 데스크 그대로 camelCase 다(callId).
// 서버와 화면 사이에서 키만 바꾼다. 값(글자 · 숫자)은 건드리지 않는다.

function isPlainObject(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function mapKeys(value: unknown, key: (name: string) => string): unknown {
  if (Array.isArray(value)) {
    return value.map((item) => mapKeys(item, key));
  }
  if (!isPlainObject(value)) {
    return value;
  }
  return Object.fromEntries(
    Object.entries(value).map(([name, item]) => [key(name), mapKeys(item, key)]),
  );
}

export function camelKey(name: string): string {
  return name.replace(/_([a-z0-9])/gu, (_, next: string) => next.toUpperCase());
}

// 숫자 앞에서는 끊지 않는다(number070 은 그대로). 서버(Jackson SNAKE_CASE)와 같은 규칙이다.
export function snakeKey(name: string): string {
  return name.replace(/[A-Z]/gu, (upper) => `_${upper.toLowerCase()}`);
}

export function camelKeys(value: unknown): unknown {
  return mapKeys(value, camelKey);
}

export function snakeKeys(value: unknown): unknown {
  return mapKeys(value, snakeKey);
}
