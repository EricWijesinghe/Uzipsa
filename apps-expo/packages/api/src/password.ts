/** The server's temporary-password alphabet (Passwords.generate): no 0/O, 1/l/I, so it reads aloud and types cleanly. */
export const PASSWORD_ALPHABET = 'ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789';
const GROUPS = 4;
const GROUP_CHARS = 4;
/** 224 = 4 × 56: bytes at or above it are dropped, so every character is equally likely (no modulo bias). */
const UNBIASED_LIMIT = Math.floor(256 / PASSWORD_ALPHABET.length) * PASSWORD_ALPHABET.length;

type RandomBytes = (n: number) => Uint8Array;

const webRandom = (): RandomBytes | null => {
  const c = (globalThis as { crypto?: { getRandomValues?: (a: Uint8Array) => Uint8Array } }).crypto;
  return c?.getRandomValues ? (n) => c.getRandomValues!(new Uint8Array(n)) : null;
};

/**
 * A suggested password for the "추천 비밀번호" button: 16 characters in groups of four (about 93 bits), the same shape
 * as a temporary one. Null without a secure random source; never Math.random for a password.
 * shortcut: WebCrypto only (the web console); a native build without it hides the button, add expo-crypto when it needs one.
 */
export function suggestPassword(random: RandomBytes | null = webRandom()): string | null {
  if (!random) return null;
  const out: string[] = [];
  while (out.length < GROUPS * GROUP_CHARS) {
    for (const b of random(32)) {
      if (b >= UNBIASED_LIMIT || out.length === GROUPS * GROUP_CHARS) continue;
      out.push(PASSWORD_ALPHABET[b % PASSWORD_ALPHABET.length]!);
    }
  }
  const groups = Array.from({ length: GROUPS }, (_, i) => out.slice(i * GROUP_CHARS, (i + 1) * GROUP_CHARS).join(''));
  return groups.join('-');
}
