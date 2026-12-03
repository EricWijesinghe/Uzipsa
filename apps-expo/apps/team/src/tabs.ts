// Which tabs and 더보기 rows a team member sees. The bar keeps at most MAX_TABS; the rest live under 더보기.
// The server still checks every call: this only keeps a worker from seeing a door they cannot open.

import type { TeamActor } from '@uzipsa/api';

export const MAX_TABS = 5;

export type TeamTab = 'jobs' | 'crew' | 'chat' | 'more' | 'me';
export type MoreRow = 'settle' | 'stats' | 'notices' | 'vault';

/** Every route under (tabs): the ones not in the bar are hidden from it. */
export const TAB_ROUTES = ['jobs', 'crew', 'chat', 'more', 'me', 'settle', 'stats', 'notices', 'vault'] as const;

/** 공용 계정 (M10.4): the server serves /v1/team/vault to live team leaders and pool workers only. */
export const VAULT_ACTORS: readonly TeamActor[] = ['team_leader', 'worker'];

const isLeader = (actor: TeamActor | undefined) => actor === 'team_leader';

/** 작업 is a leader's; an unknown or still-loading role gets a worker's bar. */
export function teamTabs(actor: TeamActor | undefined): TeamTab[] {
  return isLeader(actor) ? ['jobs', 'crew', 'chat', 'more', 'me'] : ['crew', 'chat', 'more', 'me'];
}

/** 정산 is a leader's; 공용 계정 shows once the vault answered (switch on) and the role may read it. */
export function moreRows(actor: TeamActor | undefined, vaultOpen: boolean): MoreRow[] {
  const vault = vaultOpen && actor !== undefined && VAULT_ACTORS.includes(actor);
  return [
    ...(isLeader(actor) ? (['settle'] as const) : []),
    'stats',
    'notices',
    ...(vault ? (['vault'] as const) : []),
  ];
}
