export type Josa = '을를' | '이가' | '은는' | '과와' | '으로';

const HANGUL_FIRST = 0xac00;
const HANGUL_LAST = 0xd7a3;
const RIEUL = 8;

const FORMS: Record<Exclude<Josa, '으로'>, readonly [string, string]> = {
  을를: ['을', '를'],
  이가: ['이', '가'],
  은는: ['은', '는'],
  과와: ['과', '와'],
};

// 숫자로 끝나면 읽는 소리(영 일 이 삼 사 오 육 칠 팔 구)의 받침을 따른다. "자리 1을", "자리 4를", "자리 7로".
const DIGIT_SOUNDS = '영일이삼사오육칠팔구';

// 마지막 글자의 받침 번호. 한글도 숫자도 아니면 받침이 없는 것으로 본다.
function finalConsonant(word: string): number {
  const last = word.slice(-1);
  const sound = /^\d$/.test(last) ? DIGIT_SOUNDS.charAt(Number(last)) : last;
  const code = sound.codePointAt(0);
  if (code === undefined || code < HANGUL_FIRST || code > HANGUL_LAST) {
    return 0;
  }
  return (code - HANGUL_FIRST) % 28;
}

// 받침에 맞는 조사를 붙인다. withJosa('이상담', '으로') → '이상담으로', withJosa('새로움', '을를') → '새로움을'.
export function withJosa(word: string, josa: Josa): string {
  const final = finalConsonant(word);
  if (josa === '으로') {
    // ㄹ 받침 뒤에는 '으로'가 아니라 '로'다(서울로).
    return `${word}${final === 0 || final === RIEUL ? '로' : '으로'}`;
  }
  const [withFinal, withoutFinal] = FORMS[josa];
  return `${word}${final === 0 ? withoutFinal : withFinal}`;
}
