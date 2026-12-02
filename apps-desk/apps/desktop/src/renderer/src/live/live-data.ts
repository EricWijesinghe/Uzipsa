import type { CallCard, CallDetail, CallMessage, LiveCall, LiveSnapshot } from '@desk/api';

// 내 자리에서 울린 통화의 카드. 통화가 끝나도 남는다 — 상담사가 닫는다.
export interface MyCard {
  readonly card: CallCard;
  // 내 자리에서 울리다 다른 자리로 넘어갔다. 통화가 아직 울리는 동안에만 뜻이 있다.
  readonly passed: boolean;
}

export interface LiveData {
  // 모든 상담사가 보는 "지금 울리는 통화". 받은 순서다.
  readonly calls: readonly LiveCall[];
  readonly cards: readonly MyCard[];
}

export const NO_LIVE_DATA: LiveData = { calls: [], cards: [] };

// 내 카드가 내 자리에서 보면 지금 어떤 모습인가. 서버의 상태는 받았어도 끝나기 전까지 RINGING 이다 —
// 받았다고 알린 때(answeredAt)가 있으면 통화 중이고, 그것이 내 키폰인지 다른 자리인지로 갈린다.
// PASSED: 울리다 다른 자리로 넘어갔다(그 자리에서 받았어도 넘어간 것이다). TAKEN: 내 자리에서 울리던 것을 다른 자리가 당겨받았다.
export type CardPhase =
  'RINGING' | 'PASSED' | 'TALKING' | 'TAKEN' | 'ANSWERED' | 'MISSED' | 'UNKNOWN';

export function phaseOf(mine: MyCard): CardPhase {
  const { card, passed } = mine;
  if (card.status !== 'RINGING') {
    return card.status;
  }
  if (card.answeredAt === null) {
    return passed ? 'PASSED' : 'RINGING';
  }
  // 내가 당겨받은 통화는 내 자리에서 울린 적이 없어, 서버가 받은 키폰을 내 자리로 실어 보낸다.
  if (card.myPhone !== null && card.answeredPhone?.id === card.myPhone.id) {
    return 'TALKING';
  }
  return card.pickedUp ? 'TAKEN' : 'PASSED';
}

// 넘어갔거나 다른 자리가 받은 통화가 지금 있는 곳("자리 3 · 박상담"). 모르면 null.
export function whereOf(mine: MyCard, calls: readonly LiveCall[]): string | null {
  const { card } = mine;
  const call = calls.find((each) => each.callId === card.callId);
  const parts =
    card.answeredAt === null
      ? [call?.currentPhoneLabel, call?.currentUserName]
      : [card.answeredPhone?.label, card.answeredByName];
  const where = parts.filter(Boolean).join(' · ');
  return where === '' ? null : where;
}

function putCall(calls: readonly LiveCall[], call: LiveCall): readonly LiveCall[] {
  return calls.some((existing) => existing.callId === call.callId)
    ? calls.map((existing) => (existing.callId === call.callId ? call : existing))
    : [...calls, call];
}

// passed 가 null 이면 넘어갔는지는 그대로 둔다(새 카드면 넘어가지 않은 것으로 본다).
function putCard(
  cards: readonly MyCard[],
  card: CallCard,
  passed: boolean | null,
): readonly MyCard[] {
  return cards.some((mine) => mine.card.callId === card.callId)
    ? cards.map((mine) =>
        mine.card.callId === card.callId ? { card, passed: passed ?? mine.passed } : mine,
      )
    : [...cards, { card, passed: passed ?? false }];
}

export function applyMessage(data: LiveData, message: CallMessage): LiveData {
  switch (message.type) {
    // 내 키폰이 받았을 때(CALL_ANSWERED)도 내 통화다. 내 자리에서 울린 적 없는 통화(당겨받음)면 카드가 여기서 처음 생긴다.
    case 'CALL_RING':
    case 'CALL_ANSWERED':
      return { ...data, cards: putCard(data.cards, message.payload, false) };
    case 'CALL_PASSED':
      return { ...data, cards: putCard(data.cards, message.payload, true) };
    // 내용 · 결과만 바꾼다. 카드가 없으면 만들지 않는다 — 카드는 프로그램을 다시 켜면 비는데, 그 뒤에 누가 지난 통화를
    // 고치거나 그 통화의 결과가 늦게 정해지면 끝난 통화의 탭과 알림창이 새로 뜬다.
    case 'CALL_UPDATED':
    case 'CALL_ENDED':
      return data.cards.some((mine) => mine.card.callId === message.payload.callId)
        ? { ...data, cards: putCard(data.cards, message.payload, null) }
        : data;
    case 'LIVE_UPSERT':
      return { ...data, calls: putCall(data.calls, message.payload) };
    case 'LIVE_REMOVE':
      return {
        ...data,
        calls: data.calls.filter((call) => call.callId !== message.payload.callId),
      };
  }
}

// 실시간 목록에는 지금 울리는 자리가 이름으로만 온다. 내 자리 이름과 다르면 넘어간 것으로 본다.
function hasPassed(card: CallCard, calls: readonly LiveCall[]): boolean {
  const call = calls.find((candidate) => candidate.callId === card.callId);
  return (
    call !== undefined &&
    card.myPhone !== null &&
    call.currentPhoneLabel !== null &&
    call.currentPhoneLabel !== card.myPhone.label
  );
}

// 붙을 때마다 받는 "지금"으로 맞춘다. 목록은 통째로 바꾸고, 카드는 지금 울리는 것만 고친다 —
// 끝난 통화의 카드는 스냅샷에 없지만 상담사가 닫기 전까지 남아야 한다.
export function applySnapshot(data: LiveData, snapshot: LiveSnapshot): LiveData {
  const cards = snapshot.myCards.reduce<readonly MyCard[]>(
    (merged, card) => putCard(merged, card, hasPassed(card, snapshot.live)),
    data.cards,
  );
  return { calls: snapshot.live, cards };
}

// 화면에는 아직 울리는 것으로 남았는데 스냅샷에는 없는 카드. 끊긴 동안 끝났거나 목록에서 빠졌다.
// 결과는 스냅샷에 없으므로 통화를 따로 물어서 맞춘다.
export function staleCardIds(data: LiveData, snapshot: LiveSnapshot): number[] {
  const ringing = new Set(snapshot.myCards.map((card) => card.callId));
  return data.cards
    .filter((mine) => mine.card.status === 'RINGING' && !ringing.has(mine.card.callId))
    .map((mine) => mine.card.callId);
}

// 따로 물어 온 통화 상세로, 울리는 것으로 남아 있던 카드를 끝난 것으로 맞춘다.
// 울림을 끝남으로 바꾸기만 한다 — 물어본 답이 그 사이 도착한 메시지보다 늦게 와도 카드를 되돌리지 않는다.
// 카드에도 있는 칸만 옮긴다. 내 자리 키폰 · 오늘 수신 수 · 이전 통화는 카드에만 있다.
export function settleCard(data: LiveData, detail: CallDetail): LiveData {
  const ringing = (mine: MyCard): boolean =>
    mine.card.callId === detail.callId && mine.card.status === 'RINGING';
  if (detail.status === 'RINGING' || !data.cards.some(ringing)) {
    return data;
  }
  return {
    ...data,
    cards: data.cards.map((mine) =>
      ringing(mine)
        ? {
            ...mine,
            card: {
              ...mine.card,
              status: detail.status,
              callerNumber: detail.callerNumber,
              virtualNumber: detail.virtualNumber,
              brandId: detail.brandId,
              brandName: detail.brandName,
              regionId: detail.regionId,
              regionName: detail.regionName,
              district: detail.district,
              inflowSourceId: detail.inflowSourceId,
              inflowSourceName: detail.inflowSourceName,
              startedAt: detail.startedAt,
              answeredByName: detail.answeredByName,
              answeredVia: detail.answeredVia,
              pickedUp: detail.pickedUp,
            },
          }
        : mine,
    ),
  };
}

// 상담사가 방금 고친 칸(브랜드 · 받은 사람)을 카드에 바로 반영한다. 서버도 같은 내용을 메시지로 보내 주지만,
// 연결이 끊겨 있으면 오지 않는다. 고친 칸만 바꾼다 — 응답 전체로 덮으면 그 사이 온 메시지(종료 등)를 되돌릴 수 있다.
export function patchCard(data: LiveData, callId: number, changes: Partial<CallCard>): LiveData {
  if (!data.cards.some((mine) => mine.card.callId === callId)) {
    return data;
  }
  return {
    ...data,
    cards: data.cards.map((mine) =>
      mine.card.callId === callId ? { ...mine, card: { ...mine.card, ...changes } } : mine,
    ),
  };
}

// 끝 신호가 오지 않는 통화(050 을 거치지 않은 전화)는 이 시각이 지나면 목록에서 뺀다.
export function dropExpired(data: LiveData, now: Date): LiveData {
  const calls = data.calls.filter((call) => call.visibleUntil.getTime() > now.getTime());
  return calls.length === data.calls.length ? data : { ...data, calls };
}

export function nextExpiry(data: LiveData): Date | null {
  return data.calls.reduce<Date | null>(
    (earliest, call) =>
      earliest === null || call.visibleUntil.getTime() < earliest.getTime()
        ? call.visibleUntil
        : earliest,
    null,
  );
}

// 받은 지(울린 지) 몇 초. PC 시계가 아니라 서버 시각으로 센 "지금"을 넣는다.
export function elapsedSeconds(since: Date, now: Date): number {
  return Math.max(0, Math.floor((now.getTime() - since.getTime()) / 1000));
}

// 받은 지 한참인데 울린 자리를 모르는 통화인가("수신 위치 미확인"). 울렸으면 서버가 이 시각을 비워 보낸다.
export function isUnlocated(call: LiveCall, now: Date): boolean {
  return call.unlocatedFrom !== null && now.getTime() >= call.unlocatedFrom.getTime();
}
