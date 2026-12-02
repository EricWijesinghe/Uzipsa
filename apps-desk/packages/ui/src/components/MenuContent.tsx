import { Menu as BaseMenu } from '@base-ui/react/menu';

import { Icon } from '../icons/Icon';
import { cx } from '../internal/cx';

import { sectionKey } from './menu-entries';

import type {
  MenuActionEntry,
  MenuChoiceEntry,
  MenuRootSections,
  MenuStepEntry,
} from './menu-entries';
import type { ReactElement } from 'react';

interface ActionItemProps {
  readonly entry: MenuActionEntry;
  // 같은 메뉴에 고르는 묶음이 있으면 글자 시작이 어긋나지 않게, 아이콘이 없는 항목은 표시 자리를 비워 둔다.
  readonly indent: boolean;
}

function ActionItem({ entry, indent }: ActionItemProps): ReactElement {
  return (
    <BaseMenu.Item
      className={cx('menu__item', entry.danger === true && 'menu__item--danger')}
      disabled={entry.disabled === true}
      onClick={entry.onSelect}
    >
      {entry.icon !== undefined && <Icon name={entry.icon} />}
      {entry.icon === undefined && indent && <span className="menu__check" />}
      <span>{entry.label}</span>
      {entry.hint !== undefined && <span className="menu__hint">{entry.hint}</span>}
    </BaseMenu.Item>
  );
}

function ChoiceGroup({ entry }: { readonly entry: MenuChoiceEntry }): ReactElement {
  const handleChange = (next: unknown): void => {
    if (typeof next === 'string') {
      entry.onChange(next);
    }
  };

  return (
    <BaseMenu.RadioGroup aria-label={entry.label} value={entry.value} onValueChange={handleChange}>
      {entry.options.map((option) => (
        <BaseMenu.RadioItem
          key={option.value}
          className={entry.about === true ? 'menu__item menu__item--about' : 'menu__item'}
          value={option.value}
          closeOnClick
        >
          <span className="menu__check">
            <BaseMenu.RadioItemIndicator>
              <Icon name="check" />
            </BaseMenu.RadioItemIndicator>
          </span>
          <span>{option.label}</span>
          {option.hint !== undefined && <span className="menu__hint">{option.hint}</span>}
        </BaseMenu.RadioItem>
      ))}
    </BaseMenu.RadioGroup>
  );
}

interface StepItemProps {
  readonly entry: MenuStepEntry;
  readonly onStep: (label: string) => void;
}

function StepItem({ entry, onStep }: StepItemProps): ReactElement {
  return (
    <BaseMenu.Item
      className="menu__item"
      disabled={entry.disabled === true}
      onClick={() => {
        onStep(entry.label);
      }}
    >
      {entry.icon !== undefined && <Icon name={entry.icon} />}
      <span>{entry.label}</span>
    </BaseMenu.Item>
  );
}

export interface MenuContentProps {
  readonly sections: MenuRootSections;
  // 목록으로 바뀌는 항목을 골랐을 때. 버튼에서 펼치는 메뉴만 넘긴다.
  readonly onStep?: (label: string) => void;
}

// 메뉴 안쪽. 버튼 아래에 펼치는 메뉴와 오른쪽 클릭 메뉴가 같이 쓴다.
export function MenuContent({ sections, onStep }: MenuContentProps): ReactElement {
  const indent = sections.some((section) => section.some((entry) => entry.kind === 'choice'));
  const filled = sections.filter((section) => section.length > 0);

  return (
    <>
      {filled.map((section, position) => (
        <div key={sectionKey(section)} role="presentation">
          {position > 0 && <BaseMenu.Separator className="menu__sep" />}
          {section.map((entry) => {
            if (entry.kind === 'choice') {
              return <ChoiceGroup key={entry.label} entry={entry} />;
            }
            if (entry.kind === 'item') {
              return <ActionItem key={entry.label} entry={entry} indent={indent} />;
            }
            return onStep === undefined ? null : (
              <StepItem key={entry.label} entry={entry} onStep={onStep} />
            );
          })}
        </div>
      ))}
    </>
  );
}
