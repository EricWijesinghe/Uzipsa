import { serverMessages } from '@desk/api/testing';

import { QUOTES } from './test-desk';

import type { DeskFixture } from './test-desk';

// 견본의 울림 카드 101: 광주(3) · 가브랜드(1) · 네이버(5). 104 는 모르는 050 이라 지역 · 브랜드가 없다.
export const RING_101 = serverMessages.callRing;
export const RING_104 = serverMessages.callRingBare;
// 목포(4) · 나브랜드(2) · 유입 경로 없음으로 온 둘째 통화.
export const RING_102 = {
  ...RING_101,
  payload: {
    ...RING_101.payload,
    callId: 102,
    regionId: 'mokpo',
    regionName: '목포',
    brandId: 2,
    brandName: '나브랜드',
    inflowSourceId: null,
    inflowSourceName: null,
  },
};

// 서버에 물은 견적 조건들.
export function asked(fixture: DeskFixture): Record<string, string>[] {
  return fixture.server.requests
    .filter((request) => request.path === QUOTES)
    .map((request) => Object.fromEntries(request.query));
}

export const FIRST = { pyeong: '32', condition: 'NEW_BUILD', housingType: 'APARTMENT' };
