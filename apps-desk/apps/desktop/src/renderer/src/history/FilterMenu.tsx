import { Button, Icon, Menu } from '@desk/ui';

import { useDeskStores } from '../desk/desk-context';

import { ALL } from './filter-options';

import type { MenuChoiceOption } from '@desk/ui';
import type { ReactElement } from 'react';

export interface FilterMenuProps {
  readonly label: string;
  readonly value: string;
  readonly options: readonly MenuChoiceOption[];
  readonly onChange: (value: string) => void;
}

// 거르는 조건 하나. 골라 둔 것이 있으면 단추에 그 이름이 붙고 파랗게 보인다.
export function FilterMenu({ label, value, options, onChange }: FilterMenuProps): ReactElement {
  const { lookups } = useDeskStores();
  const chosen = value === ALL ? null : (options.find((option) => option.value === value) ?? null);
  return (
    <Menu
      onOpen={lookups.refresh}
      sections={[[{ kind: 'choice', label, value, options, onChange }]]}
      trigger={
        <Button size="s" className="filter-btn" data-set={chosen !== null}>
          {label}
          {chosen !== null && (
            <>
              {' '}
              <b>{chosen.label}</b>
            </>
          )}
          <Icon name="chevron-down" size={14} />
        </Button>
      }
    />
  );
}
