import { spawn } from 'node:child_process';

import { parseHelperLine } from '../shared/keyphone';
import { describeHelperLine } from '../shared/keyphone-log';

import type { KeyphoneCommand, KeyphoneEvent } from '../shared/keyphone';

// 띄워 둔 보조 프로그램. 표준 입력으로 시키고 표준 출력으로 듣는다.
export interface HelperChild {
  readonly write: (text: string) => void;
  // 입력을 닫는다. 보조 프로그램은 입력이 끝나면 스스로 끝난다.
  readonly end: () => void;
  readonly kill: () => void;
  readonly onOutput: (listener: (chunk: string) => void) => void;
  // 꺼졌거나 띄우지 못했다. 한 번만 부른다. 까닭을 글로 넘긴다(기록에 남긴다).
  readonly onExit: (listener: (reason: string) => void) => void;
}

export interface KeyphoneHelperOptions {
  // 보조 프로그램의 실행 파일. 이 PC 에서 쓸 수 없으면 null.
  readonly file: string | null;
  readonly exists: (file: string) => boolean;
  readonly launch: (file: string) => HelperChild;
  readonly onEvent: (event: KeyphoneEvent) => void;
  // 키폰에 로그인할 때 주고받는 글을 Seed 로 암호화할 것인가. 로그인을 시킬 때마다 묻는다.
  readonly seedEncryption: () => boolean;
  // 붙고 끊기는 일을 연결 기록에 남긴다.
  readonly log: (text: string) => void;
}

export interface KeyphoneHelper {
  // 새로 띄운다. 떠 있던 것은 끈다 — 붙기를 다시 해 볼 때마다 깨끗한 상태에서 시작한다.
  readonly start: () => void;
  readonly send: (command: KeyphoneCommand) => void;
  readonly stop: () => void;
}

// 그만하라고 한 뒤 이만큼 지나도 떠 있으면 강제로 끈다.
const KILL_AFTER_MS = 2_000;
// 보조 프로그램의 알림 한 줄은 수백 자다. 줄바꿈 없이 이보다 길게 오면 버린다.
const LINE_MAX_LENGTH = 16_384;

export function launchHelper(file: string): HelperChild {
  // 오류 출력은 읽지 않는다. 읽지 않는 관을 열어 두면 가득 찼을 때 보조 프로그램이 멈춘다.
  const child = spawn(file, ['--stdio'], { stdio: ['pipe', 'pipe', 'ignore'], windowsHide: true });
  child.stdout.setEncoding('utf8');
  // 이미 꺼진 프로그램의 입력에 쓰면 오류 이벤트가 온다. 듣는 곳이 없으면 앱이 죽는다.
  child.stdin.on('error', () => undefined);
  return {
    write: (text) => {
      if (child.stdin.writable) {
        child.stdin.write(text);
      }
    },
    end: () => {
      child.stdin.end();
    },
    kill: () => {
      child.kill();
    },
    onOutput: (listener) => {
      child.stdout.on('data', listener);
    },
    onExit: (listener) => {
      let told = false;
      const tell = (reason: string): void => {
        if (!told) {
          told = true;
          listener(reason);
        }
      };
      // 띄우지 못하면 exit 없이 error 만 온다.
      child.on('error', (error) => {
        tell(`보조 프로그램을 띄우지 못함 ${error.message}`);
      });
      child.on('exit', (code, signal) => {
        tell(`보조 프로그램이 꺼짐 code=${String(code)} signal=${String(signal)}`);
      });
    },
  };
}

// 사용자 폴더의 설정 파일에 "keyphoneSeedEncryption": false 가 적혀 있을 때만 끈다.
// 업체 샘플은 켜고 로그인하지만 설명서에는 고를 수 있는 것으로 적혀 있어, 켠 채로 안 붙는 자리에서 꺼 볼 수 있게 한다.
export function readSeedEncryption(settings: unknown): boolean {
  return !(
    typeof settings === 'object' &&
    settings !== null &&
    'keyphoneSeedEncryption' in settings &&
    settings.keyphoneSeedEncryption === false
  );
}

// 키폰 보조 프로그램을 띄워 두고 상담 창과 이어 준다. 무엇을 언제 시킬지는 상담 창이 정한다 —
// 서버에서 로그인 정보를 받는 것도, 받음 · 끝을 서버에 알리는 것도 세션을 가진 상담 창의 일이다.
export function createKeyphoneHelper(options: KeyphoneHelperOptions): KeyphoneHelper {
  let current: HelperChild | null = null;

  function stop(): void {
    const child = current;
    if (child === null) {
      return;
    }
    // 먼저 지운다 — 이제 이 프로그램이 꺼지는 것은 알릴 일이 아니다.
    current = null;
    child.write('{"type":"quit"}\n');
    child.end();
    setTimeout(child.kill, KILL_AFTER_MS);
  }

  function start(): void {
    stop();
    const { file } = options;
    if (file === null || !options.exists(file)) {
      options.log(
        file === null ? '이 PC 에서는 보조 프로그램을 쓰지 않음' : '보조 프로그램 파일이 없음',
      );
      options.onEvent({ type: 'missing' });
      return;
    }
    options.log('보조 프로그램을 띄움');
    let child: HelperChild;
    try {
      child = options.launch(file);
    } catch (error) {
      // 파일은 있는데 Windows 가 띄워 주지 않았다(백신 · Windows 보안이 막으면 이렇게 된다).
      // 다시 띄워 봐도 같으니 스스로 되풀이하지 않게 따로 알린다 — 띄울 때마다 보안 경고가 뜬다.
      options.log(
        `보조 프로그램을 띄우지 못함 ${error instanceof Error ? error.message : String(error)}`,
      );
      options.onEvent({ type: 'blocked' });
      return;
    }
    current = child;
    let rest = '';
    child.onOutput((chunk) => {
      if (current !== child) {
        return;
      }
      const lines = `${rest}${chunk}`.split('\n');
      rest = lines.pop() ?? '';
      if (rest.length > LINE_MAX_LENGTH) {
        rest = '';
      }
      for (const line of lines) {
        const text = describeHelperLine(line);
        if (text !== null) {
          options.log(text);
        }
        const event = parseHelperLine(line);
        if (event !== null) {
          options.onEvent(event);
        }
      }
    });
    child.onExit((reason) => {
      // 우리가 끈 것은 알릴 일도 남길 일도 아니다.
      if (current === child) {
        current = null;
        options.log(reason);
        options.onEvent({ type: 'exited' });
      }
    });
  }

  return {
    start,
    stop,
    send: (command) => {
      // 정해 둔 칸만 옮겨 적는다. 로그인 줄에는 비밀번호가 들어 있다 — 어디에도 남기지 않는다.
      const line =
        command.type === 'login'
          ? {
              type: 'login',
              id: command.id,
              password: command.password,
              seed: options.seedEncryption(),
            }
          : { type: 'startRecord' };
      current?.write(`${JSON.stringify(line)}\n`);
    },
  };
}
