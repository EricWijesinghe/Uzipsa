const WORD_JOINER = '⁠';
const HANGUL_PAIR = /([가-힣])(?=[가-힣])/g;

/**
 * Korean breaks between words, not inside them (CSS `word-break: keep-all`). Native text has no such option,
 * so a word joiner goes between Hangul syllables; the web build uses the CSS rule instead.
 */
export const keepAll = (s: string) => s.replace(HANGUL_PAIR, `$1${WORD_JOINER}`);
