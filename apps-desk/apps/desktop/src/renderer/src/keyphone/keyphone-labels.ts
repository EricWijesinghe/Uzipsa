import { t } from '@desk/ui';

import type { KeyphoneLink } from './keyphone-state';
import type { StatusTone } from '@desk/ui';

const NOT_LINKED = '키폰 연결 안 됨';

// 상태 표시줄과 제목 줄의 자리 표시가 같은 말을 쓴다. none 은 보일 말이 없다.
export const KEYPHONE_LABELS: Readonly<Record<KeyphoneLink, string | null>> = {
  none: null,
  connecting: '키폰 연결하는 중',
  on: '키폰 연결됨',
  off: '키폰 연결 끊김',
  occupied: NOT_LINKED,
  absent: NOT_LINKED,
  blocked: NOT_LINKED,
  missing: NOT_LINKED,
  broken: NOT_LINKED,
  rejected: NOT_LINKED,
  unknown: NOT_LINKED,
  unstable: NOT_LINKED,
};

export const KEYPHONE_TONES: Readonly<Record<KeyphoneLink, StatusTone>> = {
  none: 'neutral',
  connecting: 'warn',
  on: 'ok',
  off: 'miss',
  occupied: 'miss',
  absent: 'miss',
  blocked: 'miss',
  missing: 'miss',
  broken: 'miss',
  rejected: 'miss',
  unknown: 'miss',
  unstable: 'miss',
};

// 붙어 있지 못할 때 정보 막대와 설정에 적는 말. 어느 경우든 "다시 연결"로 다시 해 볼 수 있다 —
// 부품을 등록하거나 비밀번호를 고친 뒤 프로그램을 껐다 켜지 않아도 되게 한다.
export interface KeyphoneTrouble {
  readonly title: string;
  // 설정의 "키폰 연결" 줄에서는 제목 대신 이 짧은 말을 앞에 둔다.
  readonly short: string;
  readonly description: string;
}

function notLinked(description: string): KeyphoneTrouble {
  return { title: NOT_LINKED, short: '연결 안 됨', description };
}

const TROUBLES: Readonly<Partial<Record<KeyphoneLink, KeyphoneTrouble>>> = {
  off: {
    title: '키폰 연결 끊김',
    short: '끊김',
    description: '통화 중 표시와 녹음이 안 돼요',
  },
  absent: notLinked('키폰 연결 프로그램이 없어요. 프로그램을 다시 설치해 주세요'),
  blocked: notLinked(
    '키폰 연결 프로그램을 실행하지 못했어요. Windows 보안이나 백신이 막았는지 확인해 주세요',
  ),
  missing: notLinked('이 PC에 키폰 연결 부품이 없어요'),
  broken: notLinked('키폰 연결 부품을 시작하지 못했어요'),
  rejected: notLinked('키폰 비밀번호가 달라요. 관리자에게 알려 주세요'),
  unknown: notLinked('없는 키폰 번호예요. 관리자에게 알려 주세요'),
  unstable: notLinked('키폰 연결이 자꾸 끊겨요. IQ200이 켜져 있으면 꺼 주세요'),
  occupied: notLinked('이 키폰을 다른 프로그램이 쓰고 있어요. IQ200을 끄면 스스로 연결돼요'),
};

export function troubleOf(link: KeyphoneLink): KeyphoneTrouble | null {
  const trouble = TROUBLES[link];
  return trouble === undefined
    ? null
    : { title: t(trouble.title), short: t(trouble.short), description: t(trouble.description) };
}

export function keyphoneLabel(link: KeyphoneLink): string | null {
  const label = KEYPHONE_LABELS[link];
  return label === null ? null : t(label);
}
