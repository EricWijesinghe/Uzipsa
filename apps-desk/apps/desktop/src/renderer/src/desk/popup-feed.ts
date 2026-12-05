import { t } from '@desk/ui';

import { phaseOf, whereOf } from '../live/live-data';

import type { PopupAction, PopupCard, PopupFeed, PopupLastCall } from '../../../shared/popup';
import type { MyCard } from '../live/live-data';
import type { LiveStore } from '../live/live-store';
import type { CallTabsStore } from './call-tabs-store';
import type { CallCard } from '@desk/api';

export interface PopupFeedOptions {
  readonly live: LiveStore;
  readonly tabs: CallTabsStore;
  // 알림창에 보일 카드를 넘긴다. main 을 거쳐 알림창으로 간다.
  readonly show: (feed: PopupFeed) => void;
  // 알림창에서 한 일을 듣는다.
  readonly onAction: (listener: (action: PopupAction) => void) => () => void;
  // 상담 화면을 앞에 놓는다(다른 화면을 보고 있었으면 옮긴다).
  readonly showDesk: () => void;
}

// 같은 번호로 마지막에 온 통화. 알림창에는 이 한 건만 보인다.
function lastCallOf(card: CallCard): PopupLastCall | null {
  const last = card.history?.recent[0];
  return last === undefined
    ? null
    : {
        startedAt: last.startedAt.getTime(),
        status: last.status,
        answeredByName: last.answeredByName,
        memo: last.memo,
      };
}

// 서버 시각과 PC 시각의 차이가 이만큼 달라졌을 때만 새로 알린다. 잴 때마다 몇 ms 씩 흔들린다.
const CLOCK_TOLERANCE_MS = 500;

// 울림 알림창(화면 오른쪽 아래의 작은 창)에 보일 카드를 정해서 넘긴다.
// 알림창은 서버를 부르지 않는다. 상담 창이 쥐고 있는 내 자리의 통화 가운데 탭으로 열려 있는 것을 보이고,
// 상담사가 알림창에서 닫았거나 눌러서 상담 창으로 온 것은 뺀다. 돌려주는 함수를 부르면 그만둔다.
export function startPopupFeed(options: PopupFeedOptions): () => void {
  const { live, tabs } = options;
  // 알림창에서 닫은 통화. 내 자리에서 다시 울리면 다시 뜬다.
  const dismissed = new Set<number>();
  // 지금 내 자리에서 울리고 있는 통화. 울리기 시작한 순간을 알아보는 데 쓴다.
  const ringing = new Set<number>();
  // 탭으로 열린 적이 있는 통화. 그 탭을 닫으면 알림창에서도 닫은 것으로 친다.
  const opened = new Set<number>();
  let clockOffsetMs = 0;
  let sent = '';

  // 상태 옆에 붙는 말: 넘어갔거나 다른 자리가 받았으면 그 자리, 끝난 통화면 받은 사람.
  function statusDetailOf(mine: MyCard): string | null {
    const phase = phaseOf(mine);
    if (phase === 'PASSED' || phase === 'TAKEN') {
      return whereOf(mine, live.getState().calls);
    }
    if (phase === 'ANSWERED') {
      return mine.card.answeredVia === 'MOBILE' ? t('휴대폰') : mine.card.answeredByName;
    }
    return null;
  }

  function toCard(mine: MyCard): PopupCard {
    const { card } = mine;
    const { calls } = live.getState();
    const call = calls.find((each) => each.callId === card.callId);
    const status = phaseOf(mine);
    return {
      callId: card.callId,
      status,
      statusDetail: statusDetailOf(mine),
      // 받은 시각은 우리 서버의 시계로 잰 것을 쓴다. 통화 시작 시각은 업체의 시계다.
      ringingSince: (call?.receivedAt ?? card.startedAt).getTime(),
      talkingSince: card.answeredAt?.getTime() ?? null,
      pickedUp: card.pickedUp,
      seat: card.myPhone?.label ?? null,
      brandName: card.brandName,
      regionName: card.regionName,
      district: card.district,
      inflowSourceName: card.inflowSourceName,
      virtualNumber: card.virtualNumber,
      callerNumber: card.callerNumber,
      previousCallCount: card.history?.previousCallCount ?? 0,
      lastCall: lastCallOf(card),
    };
  }

  // 내 자리에서 울리기 시작한 통화를 알아본다. 탭이 닫혀 있는 통화도 같이 본다 — 탭이 있을 때만 보면,
  // 울리는 중에 탭을 닫은 통화가 다른 자리로 넘어갔다 돌아와도 "계속 울리던 것"으로 남아 다시 뜨지 않는다.
  function followRinging(): void {
    for (const mine of live.getState().cards) {
      const { callId } = mine.card;
      if (phaseOf(mine) !== 'RINGING') {
        ringing.delete(callId);
      } else if (!ringing.has(callId)) {
        ringing.add(callId);
        dismissed.delete(callId);
      }
    }
  }

  function forget(known: ReadonlySet<number>, ...marks: Set<number>[]): void {
    for (const mark of marks) {
      for (const callId of mark) {
        if (!known.has(callId)) {
          mark.delete(callId);
        }
      }
    }
  }

  function sync(): void {
    followRinging();
    const open = new Set<number>();
    const cards: PopupCard[] = [];
    for (const tab of tabs.getState().tabs) {
      if (tab.kind !== 'live') {
        continue;
      }
      const { callId, mine } = tab;
      open.add(callId);
      opened.add(callId);
      if (!dismissed.has(callId)) {
        cards.push(toCard(mine));
      }
    }
    // 탭을 닫은 순간에 한 번만 닫은 것으로 친다. 볼 때마다 다시 치면 그 뒤에 다시 울려도 닫힌 채로 남는다.
    for (const callId of opened) {
      if (!open.has(callId)) {
        opened.delete(callId);
        dismissed.add(callId);
      }
    }
    // 없어진 통화의 표시는 지운다(로그아웃 · 다시 맞춘 뒤).
    forget(
      new Set(live.getState().cards.map((mine) => mine.card.callId)),
      dismissed,
      ringing,
      opened,
    );

    const offset = live.now().getTime() - Date.now();
    if (Math.abs(offset - clockOffsetMs) > CLOCK_TOLERANCE_MS) {
      clockOffsetMs = offset;
    }
    const feed: PopupFeed = { cards, clockOffsetMs };
    const key = JSON.stringify(feed);
    if (key !== sent) {
      sent = key;
      options.show(feed);
    }
  }

  const stops = [
    tabs.subscribe(sync),
    live.subscribe(sync),
    // 울리던 통화가 또 울렸다(끝 신호 없이 다시 걸려 왔거나 그룹을 한 바퀴 돌아왔다). 닫아 둔 카드도 다시 보인다.
    live.onRing((callId) => {
      dismissed.delete(callId);
      sync();
    }),
    options.onAction((action) => {
      if (action.type === 'retry') {
        live.retry();
        return;
      }
      if (action.type === 'close') {
        dismissed.add(action.callId);
        sync();
        return;
      }
      // 눌러서 상담 창으로 왔으면 본 것이다. 그 카드는 닫고 그 통화의 탭을 앞에 놓는다.
      if (action.callId !== null) {
        dismissed.add(action.callId);
        tabs.open(action.callId);
      }
      options.showDesk();
      sync();
    }),
  ];
  sync();

  return () => {
    for (const stop of stops) {
      stop();
    }
  };
}
