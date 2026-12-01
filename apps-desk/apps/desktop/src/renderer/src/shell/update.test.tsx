import { fireEvent, render, screen, within } from '@testing-library/react';
import { act } from 'react';
import { describe, expect, it } from 'vitest';

import { storePcSeat } from '../keyphone/pc-seat';
import { createTestApp } from '../test-app';
import { desktop } from '../test-setup';

import type { UpdateState } from '../../../shared/update';

const READY: UpdateState = { phase: 'ready', version: '0.2.0' };

async function renderApp(path = '/'): Promise<void> {
  const app = createTestApp({ path });
  render(app.element);
  await app.start();
}

// main 이 업데이트 상태가 바뀌었다고 알린다.
function tell(state: UpdateState): void {
  act(() => {
    for (const [listener] of desktop.onUpdateState.mock.calls) {
      listener(state);
    }
  });
}

function versionRow(): HTMLElement {
  const row = screen.getByText('버전').closest<HTMLElement>('.setting');
  if (row === null) {
    throw new Error('설정에 버전 줄이 없다');
  }
  return row;
}

describe('새 버전 알림', () => {
  describe('정보 막대', () => {
    it('새 버전이 없으면 아무것도 알리지 않는다', async () => {
      await renderApp();

      expect(screen.queryByText(/새 버전/)).not.toBeInTheDocument();
    });

    it('받는 중에는 막대를 띄우지 않는다', async () => {
      await renderApp();

      tell({ phase: 'downloading', version: '0.2.0' });

      expect(screen.queryByText(/새 버전/)).not.toBeInTheDocument();
    });

    it('다 받으면 다시 시작하면 적용된다고 알리고, "다시 시작"을 누르면 새 버전을 깔고 다시 띄운다', async () => {
      await renderApp();

      tell(READY);

      const bar = screen.getByText('새 버전 0.2.0 준비됨').closest('.infobar');
      // 탈이 난 것이 아니라 알림이다. 급한 알림(alert)으로 읽히지 않는다.
      expect(bar).toHaveAttribute('role', 'status');
      expect(bar).toHaveTextContent('새 버전 0.2.0 준비됨다시 시작하면 적용돼요');

      fireEvent.click(screen.getByRole('button', { name: '다시 시작' }));

      expect(desktop.installUpdate).toHaveBeenCalledOnce();
    });

    it('켰을 때 이미 받아 둔 새 버전이 있으면 바로 알린다', async () => {
      desktop.getUpdateState.mockResolvedValue(READY);

      await renderApp();

      expect(await screen.findByText('새 버전 0.2.0 준비됨')).toBeInTheDocument();
    });

    it('탈이 난 것을 먼저 알린다. 그 알림이 떠 있는 동안에는 새 버전 막대를 띄우지 않는다', async () => {
      // 이 PC 는 다른 자리의 키폰으로 기억돼 있다.
      storePcSeat({ label: '자리 3', number070: '07012340003' });
      desktop.getUpdateState.mockResolvedValue(READY);

      await renderApp();

      expect(screen.getByRole('alert')).toHaveTextContent(
        '배정된 번호와 이 PC의 키폰 번호가 달라요',
      );
      expect(screen.queryByText('새 버전 0.2.0 준비됨')).not.toBeInTheDocument();
    });
  });

  describe('설정의 버전 줄', () => {
    it('새 버전이 없으면 지금 버전만 적는다', async () => {
      await renderApp('/settings');

      expect(await within(versionRow()).findByText('1.2.3')).toBeInTheDocument();
      expect(within(versionRow()).queryByRole('button')).not.toBeInTheDocument();
    });

    it('받는 중이면 그렇다고 적는다. 단추는 아직 없다', async () => {
      await renderApp('/settings');
      await within(versionRow()).findByText('1.2.3');

      tell({ phase: 'downloading', version: '0.2.0' });

      expect(versionRow()).toHaveTextContent('1.2.3 · 새 버전 0.2.0 받는 중');
      expect(within(versionRow()).queryByRole('button')).not.toBeInTheDocument();
    });

    it('다 받으면 "다시 시작해서 적용" 단추가 생긴다', async () => {
      await renderApp('/settings');
      await within(versionRow()).findByText('1.2.3');

      tell(READY);

      expect(versionRow()).toHaveTextContent('1.2.3 · 새 버전 0.2.0 준비됨');
      fireEvent.click(within(versionRow()).getByRole('button', { name: '다시 시작해서 적용' }));

      expect(desktop.installUpdate).toHaveBeenCalledOnce();
    });
  });
});
