import { t } from '../i18n/i18n';
import { Icon } from '../icons/Icon';
import { cx } from '../internal/cx';

import type { IconName } from '../icons/shapes';
import type { StatusTone } from './Badge';
import type { ReactElement, ReactNode } from 'react';

export interface EmptyProps {
  readonly icon?: IconName;
  readonly title: string;
  readonly description?: string;
  readonly className?: string;
}

// 보여 줄 것이 없을 때. 짧은 이름으로만 말한다.
export function Empty({ icon, title, description, className }: EmptyProps): ReactElement {
  return (
    <div className={cx('empty', className)}>
      {icon !== undefined && <Icon name={icon} size={24} />}
      <div className="empty__title">{title}</div>
      {description !== undefined && <div className="empty__desc">{description}</div>}
    </div>
  );
}

export interface LoaderProps {
  readonly label?: string;
  readonly className?: string;
}

export function Loader({ label, className }: LoaderProps): ReactElement {
  return (
    <span className={cx('loader', className)} role="status" aria-label={label ?? t('불러오는 중')}>
      <i />
      <i />
      <i />
    </span>
  );
}

export type InfoBarTone = Exclude<StatusTone, 'ok'>;

const INFO_BAR_ICON: Record<InfoBarTone, IconName> = {
  neutral: 'info',
  ring: 'info',
  warn: 'alert',
  miss: 'alert',
};

export interface InfoBarProps {
  readonly tone?: InfoBarTone;
  readonly icon?: IconName;
  // 굵게 보이는 제목. 한 줄짜리 알림(로그인 오류 등)이면 빼고 children 만 준다.
  readonly title?: string;
  // 제목이 있으면 그 뒤에 흐리게 덧붙는 말, 없으면 알림의 본문.
  readonly children?: ReactNode;
  // 오른쪽 끝의 버튼.
  readonly actions?: ReactNode;
  readonly className?: string;
}

// 화면 안에 붙어 있는 알림(연결 끊김 등). 사라지지 않는다.
export function InfoBar({
  tone = 'neutral',
  icon,
  title,
  children,
  actions,
  className,
}: InfoBarProps): ReactElement {
  const urgent = tone === 'warn' || tone === 'miss';
  return (
    <div
      className={cx('infobar', tone !== 'neutral' && `infobar--${tone}`, className)}
      role={urgent ? 'alert' : 'status'}
    >
      <Icon name={icon ?? INFO_BAR_ICON[tone]} />
      {title !== undefined && <span className="infobar__title">{title}</span>}
      {children !== undefined && (
        <span className={title === undefined ? undefined : 't-2'}>{children}</span>
      )}
      {actions !== undefined && <span className="infobar__end">{actions}</span>}
    </div>
  );
}
