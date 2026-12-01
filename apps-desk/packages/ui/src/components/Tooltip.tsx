import { Tooltip as BaseTooltip } from '@base-ui/react/tooltip';

import type { ReactElement } from 'react';

export interface TooltipProps {
  readonly label: string;
  // 같이 보여 줄 단축키(예: 'Ctrl+K').
  readonly shortcut?: string | undefined;
  readonly side?: 'top' | 'bottom' | 'left' | 'right';
  // 마우스를 올렸을 때만 띄운다. 초점이 자주 옮겨 다니는 곳(달력의 날짜)에서 말풍선이 따라다니지 않게.
  readonly hoverOnly?: boolean;
  // 말풍선을 붙일 요소 하나. ref 와 받은 속성을 DOM 까지 넘기는 요소여야 한다.
  readonly children: ReactElement<Record<string, unknown>>;
}

export function Tooltip({
  label,
  shortcut,
  side = 'bottom',
  hoverOnly = false,
  children,
}: TooltipProps): ReactElement {
  return (
    <BaseTooltip.Root
      onOpenChange={(open, details) => {
        if (hoverOnly && open && details.reason === 'trigger-focus') {
          details.cancel();
        }
      }}
    >
      <BaseTooltip.Trigger render={children} />
      <BaseTooltip.Portal>
        <BaseTooltip.Positioner className="tip-positioner" side={side} sideOffset={6}>
          <BaseTooltip.Popup className="tip">
            {label}
            {shortcut !== undefined && <span className="tip__key">{shortcut}</span>}
          </BaseTooltip.Popup>
        </BaseTooltip.Positioner>
      </BaseTooltip.Portal>
    </BaseTooltip.Root>
  );
}
