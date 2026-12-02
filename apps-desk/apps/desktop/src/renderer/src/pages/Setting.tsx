import { Icon } from '@desk/ui';

import type { IconName } from '@desk/ui';
import type { ReactElement, ReactNode } from 'react';

export interface SettingProps {
  readonly icon: IconName;
  readonly title: string;
  readonly description?: ReactNode;
  // 설명을 문제가 있다는 색(miss) · 살펴보라는 색(warn)으로 보인다.
  readonly tone?: 'miss' | 'warn';
  // 묶음의 마지막 줄이면 아래 모서리를, 혼자 있는 줄이면 네 모서리를 둥글린다.
  readonly position?: 'last' | 'single';
  readonly children?: ReactNode;
}

// 설정 화면의 한 줄: 아이콘 · 제목 · 설명, 오른쪽 끝에 단추나 스위치.
export function Setting({
  icon,
  title,
  description,
  tone,
  position,
  children,
}: SettingProps): ReactElement {
  const edge = position === undefined ? '' : ` setting--${position}`;
  return (
    <div className={`setting${edge}`}>
      <Icon name={icon} size={20} />
      <div className="setting__main">
        <div className="setting__title">{title}</div>
        {description !== undefined && (
          <div
            className={
              tone === undefined ? 'setting__desc num' : `setting__desc setting__desc--${tone} num`
            }
          >
            {description}
          </div>
        )}
      </div>
      {children !== undefined && <div className="setting__end">{children}</div>}
    </div>
  );
}
