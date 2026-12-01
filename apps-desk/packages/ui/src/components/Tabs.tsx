import { Tabs as BaseTabs } from '@base-ui/react/tabs';
import { useEffect, useRef } from 'react';

import { cx } from '../internal/cx';

import type { ReactElement, ReactNode } from 'react';

export interface TabItem<Value extends string> {
  readonly value: Value;
  readonly label: ReactNode;
}

export interface TabsProps<Value extends string> {
  readonly value: Value;
  readonly onChange: (value: Value) => void;
  readonly tabs: readonly TabItem<Value>[];
  // 무엇을 나누는 탭인지(화면 낭독기용).
  readonly label: string;
  readonly className?: string;
  // 탭마다의 내용. TabPanel 로 넣는다.
  readonly children?: ReactNode;
}

// 글자 밑 파랑 막대가 고른 탭으로 미끄러져 가는 탭.
export function Tabs<Value extends string>({
  value,
  onChange,
  tabs,
  label,
  className,
  children,
}: TabsProps<Value>): ReactElement {
  const listRef = useRef<HTMLDivElement>(null);

  // 탭이 자리보다 길면 탭 줄 안에서 옆으로 밀린다. 고른 탭이 가려져 있으면 보이는 데까지만 민다.
  useEffect(() => {
    const list = listRef.current;
    if (list === null) {
      return undefined;
    }
    const reveal = (): void => {
      const tab = list.querySelector<HTMLElement>('[aria-selected="true"]');
      if (tab === null) {
        return;
      }
      const left = tab.offsetLeft;
      const right = left + tab.offsetWidth;
      if (left < list.scrollLeft) {
        list.scrollLeft = left;
      } else if (right > list.scrollLeft + list.clientWidth) {
        list.scrollLeft = right - list.clientWidth;
      }
    };
    reveal();
    // 탭 이름 옆의 수가 늦게 와서 탭이 넓어지면 고른 탭이 다시 가려진다. 그때 한 번 더 민다.
    if (typeof ResizeObserver === 'undefined') {
      return undefined;
    }
    const observer = new ResizeObserver(reveal);
    for (const tab of list.querySelectorAll('.tabs__tab')) {
      observer.observe(tab);
    }
    return () => {
      observer.disconnect();
    };
  }, [value]);

  const handleChange = (next: unknown): void => {
    const match = tabs.find((tab) => tab.value === next);
    if (match !== undefined) {
      onChange(match.value);
    }
  };

  return (
    <BaseTabs.Root className="tabs-root" value={value} onValueChange={handleChange}>
      <BaseTabs.List ref={listRef} className={cx('tabs', className)} aria-label={label}>
        {tabs.map((tab) => (
          <BaseTabs.Tab key={tab.value} className="tabs__tab" value={tab.value}>
            {tab.label}
          </BaseTabs.Tab>
        ))}
        <BaseTabs.Indicator className="tabs__ind" />
      </BaseTabs.List>
      {children}
    </BaseTabs.Root>
  );
}

export interface TabPanelProps {
  readonly value: string;
  readonly className?: string;
  readonly children: ReactNode;
}

export function TabPanel({ value, className, children }: TabPanelProps): ReactElement {
  return (
    <BaseTabs.Panel className={className} value={value}>
      {children}
    </BaseTabs.Panel>
  );
}
