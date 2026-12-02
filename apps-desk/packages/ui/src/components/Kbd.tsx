import type { ReactElement } from 'react';

export interface KbdProps {
  // 함께 누르는 키를 순서대로(예: ['Ctrl', 'K']).
  readonly keys: readonly string[];
}

export function Kbd({ keys }: KbdProps): ReactElement {
  return (
    <span className="kbd-group">
      {keys.map((key) => (
        <kbd key={key} className="kbd">
          {key}
        </kbd>
      ))}
    </span>
  );
}
