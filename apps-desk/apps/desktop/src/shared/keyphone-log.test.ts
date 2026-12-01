import { describe, expect, it } from 'vitest';

import { describeHelperLine } from './keyphone-log';

describe('보조 프로그램이 쓴 줄에서 연결 기록에 남길 말', () => {
  it('떴는지, 부품을 못 쓰면 까닭을 남긴다', () => {
    expect(
      describeHelperLine('{"type":"ready","available":true,"reason":null,"message":null}'),
    ).toBe('보조 프로그램 준비됨');
    expect(
      describeHelperLine(
        '{"type":"ready","available":false,"reason":"notInstalled","message":"설치돼 있지 않아요 (0x80040154)"}',
      ),
    ).toBe(
      '키폰 연결 부품을 쓸 수 없음 reason=notInstalled message=설치돼 있지 않아요 (0x80040154)',
    );
  });

  it('로그인을 시킨 것과 그 결과를 남긴다', () => {
    expect(describeHelperLine('{"type":"loginSent","seed":true,"result":"True"}')).toBe(
      '로그인 요청 seed=true result=True',
    );
    expect(
      describeHelperLine(
        '{"type":"login","ok":true,"status":"1","exten":"3321","peer":"101a3321"}',
      ),
    ).toBe('로그인됨 status=1 exten=3321 peer=101a3321');
    expect(
      describeHelperLine(
        '{"type":"login","ok":false,"status":"-1","reason":"notFound","message":"NotFound"}',
      ),
    ).toBe('로그인 실패 status=-1 reason=notFound message=NotFound');
    expect(
      describeHelperLine(
        '{"type":"login","ok":false,"status":"0","reason":"failed","message":null}',
      ),
    ).toBe('로그인 실패 status=0 reason=failed');
    expect(
      describeHelperLine(
        '{"type":"login","ok":false,"status":null,"reason":"wrongPassword","message":"Password Incorrect!"}',
      ),
    ).toBe('로그인 실패 reason=wrongPassword message=Password Incorrect!');
    expect(
      describeHelperLine(
        '{"type":"login","ok":false,"status":"-1","reason":"inUse","message":"ANOTHER_LOGINED"}',
      ),
    ).toBe('로그인 실패 status=-1 reason=inUse message=ANOTHER_LOGINED');
  });

  it('끊김 · 명령 오류 · 보조 프로그램 안의 문제를 남긴다', () => {
    expect(describeHelperLine('{"type":"disconnected"}')).toBe('키폰과 끊김');
    expect(
      describeHelperLine('{"type":"commandError","command":"Connect","data":"connect fail"}'),
    ).toBe('명령 오류 command=Connect data=connect fail');
    expect(
      describeHelperLine('{"type":"error","reason":"keyphone","message":"LoginServer: 실패"}'),
    ).toBe('보조 프로그램 오류 reason=keyphone message=LoginServer: 실패');
    expect(describeHelperLine('{"type":"error","reason":"badCommand"}')).toBe(
      '보조 프로그램 오류 reason=badCommand',
    );
  });

  it('그 밖의 알림은 무엇이 왔는지만 남긴다. 내용은 남기지 않는다', () => {
    expect(
      describeHelperLine(
        '{"type":"other","name":"Sms","data":"RECVSMS|FROM:01012345678|MESSAGE:안녕"}',
      ),
    ).toBe('그 밖의 알림 name=Sms');
  });

  it('통화에 관한 줄은 남기지 않는다', () => {
    for (const line of [
      '{"type":"ring","callerNumber":"01012345678","uniqueId":"5.1"}',
      '{"type":"answered","callerNumber":"01012345678","uniqueId":"5.1","rang":true}',
      '{"type":"ended","uniqueId":"5.1","answered":true,"cause":"16"}',
      '{"type":"record","action":"start","ok":true}',
      '{"type":"commandResult","data":"CMDRESULT|CMD:MONITOR|ACT:START|RES:OK"}',
    ]) {
      expect(describeHelperLine(line)).toBeNull();
    }
  });

  it('빈 줄과 모양이 다른 값은 남기지 않고, 읽지 못한 줄은 앞부분만 남긴다', () => {
    expect(describeHelperLine('')).toBeNull();
    expect(describeHelperLine('  ')).toBeNull();
    expect(describeHelperLine('["ready"]')).toBeNull();
    expect(describeHelperLine('{"type":"unheard"}')).toBeNull();
    expect(describeHelperLine('Unhandled Exception: System.IO.IOException')).toBe(
      '읽지 못한 줄 Unhandled Exception: System.IO.IOException',
    );
    expect(describeHelperLine('x'.repeat(1000))).toHaveLength('읽지 못한 줄 '.length + 200);
  });

  it('값이 길면 잘라 남긴다', () => {
    const line = JSON.stringify({ type: 'error', reason: 'keyphone', message: 'x'.repeat(1000) });

    expect(describeHelperLine(line)).toBe(
      `보조 프로그램 오류 reason=keyphone message=${'x'.repeat(200)}`,
    );
  });
});
