import { t, Tag } from '@desk/ui';

import type { BookingBoard as Board } from '@desk/api';
import type { ReactElement } from 'react';

export interface BookingBoardProps {
  readonly board: Board | null;
  // 내 줄을 가려 보이려고 받는다.
  readonly myId: string | undefined;
}

// 상담사끼리 서로 보는 예약 수: 오늘과 이번 달. 서버가 준 순서(이번 달이 많은 사람부터) 그대로 적는다.
// 아직 셀 수 없거나(오더를 받기 전) 실을 사람이 없으면 표를 그리지 않는다.
export function BookingBoard({ board, myId }: BookingBoardProps): ReactElement | null {
  if (board === null) {
    return null;
  }
  if (board.since === null || board.agents.length === 0) {
    return null;
  }
  return (
    <table className="board">
      <caption className="board__title">{t('예약')}</caption>
      <thead>
        <tr>
          <th scope="col">
            <span className="sr-only">{t('상담사')}</span>
          </th>
          <th scope="col" className="num">
            {t('오늘')}
          </th>
          <th scope="col" className="num">
            {t('이번 달')}
          </th>
        </tr>
      </thead>
      <tbody>
        {board.agents.map((agent, index) => {
          const mine = agent.userId === myId;
          return (
            <tr key={agent.userId} className={mine ? 'board__me' : undefined}>
              <th scope="row">
                <span className="board__rank num">{index + 1}</span>
                <span className="ellipsis">{agent.userName}</span>
                {mine && <Tag>{t('나')}</Tag>}
              </th>
              <td className="num">{agent.today}</td>
              <td className="num board__month">{agent.month}</td>
            </tr>
          );
        })}
      </tbody>
    </table>
  );
}
