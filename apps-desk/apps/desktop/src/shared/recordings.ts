// 녹취. 녹음 파일은 받은 자리의 PC 에만 둔다(서버에는 파일 이름과 어느 자리인지만 남긴다).
// 파일 이름은 센트릭스가 붙이는 그대로다: {내선}-{상대 번호}_{yyyyMMddHHmmss}_mix.wav

// 서버가 받는 파일 이름과 같은 기준. 경로가 섞이면 녹취 폴더 밖의 파일을 가리킬 수 있다.
const FILE_NAME_MAX_LENGTH = 255;
const FORBIDDEN_IN_NAME = /[/\\:*?"<>|\p{Cc}]/u;
const NUMBER_MAX_LENGTH = 32;
// 한국 시간은 협정 세계시보다 9시간 빠르다. 파일 이름의 때는 센트릭스의 시계(한국 시간)다.
const KOREA_OFFSET_MS = 9 * 60 * 60 * 1000;

export function isRecordingFileName(value: unknown): value is string {
  return (
    typeof value === 'string' &&
    value !== '' &&
    value.length <= FILE_NAME_MAX_LENGTH &&
    !FORBIDDEN_IN_NAME.test(value) &&
    !/^\.+$/.test(value)
  );
}

export interface RecordingName {
  readonly exten: string;
  // 번호를 숨긴 전화 등은 비어 있을 수 있다.
  readonly callerNumber: string;
  // 녹음을 시작한 때.
  readonly startedAt: Date;
}

// 센트릭스가 붙인 이름이 아니면 null.
export function parseRecordingName(fileName: string): RecordingName | null {
  const match =
    /^([^-_]+)-([^_]*)_(\d{4})(\d{2})(\d{2})(\d{2})(\d{2})(\d{2})_mix\.(?:wav|mp3)$/i.exec(
      fileName,
    );
  if (match === null) {
    return null;
  }
  const [, exten = '', callerNumber = '', ...parts] = match;
  const [year = 0, month = 0, day = 0, hour = 0, minute = 0, second = 0] = parts.map(Number);
  const time = Date.UTC(year, month - 1, day, hour, minute, second) - KOREA_OFFSET_MS;
  return Number.isNaN(time) ? null : { exten, callerNumber, startedAt: new Date(time) };
}

// 녹취 폴더 안에서 그 날의 파일이 놓이는 자리: 연 / 연월 / 연월일(한국 시간).
export function recordingDayFolder(day: Date): readonly [string, string, string] {
  const local = new Date(day.getTime() + KOREA_OFFSET_MS);
  const year = String(local.getUTCFullYear());
  const month = `${year}${String(local.getUTCMonth() + 1).padStart(2, '0')}`;
  return [year, month, `${month}${String(local.getUTCDate()).padStart(2, '0')}`];
}

// 방금 끝난 통화의 녹음 파일을 찾을 때 견주는 것.
export interface RecordingQuery {
  // 내 키폰의 내선. 모르면 견주지 않는다.
  readonly exten: string | null;
  // 상대 번호. 모르면 견주지 않는다.
  readonly callerNumber: string | null;
  // 이 PC 의 시계로 잰 받은 때와 끝난 때(1970년부터의 밀리초).
  readonly answeredAt: number;
  readonly endedAt: number;
}

function isNumberOrNull(value: unknown): value is string | null {
  return value === null || (typeof value === 'string' && value.length <= NUMBER_MAX_LENGTH);
}

export function isRecordingQuery(value: unknown): value is RecordingQuery {
  if (typeof value !== 'object' || value === null) {
    return false;
  }
  const query: Partial<Record<keyof RecordingQuery, unknown>> = value;
  return (
    isNumberOrNull(query.exten) &&
    isNumberOrNull(query.callerNumber) &&
    typeof query.answeredAt === 'number' &&
    typeof query.endedAt === 'number' &&
    Number.isFinite(query.answeredAt) &&
    Number.isFinite(query.endedAt)
  );
}

// PC 의 시계와 센트릭스의 시계가 어긋나 있을 수 있어 앞뒤로 이만큼 넉넉히 본다.
export const RECORDING_TIME_SLACK_MS = 5 * 60 * 1000;

function digits(text: string): string {
  return text.replace(/\D/g, '');
}

// 그 이름의 파일이 이 통화의 녹음인가: 내선과 상대 번호가 같고, 녹음을 시작한 때가 통화하던 때 언저리다.
export function matchesRecording(name: RecordingName, query: RecordingQuery): boolean {
  if (query.exten !== null && name.exten !== query.exten) {
    return false;
  }
  if (query.callerNumber !== null && digits(name.callerNumber) !== digits(query.callerNumber)) {
    return false;
  }
  const startedAt = name.startedAt.getTime();
  return (
    startedAt >= query.answeredAt - RECORDING_TIME_SLACK_MS &&
    startedAt <= query.endedAt + RECORDING_TIME_SLACK_MS
  );
}

const RIFF = [0x52, 0x49, 0x46, 0x46];
const ID3 = [0x49, 0x44, 0x33];
const MP3_FRAME_FIRST = 0xff;
const MP3_FRAME_SECOND_MASK = 0xe0;

function startsWith(head: Uint8Array, bytes: readonly number[]): boolean {
  return bytes.every((byte, index) => head[index] === byte);
}

// 파일의 앞머리가 소리 파일(wav · mp3)의 것인가. 받는 주소가 소리 대신 안내 페이지를 돌려주는 때를 가려낸다.
export function isAudioHead(head: Uint8Array): boolean {
  if (startsWith(head, RIFF) || startsWith(head, ID3)) {
    return true;
  }
  const [first = 0, second = 0] = head;
  return first === MP3_FRAME_FIRST && (second & MP3_FRAME_SECOND_MASK) === MP3_FRAME_SECOND_MASK;
}
