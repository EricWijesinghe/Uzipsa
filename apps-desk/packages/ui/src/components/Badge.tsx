import { cx } from '../internal/cx';

import type { ReactElement, ReactNode } from 'react';

// 통화 상태의 색. ring 울리는 중(파랑), ok 받음(초록), miss 부재중(빨강), warn 확인 필요(주황), neutral 그 밖(회색).
export type StatusTone = 'neutral' | 'ring' | 'ok' | 'miss' | 'warn';

export interface BadgeProps {
  readonly tone?: StatusTone;
  readonly size?: 'm' | 'l';
  readonly className?: string;
  readonly children: ReactNode;
}

export function Badge({
  tone = 'neutral',
  size = 'm',
  className,
  children,
}: BadgeProps): ReactElement {
  return (
    <span
      className={cx(
        'badge',
        tone !== 'neutral' && `badge--${tone}`,
        size === 'l' && 'badge--l',
        className,
      )}
    >
      {children}
    </span>
  );
}

export interface TagProps {
  // 진하게 뒤집어 눈에 띄게 한다(브랜드 이름).
  readonly strong?: boolean;
  readonly className?: string;
  readonly children: ReactNode;
}

// 브랜드 · 유입 경로 같은 분류 이름. 색을 쓰지 않는다 — 색은 상태(Badge)의 몫이다.
export function Tag({ strong = false, className, children }: TagProps): ReactElement {
  return <span className={cx('tag', strong && 'tag--strong', className)}>{children}</span>;
}

export interface DotProps {
  readonly tone?: StatusTone;
  // 울리는 중처럼 지금 진행 중인 상태. 고리가 퍼져 나간다.
  readonly live?: boolean;
  readonly className?: string;
}

export function Dot({ tone = 'neutral', live = false, className }: DotProps): ReactElement {
  return (
    <span
      className={cx('dot', tone !== 'neutral' && `dot--${tone}`, live && 'dot--live', className)}
      aria-hidden="true"
    />
  );
}

export interface CountProps {
  readonly value: number;
  // 숫자가 무엇을 세는지(예: '부재중 2통'). 화면 낭독기가 숫자 대신 읽는다.
  readonly label: string;
  // 빨강 대신 회색으로 조용히.
  readonly quiet?: boolean;
  readonly className?: string;
}

export function Count({ value, label, quiet = false, className }: CountProps): ReactElement {
  return (
    <span className={cx('count', quiet && 'count--quiet', className)} aria-label={label} role="img">
      {value}
    </span>
  );
}

export interface AvatarProps {
  readonly name: string;
  // l 은 상세 칸의 머리처럼 그 사람이 주인공인 자리에 쓴다.
  readonly size?: 's' | 'm' | 'l';
  readonly className?: string;
}

// 이름의 첫 글자를 동그라미에 넣는다.
export function Avatar({ name, size = 'm', className }: AvatarProps): ReactElement {
  return (
    <span
      className={cx('avatar', size === 's' && 'avatar--s', size === 'l' && 'avatar--l', className)}
      aria-hidden="true"
    >
      {Array.from(name)[0] ?? ''}
    </span>
  );
}
