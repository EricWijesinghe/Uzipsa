// 키폰 보조 프로그램이 보낸 줄에서 연결 기록에 남길 말을 만든다.
// 붙고 끊기는 일만 남긴다. 통화에 관한 것(벨 · 받음 · 끝 · 녹음)은 남기지 않는다.

const VALUE_MAX_LENGTH = 200;

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

// 있는 칸만 "이름=값"으로 잇는다.
function fields(value: Record<string, unknown>, keys: readonly string[]): string {
  return keys
    .map((key) => {
      const raw = value[key];
      if (typeof raw !== 'string' && typeof raw !== 'boolean' && typeof raw !== 'number') {
        return null;
      }
      return `${key}=${String(raw).slice(0, VALUE_MAX_LENGTH)}`;
    })
    .filter((part) => part !== null)
    .join(' ');
}

function join(title: string, detail: string): string {
  return detail === '' ? title : `${title} ${detail}`;
}

function describe(value: Record<string, unknown>): string | null {
  switch (value['type']) {
    case 'ready':
      return value['available'] === true
        ? '보조 프로그램 준비됨'
        : join('키폰 연결 부품을 쓸 수 없음', fields(value, ['reason', 'message']));
    case 'loginSent':
      return join('로그인 요청', fields(value, ['seed', 'result']));
    case 'login':
      return value['ok'] === true
        ? join('로그인됨', fields(value, ['status', 'exten', 'peer']))
        : join('로그인 실패', fields(value, ['status', 'reason', 'message']));
    case 'disconnected':
      return '키폰과 끊김';
    case 'commandError':
      return join('명령 오류', fields(value, ['command', 'data']));
    case 'error':
      return join('보조 프로그램 오류', fields(value, ['reason', 'message']));
    case 'other':
      // 내용에는 문자 메시지나 상대 번호가 들어올 수 있다. 무엇이 왔는지만 남긴다.
      return join('그 밖의 알림', fields(value, ['name']));
    default:
      return null;
  }
}

export function describeHelperLine(line: string): string | null {
  if (line.trim() === '') {
    return null;
  }
  let value: unknown;
  try {
    value = JSON.parse(line);
  } catch {
    // 약속한 모양이 아닌 줄은 보조 프로그램이 죽으면서 남긴 글일 수 있다.
    return `읽지 못한 줄 ${line.slice(0, VALUE_MAX_LENGTH)}`;
  }
  return isRecord(value) ? describe(value) : null;
}
