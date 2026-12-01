import { Dialog as BaseDialog } from '@base-ui/react/dialog';

import type { ReactElement, ReactNode } from 'react';

export interface DialogProps {
  readonly open: boolean;
  readonly onOpenChange: (open: boolean) => void;
  readonly title: string;
  // 제목 아래의 설명이나 입력칸.
  readonly children?: ReactNode;
  // 아래 띠의 버튼들. 같은 너비로 놓인다. 주된 버튼을 앞에 둔다.
  readonly actions: ReactNode;
  // false 면 바깥을 눌러도 닫히지 않는다(되돌릴 수 없는 일을 확인할 때). Esc 와 버튼으로는 닫힌다.
  readonly dismissible?: boolean;
}

export function Dialog({
  open,
  onOpenChange,
  title,
  children,
  actions,
  dismissible = true,
}: DialogProps): ReactElement {
  return (
    <BaseDialog.Root
      open={open}
      onOpenChange={(next) => {
        onOpenChange(next);
      }}
      disablePointerDismissal={!dismissible}
    >
      <BaseDialog.Portal>
        <BaseDialog.Backdrop className="scrim" />
        <BaseDialog.Popup className="dialog">
          <div className="dialog__main">
            <BaseDialog.Title className="dialog__title">{title}</BaseDialog.Title>
            {children !== undefined && <div className="dialog__body">{children}</div>}
          </div>
          <div className="dialog__actions">{actions}</div>
        </BaseDialog.Popup>
      </BaseDialog.Portal>
    </BaseDialog.Root>
  );
}
