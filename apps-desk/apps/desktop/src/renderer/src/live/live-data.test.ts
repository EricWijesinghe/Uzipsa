import { describe, expect, it } from 'vitest';

import {
  applyMessage,
  applySnapshot,
  dropExpired,
  elapsedSeconds,
  isUnlocated,
  nextExpiry,
  NO_LIVE_DATA,
  patchCard,
  settleCard,
  staleCardIds,
} from './live-data';
import {
  after,
  card,
  cardMessage,
  detail,
  liveCall,
  removeMessage,
  T,
  upsertMessage,
} from './test-live';

import type { LiveData } from './live-data';
import type { CallCard, CallMessage, LiveCall, LiveSnapshot } from '@desk/api';

function receive(messages: readonly CallMessage[], start: LiveData = NO_LIVE_DATA): LiveData {
  return messages.reduce(applyMessage, start);
}

function snapshot(calls: readonly LiveCall[], myCards: readonly CallCard[]): LiveSnapshot {
  return { serverTime: T, live: [...calls], myCards: [...myCards] };
}

describe('메시지 반영', () => {
  it('내 자리가 울리면 카드가 생긴다', () => {
    const data = receive([cardMessage('CALL_RING', card(101))]);

    expect(data.cards).toStrictEqual([{ card: card(101), passed: false }]);
  });

  it('다른 자리로 넘어가면 카드는 남고 넘어갔다고 표시한다. 다시 울리면 표시를 푼다', () => {
    const passed = receive([
      cardMessage('CALL_RING', card(101)),
      cardMessage('CALL_PASSED', card(101)),
    ]);

    expect(passed.cards).toStrictEqual([{ card: card(101), passed: true }]);

    const back = receive([cardMessage('CALL_RING', card(101))], passed);

    expect(back.cards).toStrictEqual([{ card: card(101), passed: false }]);
  });

  it('내 키폰이 받으면 카드를 고친다. 넘어갔다고 표시했던 카드면 표시를 푼다', () => {
    const talking = card(101, { answeredAt: after(8), answeredByName: '김상담' });
    const data = receive([
      cardMessage('CALL_RING', card(101)),
      cardMessage('CALL_PASSED', card(101)),
      cardMessage('CALL_ANSWERED', talking),
    ]);

    expect(data.cards).toStrictEqual([{ card: talking, passed: false }]);
  });

  it('내 자리에서 울린 적 없는 통화를 받으면(당겨받음) 그때 카드가 생긴다', () => {
    const picked = card(102, { answeredAt: after(8), pickedUp: true });
    const data = receive([
      cardMessage('CALL_RING', card(101)),
      cardMessage('CALL_ANSWERED', picked),
    ]);

    expect(data.cards).toStrictEqual([
      { card: card(101), passed: false },
      { card: picked, passed: false },
    ]);
  });

  it('카드 내용이 바뀌면 고친다. 넘어갔는지는 그대로다', () => {
    const data = receive([
      cardMessage('CALL_RING', card(101, { brandName: null })),
      cardMessage('CALL_PASSED', card(101, { brandName: null })),
      cardMessage('CALL_UPDATED', card(101, { brandName: '나브랜드' })),
    ]);

    expect(data.cards).toStrictEqual([
      { card: card(101, { brandName: '나브랜드' }), passed: true },
    ]);
  });

  it('통화가 끝나도 카드는 닫지 않는다. 결과만 바뀐다', () => {
    const ended = card(101, { status: 'ANSWERED', answeredByName: '김상담' });
    const data = receive([cardMessage('CALL_RING', card(101)), cardMessage('CALL_ENDED', ended)]);

    expect(data.cards).toStrictEqual([{ card: ended, passed: false }]);
  });

  // 카드는 프로그램을 다시 켜면 빈다. 그 뒤에 누가 지난 통화를 고치면 끝난 통화의 탭과 알림창이 새로 떴다.
  it('카드가 없는 통화의 고침 · 끝은 카드를 만들지 않는다', () => {
    const start: LiveData = { calls: [], cards: [{ card: card(102), passed: false }] };

    const updated = receive(
      [cardMessage('CALL_UPDATED', card(101, { brandName: '나브랜드' }))],
      start,
    );
    const ended = receive([cardMessage('CALL_ENDED', card(101, { status: 'ANSWERED' }))], start);

    expect(updated).toBe(start);
    expect(ended).toBe(start);
  });

  it('카드는 울린 순서대로 쌓인다. 고쳐도 자리가 바뀌지 않는다', () => {
    const data = receive([
      cardMessage('CALL_RING', card(101)),
      cardMessage('CALL_RING', card(102)),
      cardMessage('CALL_ENDED', card(101, { status: 'MISSED' })),
    ]);

    expect(data.cards.map((mine) => mine.card.callId)).toStrictEqual([101, 102]);
  });

  it('실시간 목록에 넣고, 고치고, 뺀다', () => {
    const added = receive([upsertMessage(liveCall(101)), upsertMessage(liveCall(102))]);

    expect(added.calls.map((call) => call.callId)).toStrictEqual([101, 102]);

    const moved = liveCall(101, { currentPhoneLabel: '자리 3', currentUserName: '박상담' });
    const changed = receive([upsertMessage(moved)], added);

    expect(changed.calls).toStrictEqual([moved, liveCall(102)]);

    const removed = receive([removeMessage(101)], changed);

    expect(removed.calls).toStrictEqual([liveCall(102)]);
  });

  it('목록 메시지는 카드를, 카드 메시지는 목록을 건드리지 않는다', () => {
    const start: LiveData = { calls: [liveCall(101)], cards: [{ card: card(101), passed: false }] };

    expect(receive([removeMessage(101)], start).cards).toBe(start.cards);
    expect(receive([cardMessage('CALL_ENDED', card(101, { status: 'MISSED' }))], start).calls).toBe(
      start.calls,
    );
  });
});

describe('서버와 맞추기', () => {
  it('목록은 받아 온 것으로 통째로 바꾼다', () => {
    const start: LiveData = { calls: [liveCall(101), liveCall(102)], cards: [] };

    expect(applySnapshot(start, snapshot([liveCall(103)], [])).calls).toStrictEqual([
      liveCall(103),
    ]);
  });

  it('지금 울리는 카드는 받아 온 것으로 고치고, 처음 보는 카드는 더한다', () => {
    const start: LiveData = {
      calls: [],
      cards: [{ card: card(101, { brandName: null }), passed: false }],
    };

    const data = applySnapshot(
      start,
      snapshot([liveCall(101), liveCall(102)], [card(101), card(102)]),
    );

    expect(data.cards).toStrictEqual([
      { card: card(101), passed: false },
      { card: card(102), passed: false },
    ]);
  });

  it('지금 다른 자리에서 울리고 있으면 넘어간 것으로 본다', () => {
    const elsewhere = liveCall(101, { currentPhoneLabel: '자리 3', currentUserName: '박상담' });

    const data = applySnapshot(NO_LIVE_DATA, snapshot([elsewhere], [card(101)]));

    expect(data.cards).toStrictEqual([{ card: card(101), passed: true }]);
  });

  it('끝난 통화의 카드는 받아 온 것에 없어도 남는다 — 상담사가 닫는다', () => {
    const ended = { card: card(101, { status: 'ANSWERED' }), passed: false };
    const start: LiveData = { calls: [], cards: [ended] };

    expect(applySnapshot(start, snapshot([], [])).cards).toStrictEqual([ended]);
  });

  it('울리는 것으로 남았는데 받아 온 것에 없는 카드를 골라낸다', () => {
    const start: LiveData = {
      calls: [],
      cards: [
        { card: card(101), passed: false },
        { card: card(102), passed: true },
        { card: card(103, { status: 'MISSED' }), passed: false },
      ],
    };

    expect(staleCardIds(start, snapshot([liveCall(101)], [card(101)]))).toStrictEqual([102]);
  });
});

describe('끊긴 동안 끝난 통화의 카드 맞추기', () => {
  it('결과와 받은 사람을 옮긴다. 내 자리 키폰 · 오늘 수신 수는 카드의 것을 둔다', () => {
    const start: LiveData = { calls: [], cards: [{ card: card(101), passed: true }] };

    expect(settleCard(start, detail(101)).cards).toStrictEqual([
      {
        card: card(101, {
          status: 'ANSWERED',
          brandId: 2,
          brandName: '나브랜드',
          answeredByName: '박상담',
          answeredVia: 'KEYPHONE',
        }),
        passed: true,
      },
    ]);
  });

  it('아직 울리는 통화면 그대로 둔다', () => {
    const start: LiveData = { calls: [], cards: [{ card: card(101), passed: false }] };

    expect(settleCard(start, detail(101, { status: 'RINGING' }))).toBe(start);
  });

  it('그 사이 끝났다고 온 카드는 되돌리지 않는다', () => {
    const start: LiveData = {
      calls: [],
      cards: [{ card: card(101, { status: 'MISSED' }), passed: false }],
    };

    expect(settleCard(start, detail(101))).toBe(start);
  });

  it('없는 카드는 만들지 않는다', () => {
    expect(settleCard(NO_LIVE_DATA, detail(101))).toBe(NO_LIVE_DATA);
  });
});

describe('상담사가 고친 칸을 카드에 옮기기', () => {
  it('그 카드의 고친 칸만 바꾼다. 다른 칸과 다른 카드는 그대로다', () => {
    const start: LiveData = {
      calls: [],
      cards: [
        { card: card(101, { status: 'ANSWERED', brandName: null, brandId: null }), passed: false },
        { card: card(102), passed: true },
      ],
    };

    const next = patchCard(start, 101, { brandId: 2, brandName: '나브랜드' });

    expect(next.cards[0]?.card).toStrictEqual(
      card(101, { status: 'ANSWERED', brandId: 2, brandName: '나브랜드' }),
    );
    expect(next.cards[1]).toBe(start.cards[1]);
  });

  it('없는 카드는 만들지 않는다', () => {
    const start: LiveData = { calls: [], cards: [{ card: card(101), passed: false }] };

    expect(patchCard(start, 999, { brandName: '나브랜드' })).toBe(start);
  });
});

describe('서버 시각으로 세는 것', () => {
  it('빠질 시각이 지난 통화를 목록에서 뺀다. 그 시각이 되는 순간에 뺀다', () => {
    const start: LiveData = {
      calls: [
        liveCall(101, { visibleUntil: after(90) }),
        liveCall(102, { visibleUntil: after(120) }),
      ],
      cards: [],
    };

    expect(dropExpired(start, after(89))).toBe(start);
    expect(dropExpired(start, after(90)).calls.map((call) => call.callId)).toStrictEqual([102]);
    expect(dropExpired(start, after(120)).calls).toStrictEqual([]);
  });

  it('다음으로 빠질 시각을 안다', () => {
    const calls = [
      liveCall(101, { visibleUntil: after(120) }),
      liveCall(102, { visibleUntil: after(90) }),
    ];

    expect(nextExpiry({ calls, cards: [] })).toStrictEqual(after(90));
    expect(nextExpiry(NO_LIVE_DATA)).toBeNull();
  });

  it('받은 지 몇 초인지 센다. 시계가 어긋나 음수가 나오면 0 이다', () => {
    expect(elapsedSeconds(T, after(0))).toBe(0);
    expect(elapsedSeconds(T, new Date(T.getTime() + 12_999))).toBe(12);
    expect(elapsedSeconds(T, after(-3))).toBe(0);
  });

  it('울린 자리를 모르는 통화는 정해진 시각부터 "수신 위치 미확인"이다', () => {
    const unknown = liveCall(103, { unlocatedFrom: after(5), currentPhoneLabel: null });

    expect(isUnlocated(unknown, after(4))).toBe(false);
    expect(isUnlocated(unknown, after(5))).toBe(true);
    expect(isUnlocated(liveCall(101), after(60))).toBe(false);
  });
});
