import { Toast as BaseToast } from '@base-ui/react/toast';
import { useCallback } from 'react';

export interface ToastData {
  // 초록 확인 표시를 앞에 붙일지.
  readonly done: boolean;
}

export interface ToastOptions {
  // 방금 한 일을 되돌리는 것 같은 버튼 하나.
  readonly action?: { readonly label: string; readonly onSelect: () => void };
  // 된 일을 알리는 게 아니라 그냥 알림이면 false(확인 표시를 뺀다).
  readonly done?: boolean;
  // 떠 있는 시간(ms).
  readonly duration?: number;
}

const DEFAULT_DURATION = 2000;
// 버튼이 있으면 누를 시간을 더 준다.
const ACTION_DURATION = 5000;

export type ShowToast = (message: string, options?: ToastOptions) => void;

// 창 아래 가운데에 잠깐 떴다 사라지는 알림을 띄운다. UiProvider 안에서만 쓸 수 있다.
export function useToast(): ShowToast {
  const { add } = BaseToast.useToastManager<ToastData>();

  return useCallback(
    (message, options = {}) => {
      const { action, done = true, duration } = options;
      add({
        title: message,
        timeout: duration ?? (action === undefined ? DEFAULT_DURATION : ACTION_DURATION),
        data: { done },
        actionProps:
          action === undefined ? undefined : { children: action.label, onClick: action.onSelect },
      });
    },
    [add],
  );
}
