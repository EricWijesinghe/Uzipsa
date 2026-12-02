import { Toast as BaseToast } from '@base-ui/react/toast';

import { Icon } from '../icons/Icon';

import type { ToastData } from './use-toast';
import type { ReactElement } from 'react';

// 떠 있는 알림들이 그려지는 자리. UiProvider 가 한 번 넣는다.
export function Toaster(): ReactElement {
  const { toasts } = BaseToast.useToastManager<ToastData>();

  return (
    <BaseToast.Portal>
      <BaseToast.Viewport className="toasts">
        {toasts.map((toast) => (
          <BaseToast.Root key={toast.id} className="toast" toast={toast}>
            <BaseToast.Content className="toast__content">
              {toast.data?.done === true && (
                <span className="toast__icon">
                  <Icon name="check" size={10} />
                </span>
              )}
              <BaseToast.Title className="toast__title" />
              {toast.actionProps !== undefined && <BaseToast.Action className="toast__action" />}
            </BaseToast.Content>
          </BaseToast.Root>
        ))}
      </BaseToast.Viewport>
    </BaseToast.Portal>
  );
}
