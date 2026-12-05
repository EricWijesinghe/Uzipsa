import { formatPhone, t } from '@desk/ui';

import { SEARCH_PATH } from '../shell/pages';

import type { CallStatus } from '@desk/api';
import type { IconName, StatusTone } from '@desk/ui';

interface StatusLook {
  readonly tone: StatusTone;
  readonly label: string;
  readonly icon: IconName;
}

export const STATUS_LOOK: Readonly<Record<CallStatus, StatusLook>> = {
  RINGING: { tone: 'ring', label: '울리는 중', icon: 'phone-in' },
  ANSWERED: { tone: 'ok', label: '받음', icon: 'phone-in' },
  MISSED: { tone: 'miss', label: '부재중', icon: 'phone-missed' },
  UNKNOWN: { tone: 'neutral', label: '결과 미확인', icon: 'clock' },
};

// 번호를 숨기고 건 전화는 서버가 번호를 비워 보낸다.
export function callerLabel(callerNumber: string | null): string {
  return callerNumber === null ? t('발신번호 표시 제한') : formatPhone(callerNumber);
}

// 받자마자 읽을 인사말. 브랜드와 지역을 다 알 때만 만든다.
export function greetingOf(brandName: string | null, regionName: string | null): string | null {
  return brandName === null || regionName === null
    ? null
    : `안녕하세요, ${brandName} ${regionName} 상담팀입니다.`;
}

// 통화 시간은 업체가 두 가지로 준다(어느 쪽이 맞는지 규격에 없다). 있는 쪽을 쓴다.
export function talkSeconds(call: {
  readonly inDurationSec: number | null;
  readonly outDurationSec: number | null;
}): number {
  const out = call.outDurationSec ?? 0;
  return out > 0 ? out : (call.inDurationSec ?? 0);
}

// 이 번호의 지난 통화를 모아 보는 검색 화면.
export function searchPathOf(callerNumber: string): string {
  return `${SEARCH_PATH}?callerNumber=${encodeURIComponent(callerNumber)}`;
}
