import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { createKeyphoneHelper, readSeedEncryption } from './keyphone-helper';

import type { KeyphoneEvent } from '../shared/keyphone';
import type { HelperChild, KeyphoneHelper } from './keyphone-helper';

const FILE = 'C:\\app\\resources\\keyphone\\KeyphoneHelper.exe';
const READY = '{"type":"ready","available":true,"message":null}';

// 띄운 보조 프로그램을 흉내 낸다. 테스트가 그 프로그램인 척 줄을 쓰고 꺼진다.
interface FakeChild {
  readonly child: HelperChild;
  readonly written: string[];
  readonly end: ReturnType<typeof vi.fn<() => void>>;
  readonly kill: ReturnType<typeof vi.fn<() => void>>;
  readonly say: (text: string) => void;
  readonly die: () => void;
}

function fakeChild(): FakeChild {
  const written: string[] = [];
  const end = vi.fn<() => void>();
  const kill = vi.fn<() => void>();
  let output: (chunk: string) => void = () => undefined;
  let exit: (reason: string) => void = () => undefined;
  return {
    written,
    end,
    kill,
    say: (text) => {
      output(text);
    },
    die: () => {
      exit('보조 프로그램이 꺼짐 code=1 signal=null');
    },
    child: {
      write: (text) => {
        written.push(text);
      },
      end,
      kill,
      onOutput: (listener) => {
        output = listener;
      },
      onExit: (listener) => {
        exit = listener;
      },
    },
  };
}

interface Fixture {
  readonly helper: KeyphoneHelper;
  readonly events: KeyphoneEvent[];
  // 띄운 차례대로.
  readonly children: FakeChild[];
  readonly launched: string[];
  // 연결 기록에 남긴 줄.
  readonly logs: string[];
  // Seed 암호화를 쓸지. 테스트가 바꾼다.
  readonly settings: { seed: boolean };
}

function setUp(file: string | null = FILE, exists = true): Fixture {
  const events: KeyphoneEvent[] = [];
  const children: FakeChild[] = [];
  const launched: string[] = [];
  const logs: string[] = [];
  const settings = { seed: true };
  const helper = createKeyphoneHelper({
    file,
    exists: () => exists,
    launch: (path) => {
      launched.push(path);
      const child = fakeChild();
      children.push(child);
      return child.child;
    },
    onEvent: (event) => {
      events.push(event);
    },
    seedEncryption: () => settings.seed,
    log: (text) => {
      logs.push(text);
    },
  });
  return { helper, events, children, launched, logs, settings };
}

function only(children: readonly FakeChild[]): FakeChild {
  const child = children.at(-1);
  if (child === undefined) {
    throw new Error('보조 프로그램을 띄우지 않았다');
  }
  return child;
}

describe('키폰 보조 프로그램 띄우기', () => {
  beforeEach(() => {
    vi.useFakeTimers();
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it('실행 파일을 띄우고, 그 프로그램이 쓴 줄을 알림으로 넘긴다', () => {
    const { helper, events, children, launched } = setUp();

    helper.start();
    only(children).say(`${READY}\n`);

    expect(launched).toStrictEqual([FILE]);
    expect(events).toStrictEqual([{ type: 'ready', available: true }]);
  });

  it('이 PC 에서 쓸 수 없거나 파일이 없으면 띄우지 않고 없다고 알린다', () => {
    const unsupported = setUp(null);
    const missing = setUp(FILE, false);

    unsupported.helper.start();
    missing.helper.start();

    expect(unsupported.launched).toStrictEqual([]);
    expect(unsupported.events).toStrictEqual([{ type: 'missing' }]);
    expect(missing.launched).toStrictEqual([]);
    expect(missing.events).toStrictEqual([{ type: 'missing' }]);
  });

  it('파일은 있는데 Windows 가 띄워 주지 않으면 멈추지 않고 막혔다고 알린다. 까닭은 기록에 남긴다', () => {
    const events: KeyphoneEvent[] = [];
    const logs: string[] = [];
    const helper = createKeyphoneHelper({
      file: FILE,
      exists: () => true,
      // 백신 · Windows 보안이 막으면 띄우는 순간에 이렇게 던진다.
      launch: () => {
        throw new Error('spawn UNKNOWN');
      },
      onEvent: (event) => events.push(event),
      seedEncryption: () => true,
      log: (text) => logs.push(text),
    });

    expect(() => {
      helper.start();
    }).not.toThrow();

    expect(events).toStrictEqual([{ type: 'blocked' }]);
    expect(logs).toStrictEqual([
      '보조 프로그램을 띄움',
      '보조 프로그램을 띄우지 못함 spawn UNKNOWN',
    ]);
    // 띄운 것이 없으니 시키거나 꺼도 아무 일이 없다.
    expect(() => {
      helper.send({ type: 'startRecord' });
      helper.stop();
    }).not.toThrow();
  });

  it('줄이 나뉘어 오거나 여러 줄이 한꺼번에 와도 한 줄씩 읽는다', () => {
    const { helper, events, children } = setUp();
    helper.start();
    const child = only(children);

    child.say('{"type":"ready","avail');
    expect(events).toStrictEqual([]);

    child.say('able":true}\n{"type":"login","ok":true}\n{"type":"answ');
    child.say('ered","callerNumber":"01012345678"}\n');

    expect(events).toStrictEqual([
      { type: 'ready', available: true },
      { type: 'login', ok: true, exten: null },
      { type: 'answered', callerNumber: '01012345678' },
    ]);
  });

  it('상담 창이 쓰지 않는 줄과 읽을 수 없는 줄은 넘기지 않는다', () => {
    const { helper, events, children } = setUp();
    helper.start();

    only(children).say('{"type":"ring","callerNumber":"01012345678"}\n읽을 수 없는 줄\n\n');

    expect(events).toStrictEqual([]);
  });

  it('줄바꿈 없이 터무니없이 길게 오면 버리고, 그 뒤의 줄은 다시 읽는다', () => {
    const { helper, events, children } = setUp();
    helper.start();
    const child = only(children);

    child.say('x'.repeat(20_000));
    child.say(`\n${READY}\n`);

    expect(events).toStrictEqual([{ type: 'ready', available: true }]);
  });

  it('로그인하라는 명령을 한 줄로 쓴다. 정해 둔 칸만 옮겨 적는다', () => {
    const { helper, children } = setUp();
    helper.start();

    helper.send({
      type: 'login',
      id: '07012340002',
      password: 'centrex-pass1',
      ...{ extra: '넘기지 않을 것' },
    });

    expect(only(children).written).toStrictEqual([
      '{"type":"login","id":"07012340002","password":"centrex-pass1","seed":true}\n',
    ]);
  });

  it('Seed 암호화를 끄라고 해 두었으면 로그인 명령에 그렇게 적는다. 로그인할 때마다 다시 본다', () => {
    const { helper, children, settings } = setUp();
    helper.start();

    settings.seed = false;
    helper.send({ type: 'login', id: '07012340002', password: 'centrex-pass1' });
    settings.seed = true;
    helper.send({ type: 'login', id: '07012340002', password: 'centrex-pass1' });

    expect(only(children).written).toStrictEqual([
      '{"type":"login","id":"07012340002","password":"centrex-pass1","seed":false}\n',
      '{"type":"login","id":"07012340002","password":"centrex-pass1","seed":true}\n',
    ]);
  });

  it('설정 파일에 끄라고 적혀 있을 때만 Seed 암호화를 끈다', () => {
    expect(readSeedEncryption({ keyphoneSeedEncryption: false })).toBe(false);
    expect(readSeedEncryption({ keyphoneSeedEncryption: true })).toBe(true);
    expect(readSeedEncryption({ keyphoneSeedEncryption: 'false' })).toBe(true);
    expect(readSeedEncryption({ recordingFolder: 'C:\\녹취' })).toBe(true);
    expect(readSeedEncryption(null)).toBe(true);
  });

  it('녹음을 시작하라는 명령을 한 줄로 쓴다', () => {
    const { helper, children } = setUp();
    helper.start();

    helper.send({ type: 'startRecord' });

    expect(only(children).written).toStrictEqual(['{"type":"startRecord"}\n']);
  });

  it('떠 있지 않으면 명령을 버린다', () => {
    const { helper, children } = setUp();

    helper.send({ type: 'login', id: '07012340002', password: 'centrex-pass1' });

    expect(children).toStrictEqual([]);
  });

  it('스스로 꺼지면 알린다', () => {
    const { helper, events, children } = setUp();
    helper.start();

    only(children).die();

    expect(events).toStrictEqual([{ type: 'exited' }]);
  });

  it('붙고 끊기는 일을 연결 기록에 남긴다. 통화에 관한 줄과 비밀번호는 남기지 않는다', () => {
    const { helper, children, logs } = setUp();
    helper.start();
    const child = only(children);

    child.say(`${READY}\n`);
    helper.send({ type: 'login', id: '07012340002', password: 'centrex-pass1' });
    child.say('{"type":"loginSent","seed":true,"result":"True"}\n');
    child.say(
      '{"type":"login","ok":false,"status":"-2","reason":"wrongPassword","message":"PasswdErr"}\n',
    );
    child.say('{"type":"ring","callerNumber":"01012345678","uniqueId":"5.1"}\n');
    child.say('{"type":"answered","callerNumber":"01012345678","uniqueId":"5.1","rang":true}\n');
    child.say('{"type":"disconnected"}\n');
    child.die();

    expect(logs).toStrictEqual([
      '보조 프로그램을 띄움',
      '보조 프로그램 준비됨',
      '로그인 요청 seed=true result=True',
      '로그인 실패 status=-2 reason=wrongPassword message=PasswdErr',
      '키폰과 끊김',
      '보조 프로그램이 꺼짐 code=1 signal=null',
    ]);
    expect(logs.join('\n')).not.toContain('centrex-pass1');
  });

  it('보조 프로그램을 띄우지 않은 까닭도 남긴다', () => {
    const unsupported = setUp(null);
    const missing = setUp(FILE, false);

    unsupported.helper.start();
    missing.helper.start();

    expect(unsupported.logs).toStrictEqual(['이 PC 에서는 보조 프로그램을 쓰지 않음']);
    expect(missing.logs).toStrictEqual(['보조 프로그램 파일이 없음']);
  });

  it('끄면 그만하라고 쓰고 입력을 닫는다. 그래도 떠 있으면 2초 뒤 강제로 끈다. 이때 꺼지는 것은 알리지 않는다', () => {
    const { helper, events, children } = setUp();
    helper.start();
    const child = only(children);

    helper.stop();

    expect(child.written).toStrictEqual(['{"type":"quit"}\n']);
    expect(child.end).toHaveBeenCalledOnce();
    expect(child.kill).not.toHaveBeenCalled();

    vi.advanceTimersByTime(2000);
    child.die();

    expect(child.kill).toHaveBeenCalledOnce();
    expect(events).toStrictEqual([]);
  });

  it('우리가 끈 것이 꺼지는 것은 연결 기록에 남기지 않는다', () => {
    const { helper, children, logs } = setUp();
    helper.start();

    helper.stop();
    only(children).die();

    expect(logs).toStrictEqual(['보조 프로그램을 띄움']);
  });

  it('다시 띄우면 앞의 것을 끄고 새로 띄운다. 앞의 것이 뒤늦게 쓴 줄과 꺼짐은 넘기지 않는다', () => {
    const { helper, events, children } = setUp();
    helper.start();
    const first = only(children);

    helper.start();
    first.say(`${READY}\n`);
    first.die();

    expect(children).toHaveLength(2);
    expect(first.written).toStrictEqual(['{"type":"quit"}\n']);
    expect(events).toStrictEqual([]);

    only(children).say(`${READY}\n`);

    expect(events).toStrictEqual([{ type: 'ready', available: true }]);
  });
});
