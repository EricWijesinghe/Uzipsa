import { describe, expect, it } from 'vitest';

import { isKeyphoneCommand, parseHelperLine, toKeyphoneEvent } from './keyphone';

describe('키폰 보조 프로그램과 주고받는 것', () => {
  describe('보조 프로그램이 쓴 한 줄', () => {
    it('떴다는 알림에서 키폰 연결 부품을 쓸 수 있는지, 못 쓰면 까닭을 읽는다', () => {
      expect(
        parseHelperLine('{"type":"ready","available":true,"reason":null,"message":null}'),
      ).toStrictEqual({ type: 'ready', available: true });
      expect(
        parseHelperLine(
          '{"type":"ready","available":false,"reason":"notInstalled","message":"부품이 없다"}',
        ),
      ).toStrictEqual({ type: 'ready', available: false, reason: 'notInstalled' });
      expect(
        parseHelperLine(
          '{"type":"ready","available":false,"reason":"failed","message":"부품을 올리지 못했다"}',
        ),
      ).toStrictEqual({ type: 'ready', available: false, reason: 'failed' });
    });

    it('부품을 못 쓰는 까닭을 모르면 올리지 못한 것으로 읽는다', () => {
      expect(parseHelperLine('{"type":"ready","available":false}')).toStrictEqual({
        type: 'ready',
        available: false,
        reason: 'failed',
      });
      expect(
        parseHelperLine('{"type":"ready","available":false,"reason":"unheard"}'),
      ).toStrictEqual({ type: 'ready', available: false, reason: 'failed' });
    });

    it('로그인 결과: 됐는지, 안 됐으면 까닭. 모르는 까닭은 그 밖의 실패로 읽는다', () => {
      expect(
        parseHelperLine('{"type":"login","ok":true,"status":"1","exten":"3877"}'),
      ).toStrictEqual({ type: 'login', ok: true, exten: '3877' });
      expect(
        parseHelperLine('{"type":"login","ok":false,"status":"-2","reason":"wrongPassword"}'),
      ).toStrictEqual({ type: 'login', ok: false, reason: 'wrongPassword' });
      expect(
        parseHelperLine('{"type":"login","ok":false,"status":"-1","reason":"notFound"}'),
      ).toStrictEqual({ type: 'login', ok: false, reason: 'notFound' });
      expect(
        parseHelperLine(
          '{"type":"login","ok":false,"status":"-1","reason":"inUse","message":"ANOTHER_LOGINED"}',
        ),
      ).toStrictEqual({ type: 'login', ok: false, reason: 'inUse' });
      expect(
        parseHelperLine('{"type":"login","ok":false,"status":"-9","reason":"somethingNew"}'),
      ).toStrictEqual({ type: 'login', ok: false, reason: 'failed' });
      expect(parseHelperLine('{"type":"login"}')).toStrictEqual({
        type: 'login',
        ok: false,
        reason: 'failed',
      });
    });

    it('받음: 상대 번호를 읽는다. 없거나 글자가 아니거나 터무니없이 길면 모르는 것으로 둔다', () => {
      expect(
        parseHelperLine(
          '{"type":"answered","callerNumber":"01012345678","uniqueId":"1.1","rang":true}',
        ),
      ).toStrictEqual({ type: 'answered', callerNumber: '01012345678' });
      for (const callerNumber of ['null', '""', '1012345678', `"${'1'.repeat(33)}"`]) {
        expect(parseHelperLine(`{"type":"answered","callerNumber":${callerNumber}}`)).toStrictEqual(
          { type: 'answered', callerNumber: null },
        );
      }
    });

    it('끝: 받은 통화였는지를 읽는다', () => {
      expect(
        parseHelperLine('{"type":"ended","uniqueId":"1.1","answered":true,"cause":"16"}'),
      ).toStrictEqual({ type: 'ended', answered: true });
      expect(parseHelperLine('{"type":"ended","uniqueId":"1.1","answered":false}')).toStrictEqual({
        type: 'ended',
        answered: false,
      });
    });

    it('녹음을 시작하라고 시킨 결과를 읽는다. 끝낸 결과는 쓰지 않는다', () => {
      expect(parseHelperLine('{"type":"record","action":"start","ok":true}')).toStrictEqual({
        type: 'record',
        ok: true,
      });
      expect(parseHelperLine('{"type":"record","action":"start","ok":false}')).toStrictEqual({
        type: 'record',
        ok: false,
      });
      expect(parseHelperLine('{"type":"record","action":"stop","ok":true}')).toBeNull();
      expect(parseHelperLine('{"type":"login","ok":true,"exten":null}')).toStrictEqual({
        type: 'login',
        ok: true,
        exten: null,
      });
    });

    it('끊김과 보조 프로그램 안의 문제를 읽는다. 문제의 내용은 화면까지 가져가지 않는다', () => {
      expect(parseHelperLine('{"type":"disconnected"}')).toStrictEqual({ type: 'disconnected' });
      expect(
        parseHelperLine('{"type":"error","reason":"keyphone","message":"안에서 난 문제"}'),
      ).toStrictEqual({ type: 'error' });
    });

    it('상담 창이 쓰지 않는 알림과 JSON 이 아닌 줄은 버린다', () => {
      for (const line of [
        '{"type":"ring","callerNumber":"01012345678","uniqueId":"1.1"}',
        '{"type":"commandResult","data":"CMDRESULT|CMD:MONITOR"}',
        '{"type":"other","name":"x","data":"y"}',
        '{"available":true}',
        '["ready"]',
        '"ready"',
        'null',
        '',
        '준비됨',
      ]) {
        expect(parseHelperLine(line)).toBeNull();
      }
    });

    it('main 이 만드는 알림(이 PC 에 없음 · 띄우지 못함 · 꺼짐)은 보조 프로그램이 보내도 받지 않는다', () => {
      expect(parseHelperLine('{"type":"missing"}')).toBeNull();
      expect(parseHelperLine('{"type":"blocked"}')).toBeNull();
      expect(parseHelperLine('{"type":"exited"}')).toBeNull();
    });
  });

  describe('main 이 상담 창에 넘긴 것', () => {
    it('이 PC 에 없음 · 띄우지 못함 · 꺼짐도 읽는다', () => {
      expect(toKeyphoneEvent({ type: 'missing' })).toStrictEqual({ type: 'missing' });
      expect(toKeyphoneEvent({ type: 'blocked' })).toStrictEqual({ type: 'blocked' });
      expect(toKeyphoneEvent({ type: 'exited' })).toStrictEqual({ type: 'exited' });
    });

    it('정해 둔 칸만 옮겨 적는다', () => {
      expect(toKeyphoneEvent({ type: 'login', ok: true, password: 'centrex-pass1' })).toStrictEqual(
        { type: 'login', ok: true, exten: null },
      );
    });

    it('모양이 다른 것은 버린다', () => {
      for (const value of [null, undefined, 'ready', 1, [], { type: 'unknown' }, {}]) {
        expect(toKeyphoneEvent(value)).toBeNull();
      }
    });
  });

  describe('상담 창이 시키는 것', () => {
    it('키폰에 로그인하라는 것과 녹음을 시작하라는 것만 받는다', () => {
      expect(
        isKeyphoneCommand({ type: 'login', id: '07012340002', password: 'centrex-pass1' }),
      ).toBe(true);
      expect(isKeyphoneCommand({ type: 'startRecord' })).toBe(true);
    });

    it('번호나 비밀번호가 없거나, 글자가 아니거나, 터무니없이 길면 받지 않는다', () => {
      for (const command of [
        { type: 'login', id: '07012340002' },
        { type: 'login', password: 'centrex-pass1' },
        { type: 'login', id: '', password: 'centrex-pass1' },
        { type: 'login', id: '07012340002', password: '' },
        { type: 'login', id: 7012340002, password: 'centrex-pass1' },
        { type: 'login', id: '0'.repeat(33), password: 'centrex-pass1' },
        { type: 'login', id: '07012340002', password: 'x'.repeat(129) },
        { type: 'quit' },
        { type: 'stopRecord' },
        null,
        'login',
      ]) {
        expect(isKeyphoneCommand(command)).toBe(false);
      }
    });
  });
});
