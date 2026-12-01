import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { CHECK_EVERY_MS, createUpdater } from './updater';

import type { UpdateState } from '../shared/update';
import type { Updater, UpdateSource } from './updater';

// 업데이트 도구를 흉내 낸다. 테스트가 새 버전이 있다 · 다 받았다 · 탈이 났다고 알린다.
interface FakeSource {
  readonly source: UpdateSource;
  readonly check: ReturnType<typeof vi.fn<() => Promise<void>>>;
  readonly install: ReturnType<typeof vi.fn<() => void>>;
  readonly available: (version: string) => void;
  readonly downloaded: (version: string) => void;
  readonly failed: () => void;
}

function fakeSource(): FakeSource {
  const check = vi.fn<() => Promise<void>>().mockResolvedValue();
  const install = vi.fn<() => void>();
  let onAvailable: (version: string) => void = () => undefined;
  let onDownloaded: (version: string) => void = () => undefined;
  let onError: () => void = () => undefined;
  return {
    check,
    install,
    available: (version) => {
      onAvailable(version);
    },
    downloaded: (version) => {
      onDownloaded(version);
    },
    failed: () => {
      onError();
    },
    source: {
      check,
      install,
      onAvailable: (listener) => {
        onAvailable = listener;
      },
      onDownloaded: (listener) => {
        onDownloaded = listener;
      },
      onError: (listener) => {
        onError = listener;
      },
    },
  };
}

interface Fixture extends FakeSource {
  readonly updater: Updater;
  readonly connect: ReturnType<typeof vi.fn<() => UpdateSource>>;
  readonly states: UpdateState[];
}

function setUp(enabled = true): Fixture {
  const fake = fakeSource();
  const states: UpdateState[] = [];
  const connect = vi.fn(() => fake.source);
  const updater = createUpdater({
    connect,
    enabled,
    onState: (state) => {
      states.push(state);
    },
  });
  return { ...fake, updater, states, connect };
}

describe('자동 업데이트', () => {
  beforeEach(() => {
    vi.useFakeTimers();
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it('켤 때 새 버전이 있는지 묻고, 그 뒤 네 시간마다 다시 묻는다', () => {
    const { updater, check } = setUp();

    updater.start();
    expect(check).toHaveBeenCalledOnce();

    vi.advanceTimersByTime(CHECK_EVERY_MS - 1);
    expect(check).toHaveBeenCalledOnce();
    vi.advanceTimersByTime(1);
    vi.advanceTimersByTime(CHECK_EVERY_MS);

    expect(check).toHaveBeenCalledTimes(3);
  });

  it('개발 중이거나 받아 올 주소 없이 꾸린 설치본에서는 묻지 않는다. 업데이트 도구에 손대지 않는다', () => {
    const { updater, check, states, connect } = setUp(false);

    updater.start();
    updater.install();
    vi.advanceTimersByTime(CHECK_EVERY_MS * 3);

    // 업데이트 도구를 아예 건드리지 않는다.
    expect(connect).not.toHaveBeenCalled();
    expect(check).not.toHaveBeenCalled();
    expect(updater.getState()).toStrictEqual({ phase: 'idle' });
    expect(states).toStrictEqual([]);
  });

  it('새 버전이 있으면 받는 중, 다 받으면 준비됨으로 알린다', () => {
    const { updater, states, available, downloaded } = setUp();
    updater.start();

    available('0.2.0');
    downloaded('0.2.0');

    expect(states).toStrictEqual([
      { phase: 'downloading', version: '0.2.0' },
      { phase: 'ready', version: '0.2.0' },
    ]);
    expect(updater.getState()).toStrictEqual({ phase: 'ready', version: '0.2.0' });
  });

  it('"다시 시작"은 다 받았을 때만 듣는다', () => {
    const { updater, install, available, downloaded } = setUp();
    updater.start();

    updater.install();
    available('0.2.0');
    updater.install();
    expect(install).not.toHaveBeenCalled();

    downloaded('0.2.0');
    updater.install();

    expect(install).toHaveBeenCalledOnce();
  });

  it('서버에 닿지 못해 묻기에 실패해도 멈추지 않고 다음 차례에 다시 묻는다', async () => {
    const { updater, check } = setUp();
    check.mockRejectedValue(new Error('서버에 닿지 못했다'));

    updater.start();
    await vi.advanceTimersByTimeAsync(CHECK_EVERY_MS);

    expect(check).toHaveBeenCalledTimes(2);
    expect(updater.getState()).toStrictEqual({ phase: 'idle' });
  });

  it('받다가 탈이 나면 받는 중 표시를 지운다. 이미 다 받아 둔 것은 그대로 둔다', () => {
    const { updater, available, downloaded, failed } = setUp();
    updater.start();

    available('0.2.0');
    failed();
    expect(updater.getState()).toStrictEqual({ phase: 'idle' });

    available('0.2.0');
    downloaded('0.2.0');
    failed();
    available('0.2.0');

    expect(updater.getState()).toStrictEqual({ phase: 'ready', version: '0.2.0' });
  });
});
