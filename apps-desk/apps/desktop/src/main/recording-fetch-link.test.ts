import { beforeEach, describe, expect, it, vi } from 'vitest';

import { linkRecordingFetch } from './recording-fetch-link';

import type { RecordingFetchLink } from './recording-fetch-link';
import type { RecordingFetch } from './recording-fetch-types';

const fetch = {
  start: vi.fn<RecordingFetch['start']>(),
  stop: vi.fn<RecordingFetch['stop']>(),
  fetchSoon: vi.fn<RecordingFetch['fetchSoon']>(),
};
const log = vi.fn<(text: string) => void>();

describe('녹음 파일 받기를 키폰 연결에 잇기', () => {
  let link: RecordingFetchLink;

  beforeEach(() => {
    vi.resetAllMocks();
    link = linkRecordingFetch(fetch, log);
  });

  it('키폰에 로그인되면 상담 창이 넘긴 번호 · 비밀번호와 키폰이 알려 준 내선으로 받기 시작한다', () => {
    link.onCommand({ type: 'login', id: '07012340001', password: 'pw-1234' });
    expect(fetch.start).not.toHaveBeenCalled();

    link.onEvent({ type: 'login', ok: true, exten: '3321' });

    expect(fetch.start).toHaveBeenCalledExactlyOnceWith({
      id: '07012340001',
      password: 'pw-1234',
      exten: '3321',
    });
  });

  it('로그인이 거절됐거나 넘긴 로그인 정보가 없으면 시작하지 않는다', () => {
    link.onEvent({ type: 'login', ok: true, exten: '3321' });
    link.onCommand({ type: 'login', id: '07012340001', password: 'pw-1234' });
    link.onEvent({ type: 'login', ok: false, reason: 'inUse' });

    expect(fetch.start).not.toHaveBeenCalled();
  });

  it('키폰이 내선을 알려 주지 않으면 시작하지 않고 기록에 남긴다. 비밀번호는 남기지 않는다', () => {
    link.onCommand({ type: 'login', id: '07012340001', password: 'pw-1234' });

    link.onEvent({ type: 'login', ok: true, exten: null });

    expect(fetch.start).not.toHaveBeenCalled();
    expect(log).toHaveBeenCalledExactlyOnceWith(
      '키폰이 내선을 알려 주지 않아 녹음 파일을 받지 못함',
    );
  });

  it('받은 통화가 끝나면 곧 받아 본다. 받지 않고 끝난 전화는 아니다', () => {
    link.onEvent({ type: 'ended', answered: false });
    expect(fetch.fetchSoon).not.toHaveBeenCalled();

    link.onEvent({ type: 'ended', answered: true });

    expect(fetch.fetchSoon).toHaveBeenCalledOnce();
  });

  it('녹음 시작 같은 다른 명령 · 알림에는 아무것도 하지 않는다', () => {
    link.onCommand({ type: 'startRecord' });
    link.onEvent({ type: 'record', ok: true });
    link.onEvent({ type: 'disconnected' });

    expect(fetch.start).not.toHaveBeenCalled();
    expect(fetch.stop).not.toHaveBeenCalled();
    expect(fetch.fetchSoon).not.toHaveBeenCalled();
  });

  it('로그아웃하면 그만두고 들고 있던 로그인 정보를 버린다', () => {
    link.onCommand({ type: 'login', id: '07012340001', password: 'pw-1234' });

    link.signedOut();
    link.onEvent({ type: 'login', ok: true, exten: '3321' });

    expect(fetch.stop).toHaveBeenCalledOnce();
    expect(fetch.start).not.toHaveBeenCalled();
  });
});
