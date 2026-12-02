import { ICON_SHAPES } from './shapes';

import type { IconName, IconShape } from './shapes';
import type { ReactElement } from 'react';

export interface IconProps {
  readonly name: IconName;
  readonly size?: number;
  readonly className?: string;
}

function Shape({ shape }: { readonly shape: IconShape }): ReactElement {
  if (typeof shape === 'string') {
    return <path d={shape} />;
  }
  if (shape.length === 3) {
    const [cx, cy, r] = shape;
    return <circle cx={cx} cy={cy} r={r} />;
  }
  const [x, y, width, height, rx] = shape;
  return <rect x={x} y={y} width={width} height={height} rx={rx} />;
}

// 꾸밈으로만 쓴다 — 뜻은 옆의 글자나 버튼의 aria-label 이 전한다.
export function Icon({ name, size = 16, className }: IconProps): ReactElement {
  const shapes: readonly IconShape[] = ICON_SHAPES[name];
  return (
    <svg
      className={className}
      width={size}
      height={size}
      viewBox="0 0 24 24"
      fill="none"
      stroke="currentColor"
      strokeWidth={1.7}
      strokeLinecap="round"
      strokeLinejoin="round"
      aria-hidden="true"
      focusable="false"
    >
      {shapes.map((shape) => (
        <Shape key={typeof shape === 'string' ? shape : shape.join(',')} shape={shape} />
      ))}
    </svg>
  );
}
