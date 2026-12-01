import { failure, json, serverMessages, serverResponses } from '@desk/api/testing';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { ANSWERED, ENDED, requestsTo, signedIn, turns } from '../keyphone/test-keyphone';
import { MY_CALLS } from '../live/test-live-store';
import { desktop, tellKeyphone } from '../test-setup';

import { LOCATE_GIVE_UP_MS } from './recordings-store';

import type { TestApp } from '../test-app';

const FILE = '3882-01012345678_20261110140506_mix.wav';
// 견본의 받음 알림 답: 서버가 맞춘 통화는 101 이다.
const RECORDINGS = '/v1/desk/calls/101/recordings';
// 테스트가 맞춰 둔 지금(PC 의 시계).
const NOW = Date.parse('2026-11-10T14:05:06+09:00');

async function pass(ms = 0): Promise<void> {
  await turns(async (time) => vi.advanceTimersByTimeAsync(time), ms);
}

// 김상담이 키폰에 붙어 있고, 서버가 받음 · 끝 · 녹음 기록을 받아 주는 앱.
async function running(): Promise<TestApp> {
  const app = await signedIn(async (time) => vi.advanceTimersByTimeAsync(time));
  app.server.on('POST', ANSWERED, () => json(200, serverResponses.phoneSignal));
  app.server.on('POST', ENDED, () => json(200, serverResponses.phoneSignal));
  app.server.on('POST', RECORDINGS, () => json(200, serverResponses.ok));
  return app;
}

// 내 키폰으로 3분 통화하고 끊는다.
async function talkAndHangUp(): Promise<void> {
  tellKeyphone({ type: 'answered', callerNumber: '01012345678' });
  await pass(180_000);
  tellKeyphone({ type: 'ended', answered: true });
  await pass();
}

function reports(app: TestApp): unknown[] {
  return requestsTo(app, 'POST', RECORDINGS).map((request) => request.body);
}

describe('끝난 통화의 녹음 파일', () => {
  beforeEach(() => {
    vi.useFakeTimers({
      toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'],
    });
    vi.setSystemTime(NOW);
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it('통화가 끝나고 5초 뒤에 녹취 폴더에서 그 통화의 파일을 찾는다. 내선 · 상대 번호 · 받은 때와 끝난 때로 찾는다', async () => {
    await running();

    await talkAndHangUp();
    expect(desktop.locateRecording).not.toHaveBeenCalled();
    await pass(5000);

    expect(desktop.locateRecording).toHaveBeenCalledExactlyOnceWith({
      exten: '3882',
      callerNumber: '01012345678',
      answeredAt: NOW,
      endedAt: NOW + 180_000,
    });
  });

  it('파일이 있으면 서버에 그 이름과 내 키폰을 남기고, 그 통화의 녹음으로 기억한다', async () => {
    desktop.locateRecording.mockResolvedValue(FILE);
    const app = await running();

    await talkAndHangUp();
    await pass(5000);

    expect(reports(app)).toStrictEqual([{ phoneId: 11, fileName: FILE }]);
    expect(app.recordings.getState().files).toStrictEqual(new Map([[101, FILE]]));
  });

  it('아직 없으면 15초 · 30초 · 1분 뒤, 그 뒤로는 1분마다 다시 찾는다', async () => {
    const app = await running();
    await talkAndHangUp();

    await pass(5000);
    await pass(15_000);
    await pass(30_000);
    expect(desktop.locateRecording).toHaveBeenCalledTimes(3);
    await pass(60_000);
    await pass(60_000);
    expect(desktop.locateRecording).toHaveBeenCalledTimes(5);

    desktop.locateRecording.mockResolvedValue(FILE);
    await pass(60_000);

    expect(reports(app)).toStrictEqual([{ phoneId: 11, fileName: FILE }]);
  });

  it('10분이 지나도록 없으면 그만 찾는다', async () => {
    const app = await running();
    await talkAndHangUp();

    await pass(LOCATE_GIVE_UP_MS);
    const looked = desktop.locateRecording.mock.calls.length;
    desktop.locateRecording.mockResolvedValue(FILE);
    await pass(LOCATE_GIVE_UP_MS);

    expect(desktop.locateRecording).toHaveBeenCalledTimes(looked);
    expect(reports(app)).toStrictEqual([]);
  });

  it('찾다가 탈이 나도 다음 차례에 다시 찾는다', async () => {
    desktop.locateRecording.mockRejectedValueOnce(new Error('폴더를 읽지 못했다'));
    const app = await running();
    await talkAndHangUp();
    await pass(5000);

    desktop.locateRecording.mockResolvedValue(FILE);
    await pass(15_000);

    expect(reports(app)).toStrictEqual([{ phoneId: 11, fileName: FILE }]);
  });

  it('서버에 못 알리면 5초 뒤에 다시 알린다. 세 번까지만', async () => {
    desktop.locateRecording.mockResolvedValue(FILE);
    const app = await running();
    app.server.on('POST', RECORDINGS, () => failure(503, 'INTERNAL_SERVER_ERROR'));
    await talkAndHangUp();

    await pass(5000);
    expect(reports(app)).toHaveLength(1);
    await pass(5000);
    await pass(5000);
    await pass(5000);

    expect(reports(app)).toHaveLength(3);
    // 파일은 이 PC 에 있으니 들을 수는 있다.
    expect(app.recordings.getState().files.get(101)).toBe(FILE);
  });

  it('서버가 어느 통화인지 맞추지 못했으면 찾지 않는다', async () => {
    const app = await running();
    app.server.on('POST', ANSWERED, () => json(200, serverResponses.phoneSignalNoMatch));

    await talkAndHangUp();
    await pass(LOCATE_GIVE_UP_MS);

    expect(desktop.locateRecording).not.toHaveBeenCalled();
  });

  it('받지 않은 채 끝난 전화는 찾지 않는다', async () => {
    await running();

    tellKeyphone({ type: 'ended', answered: false });
    await pass(LOCATE_GIVE_UP_MS);

    expect(desktop.locateRecording).not.toHaveBeenCalled();
  });

  it('통화 중에 울리다 만 다른 전화의 끝은 하고 있는 통화를 건드리지 않는다', async () => {
    const app = await running();
    tellKeyphone({ type: 'answered', callerNumber: '01012345678' });
    await pass(60_000);

    tellKeyphone({ type: 'ended', answered: false });
    await pass(5000);

    expect(app.keyphone.getState().recording).toBe('on');
    expect(requestsTo(app, 'POST', ENDED)).toHaveLength(0);
    expect(desktop.locateRecording).not.toHaveBeenCalled();

    tellKeyphone({ type: 'ended', answered: true });
    await pass(5000);

    expect(requestsTo(app, 'POST', ENDED)).toHaveLength(1);
    expect(desktop.locateRecording).toHaveBeenCalledExactlyOnceWith({
      exten: '3882',
      callerNumber: '01012345678',
      answeredAt: NOW,
      endedAt: NOW + 65_000,
    });
  });

  it('통화 중에 키폰과 끊겨 끝 알림을 놓쳐도, 서버가 그 통화가 끝났다고 알리면 그때 녹음 파일을 찾는다', async () => {
    const app = await running();
    tellKeyphone({ type: 'answered', callerNumber: '01012345678' });
    // 서버는 받았다는 알림을 받으면 그 통화의 카드를 이 자리에 보낸다. 끝은 카드가 있는 통화에만 반영된다.
    app.stomp.send(MY_CALLS, serverMessages.callAnswered);
    await pass();
    tellKeyphone({ type: 'disconnected' });
    await pass(120_000);
    expect(app.keyphone.getState().link).toBe('on');

    app.stomp.send(MY_CALLS, serverMessages.callEnded);
    await pass(5000);

    expect(app.keyphone.getState().recording).toBe('idle');
    expect(desktop.locateRecording).toHaveBeenCalledExactlyOnceWith({
      exten: '3882',
      callerNumber: '01012345678',
      answeredAt: NOW,
      endedAt: NOW + 120_000,
    });
    // 서버는 이미 끝난 것을 안다. 끝을 다시 알리지 않는다.
    expect(requestsTo(app, 'POST', ENDED)).toHaveLength(0);
  });

  it('끊긴 적이 없는 통화는 서버가 끝났다고 알려도 키폰의 끝 알림으로 마무리한다', async () => {
    const app = await running();
    tellKeyphone({ type: 'answered', callerNumber: '01012345678' });
    await pass();

    app.stomp.send(MY_CALLS, serverMessages.callEnded);
    await pass(5000);

    expect(app.keyphone.getState().recording).toBe('on');
    expect(desktop.locateRecording).not.toHaveBeenCalled();
  });

  it('로그아웃하면 찾던 것을 그만두고 기억해 둔 것도 비운다', async () => {
    desktop.locateRecording.mockResolvedValueOnce(FILE);
    const app = await running();
    await talkAndHangUp();
    await pass(5000);
    await talkAndHangUp();

    await app.auth.logout();
    await pass(LOCATE_GIVE_UP_MS);

    expect(desktop.locateRecording).toHaveBeenCalledOnce();
    expect(app.recordings.getState().files.size).toBe(0);
  });
});
