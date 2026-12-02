import type { KeyphoneCommand } from '../../../shared/keyphone';
import type { Api } from '@desk/api';

// 지금 내 키폰으로 하고 있는 통화의 녹음. 받는 순간 시작시키고, 통화가 끝나면 같이 끝난다.
export type RecordingState = 'idle' | 'starting' | 'on' | 'failed';

// 내 키폰으로 받아 방금 끝난 통화. 녹음 파일을 찾아 서버에 알리는 데 쓴다.
export interface EndedCall {
  readonly phoneId: number;
  // 서버가 맞춘 통화. 맞는 통화가 없었거나 서버에 알리지 못했으면 null.
  readonly callId: number | null;
  readonly callerNumber: string | null;
  // 내 키폰의 내선. 모르면 null.
  readonly exten: string | null;
  // 이 PC 의 시계로 잰 받은 때와 끝난 때.
  readonly answeredAt: Date;
  readonly endedAt: Date;
}

export interface CallReporterOptions {
  readonly api: Api;
  readonly send: (command: KeyphoneCommand) => void;
  readonly onRecording: (recording: RecordingState) => void;
  // 내 키폰으로 받은 통화가 끝났다. 서버에 받음 · 끝을 알린 뒤에 부른다.
  readonly onCallEnded: (call: EndedCall) => void;
}

export interface CallReporter {
  readonly answered: (phoneId: number, callerNumber: string | null) => void;
  // answered 가 거짓이면 받지 않은 채 끝난 전화다. exten 은 내 키폰의 내선.
  readonly ended: (phoneId: number, answered: boolean, exten: string | null) => void;
  // 녹음을 시작하라고 시킨 결과.
  readonly recordResult: (ok: boolean) => void;
  // 키폰과 끊겼다.
  readonly linkLost: () => void;
  // 끊기기 전에 받아 아직 끝을 듣지 못한 통화. 서버가 맞춘 통화를 모르거나 그런 통화가 없으면 null.
  readonly orphanCallId: () => number | null;
  // 서버가 그 통화가 끝났다고 알렸다. 키폰의 끝 알림은 끊긴 사이에 놓쳤으므로 여기서 마무리한다.
  readonly orphanEnded: (exten: string | null) => void;
  // 사람이나 키폰이 바뀌었다. 쥐고 있던 통화를 버린다.
  readonly reset: () => void;
}

// 받음 · 끝을 서버에 못 알렸을 때 해 보는 횟수와 그 사이.
const SIGNAL_ATTEMPTS = 3;
const SIGNAL_RETRY_MS = 2_000;
// 녹음을 시작하라고 시킨 뒤 이만큼 답이 없으면 못 한 것으로 본다.
export const RECORD_TIMEOUT_MS = 5_000;

async function wait(ms: number): Promise<void> {
  await new Promise<void>((resolve) => {
    setTimeout(resolve, ms);
  });
}

// 내 키폰의 받음 · 끝을 서버에 알리고, 받는 순간 녹음을 시작시킨다.
export function createCallReporter(options: CallReporterOptions): CallReporter {
  const { api } = options;
  let recording: RecordingState = 'idle';
  let recordTimer: ReturnType<typeof setTimeout> | undefined;
  // 지금 내 키폰으로 하고 있는 통화.
  let talking: {
    phoneId: number;
    callId: number | null;
    callerNumber: string | null;
    answeredAt: Date;
  } | null = null;
  // 통화 중에 키폰과 끊겼다. 다시 붙어도 보조 프로그램은 그 통화를 모르므로 끝 알림이 오지 않는다.
  let orphaned = false;
  // 받음 · 끝은 온 순서대로 하나씩 알린다 — 받음을 다시 보내는 사이에 끝이 먼저 가면 통화가 닫히지 않는다.
  let signals: Promise<void> = Promise.resolve();

  function setRecording(next: RecordingState): void {
    if (next !== recording) {
      recording = next;
      options.onRecording(next);
    }
  }

  async function signal(send: () => Promise<unknown>, left: number): Promise<void> {
    try {
      await send();
    } catch {
      if (left > 1) {
        await wait(SIGNAL_RETRY_MS);
        await signal(send, left - 1);
      }
    }
  }

  function deliver(send: () => Promise<unknown>): void {
    signals = signals.then(async () => signal(send, SIGNAL_ATTEMPTS));
  }

  // 받는 순간 녹음을 시작시킨다. 답이 없으면 못 한 것이다 — 녹음이 빠진 것은 드러나야 한다.
  function startRecording(): void {
    clearTimeout(recordTimer);
    setRecording('starting');
    options.send({ type: 'startRecord' });
    recordTimer = setTimeout(() => {
      if (recording === 'starting') {
        setRecording('failed');
      }
    }, RECORD_TIMEOUT_MS);
  }

  return {
    answered: (phoneId, callerNumber) => {
      const call = {
        phoneId,
        callId: null as number | null,
        callerNumber,
        answeredAt: new Date(),
      };
      talking = call;
      orphaned = false;
      deliver(async () => {
        const result = await api.phoneSignals.answered({
          phoneId,
          callerNumber: callerNumber ?? undefined,
        });
        call.callId = result.callId;
      });
      startRecording();
    },
    ended: (phoneId, answered, exten) => {
      // 받지 않은 채 끝난 전화는 서버가 다른 길로 안다. 통화 중에 울리다 만 다른 전화일 수 있으니
      // 하고 있는 통화와 그 녹음은 건드리지 않는다.
      if (!answered) {
        return;
      }
      const call = talking;
      talking = null;
      orphaned = false;
      clearTimeout(recordTimer);
      setRecording('idle');
      deliver(async () => api.phoneSignals.ended(phoneId));
      if (call !== null) {
        const endedAt = new Date();
        // 받음을 알린 답(어느 통화인지)이 온 뒤에 넘긴다.
        signals = signals.then(() => {
          options.onCallEnded({ ...call, exten, endedAt });
        });
      }
    },
    recordResult: (ok) => {
      if (recording !== 'idle') {
        clearTimeout(recordTimer);
        setRecording(ok ? 'on' : 'failed');
      }
    },
    linkLost: () => {
      orphaned = talking !== null;
      // 시작됐는지 듣지 못한 채 끊겼다. 이미 시작된 녹음은 통화가 끝날 때까지 간다고 보고 그대로 둔다.
      if (recording === 'starting') {
        clearTimeout(recordTimer);
        setRecording('failed');
      }
    },
    orphanCallId: () => (orphaned ? (talking?.callId ?? null) : null),
    orphanEnded: (exten) => {
      const call = talking;
      if (!orphaned || call === null) {
        return;
      }
      talking = null;
      orphaned = false;
      clearTimeout(recordTimer);
      setRecording('idle');
      // 서버는 이미 끝난 것을 안다. 알릴 것은 없고, 녹음 파일만 찾게 넘긴다.
      options.onCallEnded({ ...call, exten, endedAt: new Date() });
    },
    reset: () => {
      clearTimeout(recordTimer);
      talking = null;
      orphaned = false;
      setRecording('idle');
    },
  };
}
