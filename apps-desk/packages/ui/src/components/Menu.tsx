import { ContextMenu as BaseContextMenu } from '@base-ui/react/context-menu';
import { Menu as BaseMenu } from '@base-ui/react/menu';
import { useState } from 'react';

import { MenuContent } from './MenuContent';

import type { MenuRootSections, MenuSections, MenuStepEntry } from './menu-entries';
import type { ReactElement } from 'react';

type Trigger = ReactElement<Record<string, unknown>>;

export interface MenuProps {
  // 누르면 메뉴가 펼쳐지는 요소 하나. ref 와 받은 속성을 DOM 까지 넘기는 요소여야 한다.
  readonly trigger: Trigger;
  readonly sections: MenuRootSections;
  // 메뉴의 어느 쪽 모서리를 버튼에 맞출지.
  readonly align?: 'start' | 'end';
  // 펼칠 때마다 부른다. 고를 목록을 서버에서 다시 받아 둘 때 쓴다.
  readonly onOpen?: (() => void) | undefined;
}

interface Step {
  // 목록으로 바뀔 때마다 올린다. 메뉴를 새로 만드는 데 쓴다.
  readonly round: number;
  // 지금 펼쳐진 목록을 가진 항목. null 이면 처음 메뉴다.
  readonly label: string | null;
}

function steppedSections(sections: MenuRootSections, label: string | null): MenuSections | null {
  const entry = sections
    .flat()
    .find((each): each is MenuStepEntry => each.kind === 'step' && each.label === label);
  return entry?.sections ?? null;
}

// 버튼 바로 아래에 펼치는 메뉴. 화살표 키로 옮기고 Enter 로 고르고 Esc 로 닫는다.
export function Menu({ trigger, sections, align = 'start', onOpen }: MenuProps): ReactElement {
  // 목록으로 바뀌는 항목을 고르면 메뉴를 새로 만들어 그 목록으로 연다.
  // 열려 있는 메뉴의 내용만 바꾸면 초점과 화살표 키의 자리가 사라진 항목에 남는다.
  const [step, setStep] = useState<Step>({ round: 0, label: null });

  return (
    <BaseMenu.Root
      key={step.round}
      defaultOpen={step.label !== null}
      onOpenChange={(open) => {
        if (open) {
          onOpen?.();
        }
      }}
      // 닫히는 동안은 보이던 목록을 그대로 둔다. 다 닫힌 뒤에 처음 메뉴로 돌린다.
      onOpenChangeComplete={(open) => {
        if (!open) {
          setStep((current) => (current.label === null ? current : { ...current, label: null }));
        }
      }}
    >
      <BaseMenu.Trigger render={trigger} />
      <BaseMenu.Portal>
        <BaseMenu.Positioner className="menu-positioner" align={align} sideOffset={4}>
          <BaseMenu.Popup className="menu">
            <MenuContent
              sections={steppedSections(sections, step.label) ?? sections}
              onStep={(label) => {
                setStep((current) => ({ round: current.round + 1, label }));
              }}
            />
          </BaseMenu.Popup>
        </BaseMenu.Positioner>
      </BaseMenu.Portal>
    </BaseMenu.Root>
  );
}

export interface ContextMenuProps {
  readonly sections: MenuSections;
  // 오른쪽 클릭을 받을 요소 하나.
  readonly children: Trigger;
}

// 오른쪽 클릭한 자리에 펼치는 메뉴. 넣을 항목이 없으면 운영체제의 기본 메뉴가 그대로 뜬다.
export function ContextMenu({ sections, children }: ContextMenuProps): ReactElement {
  if (sections.every((section) => section.length === 0)) {
    return children;
  }
  return (
    <BaseContextMenu.Root>
      <BaseContextMenu.Trigger render={children} />
      <BaseContextMenu.Portal>
        <BaseContextMenu.Positioner className="menu-positioner">
          <BaseContextMenu.Popup className="menu">
            <MenuContent sections={sections} />
          </BaseContextMenu.Popup>
        </BaseContextMenu.Positioner>
      </BaseContextMenu.Portal>
    </BaseContextMenu.Root>
  );
}
