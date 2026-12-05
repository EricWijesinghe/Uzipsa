import { Count, Icon, t, Tooltip } from '@desk/ui';
import { NavLink, useMatch } from 'react-router';

import { useTodayState } from '../desk/desk-context';
import { useLiveState } from '../live/live-context';
import { phaseOf } from '../live/live-data';

import { SETTINGS_PATH, SHELL_PAGES } from './pages';

import type { ReactElement } from 'react';

const DESK_PATH = '/';
const HISTORY_PATH = '/history';

// 다른 화면을 보고 있어도 놓치면 안 되는 것을 메뉴에 표시한다: 내 자리가 울리는 중 · 오늘의 부재중 수.
function RailMark({ path }: { readonly path: string }): ReactElement | null {
  const onDesk = useMatch(DESK_PATH) !== null;
  const ringing = useLiveState().cards.some((mine) => phaseOf(mine) === 'RINGING');
  const missed = useTodayState().calls.filter((call) => call.status === 'MISSED').length;

  if (path === DESK_PATH && ringing && !onDesk) {
    return <span className="rail__live" role="img" aria-label={t('울리는 전화 있음')} />;
  }
  if (path === HISTORY_PATH && missed > 0) {
    return <Count className="rail__badge" value={missed} label={t('부재중 {0}통', missed)} />;
  }
  return null;
}

export function Rail(): ReactElement {
  return (
    <nav className="rail" aria-label={t('메뉴')}>
      {SHELL_PAGES.map((page) => (
        <Tooltip key={page.path} label={t(page.label)} shortcut={`Ctrl+${page.digit}`} side="right">
          <NavLink className="rail__item" to={page.path} end draggable={false}>
            <Icon name={page.icon} size={20} />
            <span>{t(page.label)}</span>
            <RailMark path={page.path} />
          </NavLink>
        </Tooltip>
      ))}
      <span className="rail__spacer" />
      <Tooltip label={t('설정')} side="right">
        <NavLink className="rail__item" to={SETTINGS_PATH} draggable={false}>
          <Icon name="sliders" size={20} />
          <span>{t('설정')}</span>
        </NavLink>
      </Tooltip>
    </nav>
  );
}
