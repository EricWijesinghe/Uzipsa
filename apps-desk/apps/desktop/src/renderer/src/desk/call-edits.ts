import { errorMessage } from '@desk/api';
import { useToast, withJosa } from '@desk/ui';

import { useApi } from '../app/api-context';
import { useHistoryDetailStore } from '../history/history-context';
import { useLiveStore } from '../live/live-context';

import { useDeskStores, useLookupState } from './desk-context';

import type { UserSummary } from '@desk/api';
import type { MenuActionEntry, MenuChoiceEntry } from '@desk/ui';

// 받은 사람을 고칠 수 있는 통화. 울림 카드와 지난 통화의 상세가 모두 이 모양이다.
export interface AnsweredCall {
  readonly callId: number;
  readonly answeredByName: string | null;
  // 울림 카드에는 실려 오지 않는다.
  readonly answeredByUserId?: string | null;
}

// 고친 내용은 서버가 받아 준 뒤에 열린 탭 · 내 카드 · 오늘 목록 · 수신 기록에 반영한다.
// 내 카드에는 고친 칸만 옮긴다 — 응답 전체로 덮으면 그 사이 도착한 메시지(통화 종료 등)를 되돌릴 수 있다.
function useApplyEdit(): (send: () => Promise<void>) => void {
  const { today } = useDeskStores();
  const toast = useToast();
  return (send) => {
    void send().then(
      () => {
        today.reload();
      },
      (error: unknown) => {
        toast(errorMessage(error), { done: false });
      },
    );
  };
}

// 브랜드 정하기 메뉴의 항목: 켜진 브랜드. 아직 못 받았으면 비어 있다.
export function useBrandEntries(callId: number): readonly MenuActionEntry[] {
  const api = useApi();
  const live = useLiveStore();
  const { tabs } = useDeskStores();
  const { brands } = useLookupState();
  const history = useHistoryDetailStore();
  const toast = useToast();
  const apply = useApplyEdit();

  return brands.map((brand) => ({
    kind: 'item',
    label: brand.name,
    onSelect: () => {
      apply(async () => {
        const detail = await api.calls.assignBrand(callId, brand.id);
        tabs.replaceDetail(detail);
        history.replace(detail);
        live.patchCard(callId, { brandId: detail.brandId, brandName: detail.brandName });
        toast(`브랜드를 ${withJosa(brand.name, '으로')} 정했어요`);
      });
    },
  }));
}

function currentUserId(call: AnsweredCall, users: readonly UserSummary[]): string | null {
  if (call.answeredByUserId !== undefined) {
    return call.answeredByUserId;
  }
  // 울림 카드에는 받은 사람의 이름만 온다. 같은 이름이 둘이면 누구인지 알 수 없다.
  const named = users.filter((user) => user.name === call.answeredByName);
  return named.length === 1 ? (named[0]?.id ?? null) : null;
}

// 받은 사람 고치기 메뉴의 묶음: 사용 중인 사람들. 지금 받은 사람에 표시가 붙는다.
// 목록을 아직 못 받았으면 null 이다. 받은 통화에만 보일지는 쓰는 쪽이 정한다.
export function useAnsweredByChoice(call: AnsweredCall): MenuChoiceEntry | null {
  const api = useApi();
  const live = useLiveStore();
  const { tabs } = useDeskStores();
  const { users } = useLookupState();
  const history = useHistoryDetailStore();
  const toast = useToast();
  const apply = useApplyEdit();
  const active = users.filter((user) => user.active);

  if (active.length === 0) {
    return null;
  }
  const current = currentUserId(call, active);
  return {
    kind: 'choice',
    label: '받은 사람',
    value: current ?? '',
    options: active.map((user) => ({ value: user.id, label: user.name })),
    onChange: (value) => {
      const picked = active.find((user) => user.id === value);
      if (picked === undefined) {
        return;
      }
      apply(async () => {
        const detail = await api.calls.assignAnsweredBy(call.callId, picked.id);
        tabs.replaceDetail(detail);
        history.replace(detail);
        live.patchCard(call.callId, { answeredByName: detail.answeredByName });
        toast(`받은 사람을 ${withJosa(picked.name, '으로')} 고쳤어요`);
      });
    },
  };
}
