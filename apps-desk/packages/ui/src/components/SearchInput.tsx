import { Icon } from '../icons/Icon';
import { cx } from '../internal/cx';

import { Input } from './Input';
import { Kbd } from './Kbd';

import type { InputProps } from './Input';
import type { ReactElement } from 'react';

export interface SearchInputProps extends Omit<InputProps, 'type' | 'aria-label'> {
  // 무엇을 찾는 칸인지. 보이는 라벨이 없어서 화면 낭독기용 이름으로 쓴다.
  readonly label: string;
  // 이 칸으로 오는 단축키. 칸 오른쪽에 보인다.
  readonly shortcutKeys?: readonly string[];
}

export function SearchInput({
  label,
  shortcutKeys,
  className,
  ...rest
}: SearchInputProps): ReactElement {
  return (
    <div className={cx('search', shortcutKeys !== undefined && 'search--keys', className)}>
      <Icon name="search" />
      <Input {...rest} type="search" aria-label={label} />
      {shortcutKeys !== undefined && <Kbd keys={shortcutKeys} />}
    </div>
  );
}
