import { isApiError } from '../http/api-error';

import { ERROR_MESSAGES, isErrorCode } from './messages';

import type { ApiError, ApiErrorKind } from '../http/api-error';
import type { ErrorCode } from './messages';

// 서버가 코드를 주지 않은 실패에 보일 문구.
const KIND_MESSAGES: Record<ApiErrorKind, string> = {
  server: '요청을 처리하지 못했어요',
  http: '요청을 처리하지 못했어요',
  network: '연결하지 못했어요',
  timeout: '응답이 늦어요. 잠시 후 다시 해 주세요',
  'invalid-response': '받은 내용을 읽지 못했어요',
  'signed-out': '다시 로그인해 주세요',
};

const UNKNOWN_MESSAGE = '요청을 처리하지 못했어요';

function serverMessage(error: ApiError): string {
  // 입력 검증에 걸리면 겉 코드는 뭉뚱그린 것(INVALID_REQUEST)이고, 무엇이 틀렸는지는 안쪽 항목이 말한다.
  const first = error.validationErrors[0];
  if (first !== undefined) {
    return isErrorCode(first.code) ? ERROR_MESSAGES[first.code] : first.message;
  }
  if (isErrorCode(error.code)) {
    return ERROR_MESSAGES[error.code];
  }
  // 화면이 아직 모르는 새 코드다. 서버가 준 문구가 있으면 그것이라도 보인다.
  return error.serverMessage !== null && error.serverMessage !== ''
    ? error.serverMessage
    : KIND_MESSAGES.server;
}

// 무엇이 던져졌든 화면에 보일 한 줄로 바꾼다.
export function errorMessage(error: unknown): string {
  if (!isApiError(error)) {
    return UNKNOWN_MESSAGE;
  }
  return error.kind === 'server' ? serverMessage(error) : KIND_MESSAGES[error.kind];
}

// 화면이 코드로 갈라 처리할 때 쓴다(예: 승인 대기는 경고색, 비밀번호 칸에 빨간 줄).
// 입력 검증에 걸린 안쪽 코드도 함께 본다.
export function hasErrorCode(error: unknown, ...codes: readonly ErrorCode[]): boolean {
  if (!isApiError(error)) {
    return false;
  }
  const found: readonly (string | null)[] = [
    error.code,
    ...error.validationErrors.map((item) => item.code),
  ];
  return codes.some((code) => found.includes(code));
}
