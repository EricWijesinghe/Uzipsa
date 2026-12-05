// 영어 문구. 열쇠는 화면의 한국어 문구 그대로다. {0} {1} 은 값이 들어갈 자리다(한국어와 같은 번호를 쓴다).
// 한국어 문구를 새로 쓰면 en-*.ts 에도 넣는다 — 빠지면 strings.test.ts 가 알려 준다.
import { EN_CALLS } from './en-calls';
import { EN_ERRORS } from './en-errors';
import { EN_SETTINGS } from './en-settings';

export const EN: Readonly<Record<string, string>> = { ...EN_CALLS, ...EN_SETTINGS, ...EN_ERRORS };
