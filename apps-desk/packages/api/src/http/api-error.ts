export type ApiErrorKind =
  // 서버가 오류 봉투로 답했다. code 가 있다.
  | 'server'
  // 봉투가 아닌 오류 응답이다(앞단 프록시의 502, 허용하지 않은 출처의 403 등). status 만 있다.
  | 'http'
  | 'network'
  | 'timeout'
  // 성공 응답인데 약속한 모양이 아니다. 서버와 화면의 타입이 어긋난 것이다.
  | 'invalid-response'
  // 로그인하지 않았거나 세션이 끝났다. 서버에 묻지 않고 여기서 막은 것이다.
  | 'signed-out';

export interface ValidationFailure {
  readonly code: string;
  readonly message: string;
}

export interface ApiErrorInit {
  readonly kind: ApiErrorKind;
  readonly message: string;
  readonly status?: number | undefined;
  readonly code?: string | undefined;
  readonly serverMessage?: string | undefined;
  readonly validationErrors?: readonly ValidationFailure[] | undefined;
  readonly cause?: unknown;
}

// message 는 개발자가 읽는 글이다. 화면에 보일 문구는 errorMessage() 로 만든다.
export class ApiError extends Error {
  readonly kind: ApiErrorKind;
  readonly status: number | null;
  readonly code: string | null;
  // 서버가 코드와 함께 준 문구. 화면이 아직 모르는 코드일 때만 쓴다.
  readonly serverMessage: string | null;
  // 입력 검증에 걸린 항목들. 서버는 칸 이름을 주지 않고 코드만 준다.
  readonly validationErrors: readonly ValidationFailure[];

  constructor(init: ApiErrorInit) {
    super(init.message, { cause: init.cause });
    this.name = 'ApiError';
    this.kind = init.kind;
    this.status = init.status ?? null;
    this.code = init.code ?? null;
    this.serverMessage = init.serverMessage ?? null;
    this.validationErrors = init.validationErrors ?? [];
  }
}

export function isApiError(error: unknown): error is ApiError {
  return error instanceof ApiError;
}

// 서버가 같은 줄을 동시에 고치다 한쪽을 물린 것. 요청한 것은 그대로 살아 있어 다시 보내면 된다.
const CONFLICT = 409;

// 서버가 받아 주지 않았다 = 다시 보내도 소용없다.
// 그 밖(연결 실패 · 시간 초과 · 서버 장애 · 겹친 요청)은 잠깐의 문제라 다시 해 볼 수 있다.
export function isRejection(error: unknown): boolean {
  return (
    isApiError(error) &&
    error.kind === 'server' &&
    error.status !== null &&
    error.status >= 400 &&
    error.status < 500 &&
    error.status !== CONFLICT
  );
}
