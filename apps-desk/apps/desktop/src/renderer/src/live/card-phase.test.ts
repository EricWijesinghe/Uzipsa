import { describe, expect, it } from 'vitest';

import { applyMessage, NO_LIVE_DATA, phaseOf, settleCard, whereOf } from './live-data';
import { after, card, cardMessage, detail, liveCall } from './test-live';

import type { MyCard } from './live-data';
import type { CallCard } from '@desk/api';

const MY_SEAT = { id: 11, label: '자리 2', number070: '07012340002' };
const SEAT3 = { id: 12, label: '자리 3', number070: '07012340003' };

function mine(changes: Partial<CallCard> = {}, passed = false): MyCard {
  return { card: card(101, changes), passed };
}

// 받았다고 알려 온 카드. 서버의 상태는 끝나기 전까지 RINGING 이다.
function answered(by: typeof MY_SEAT, pickedUp: boolean, passed = false): MyCard {
  return mine(
    { answeredAt: after(6), answeredPhone: by, answeredByName: '박상담', pickedUp },
    passed,
  );
}

describe('카드의 지금 모습', () => {
  it('받기 전에는 내 자리에서 울리는 중이거나, 다른 자리로 넘어간 것이다', () => {
    expect(phaseOf(mine())).toBe('RINGING');
    expect(phaseOf(mine({}, true))).toBe('PASSED');
  });

  it('내 키폰이 받았으면 통화 중이다. 울리다 받았든 당겨받았든 같다', () => {
    expect(phaseOf(answered(MY_SEAT, false))).toBe('TALKING');
    expect(phaseOf(answered(MY_SEAT, true))).toBe('TALKING');
  });

  it('내 자리에서 울리던 것을 다른 자리가 당겨받으면 "다른 자리에서 당겨받음"이다', () => {
    expect(phaseOf(answered(SEAT3, true))).toBe('TAKEN');
  });

  it('넘어간 자리에서 받은 것은 넘어감 그대로다', () => {
    expect(phaseOf(answered(SEAT3, false, true))).toBe('PASSED');
  });

  it('끝난 통화는 서버의 상태 그대로다. 받았던 흔적이 남아 있어도 같다', () => {
    expect(
      phaseOf(mine({ status: 'ANSWERED', answeredAt: after(6), answeredPhone: MY_SEAT })),
    ).toBe('ANSWERED');
    expect(phaseOf(mine({ status: 'MISSED' }, true))).toBe('MISSED');
    expect(phaseOf(mine({ status: 'UNKNOWN' }))).toBe('UNKNOWN');
  });
});

describe('통화가 지금 있는 곳', () => {
  it('받기 전에는 실시간 목록의 지금 울리는 자리다', () => {
    const calls = [liveCall(101, { currentPhoneLabel: '자리 3', currentUserName: '박상담' })];

    expect(whereOf(mine({}, true), calls)).toBe('자리 3 · 박상담');
  });

  it('받은 뒤에는 카드에 실린 받은 자리와 받은 사람이다', () => {
    expect(whereOf(answered(SEAT3, true), [])).toBe('자리 3 · 박상담');
  });

  it('자리에 배정된 사람이 없으면 자리만, 아무것도 모르면 없다고 한다', () => {
    const calls = [liveCall(101, { currentPhoneLabel: '자리 3', currentUserName: null })];

    expect(whereOf(mine({}, true), calls)).toBe('자리 3');
    expect(whereOf(mine({}, true), [])).toBeNull();
  });
});

describe('받음 알림과 카드', () => {
  it('내 자리에서 울린 적 없는 통화를 내가 받으면 카드가 그때 생긴다', () => {
    const picked = card(101, { answeredAt: after(6), answeredPhone: MY_SEAT, pickedUp: true });

    const data = applyMessage(NO_LIVE_DATA, cardMessage('CALL_ANSWERED', picked));

    expect(data.cards.map(phaseOf)).toStrictEqual(['TALKING']);
  });

  it('끊긴 동안 끝난 통화를 맞출 때 당겨받음도 옮긴다', () => {
    const data = { calls: [], cards: [answered(MY_SEAT, false)] };

    const settled = settleCard(data, detail(101, { pickedUp: true }));

    expect(settled.cards[0]?.card).toMatchObject({ status: 'ANSWERED', pickedUp: true });
  });
});
