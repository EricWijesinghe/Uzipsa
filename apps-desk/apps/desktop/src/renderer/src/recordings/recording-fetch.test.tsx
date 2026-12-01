import { fireEvent, render, screen, within } from '@testing-library/react';
import { act } from 'react';
import { describe, expect, it } from 'vitest';

import { storePcSeat } from '../keyphone/pc-seat';
import { createTestApp } from '../test-app';
import { desktop, tellKeyphone } from '../test-setup';

import type { RecordingFetchState } from '../../../shared/recording-fetch';

const NEEDS_CAPTCHA: RecordingFetchState = { phase: 'needsCaptcha' };

async function renderApp(path = '/'): Promise<void> {
  const app = createTestApp({ path });
  render(app.element);
  await app.start();
}

// main 이 녹음 파일 받기의 상태가 바뀌었다고 알린다.
function tell(state: RecordingFetchState): void {
  act(() => {
    for (const [listener] of desktop.onRecordingFetch.mock.calls) {
      listener(state);
    }
  });
}

function statusBar(): HTMLElement {
  const bar = document.querySelector<HTMLElement>('.statusbar');
  if (bar === null) {
    throw new Error('상태 표시줄이 없다');
  }
  return bar;
}

async function fetchRow(): Promise<HTMLElement> {
  const row = (await screen.findByText('녹음 파일 받기')).closest<HTMLElement>('.setting');
  if (row === null) {
    throw new Error('설정에 녹음 파일 받기 줄이 없다');
  }
  return row;
}

describe('녹음 파일 받기 알림', () => {
  describe('정보 막대', () => {
    it('받고 있거나 아직 시작하지 않았으면 아무것도 알리지 않는다', async () => {
      await renderApp();

      tell({ phase: 'signingIn' });
      tell({ phase: 'ready' });

      expect(screen.queryByText(/녹취 인증|녹음 파일 받기/)).not.toBeInTheDocument();
    });

    it('보안문자를 넣어야 하면 그렇다고 알리고, "인증하기"를 누르면 인증 창을 보인다', async () => {
      await renderApp();

      tell(NEEDS_CAPTCHA);

      const bar = screen.getByRole('alert');
      expect(bar).toHaveTextContent('녹취 인증 필요보안문자를 넣어야 녹음 파일을 받아요');

      fireEvent.click(within(bar).getByRole('button', { name: '인증하기' }));

      expect(desktop.resumeRecordingFetch).toHaveBeenCalledOnce();
    });

    it('켰을 때 이미 인증을 기다리고 있으면 바로 알린다', async () => {
      desktop.getRecordingFetch.mockResolvedValue(NEEDS_CAPTCHA);

      await renderApp();

      expect(await screen.findByRole('alert')).toHaveTextContent('녹취 인증 필요');
    });

    it('센트릭스에 연결하지 못했으면 다시 해 볼 수 있다', async () => {
      await renderApp();

      tell({ phase: 'failed', reason: 'unreachable' });

      const bar = screen.getByRole('alert');
      expect(bar).toHaveTextContent('녹음 파일 받기 안 됨센트릭스에 연결하지 못했어요');
      fireEvent.click(within(bar).getByRole('button', { name: '다시 시도' }));
      expect(desktop.resumeRecordingFetch).toHaveBeenCalledOnce();
    });

    it('목록을 읽지 못했을 때도 다시 해 볼 수 있다', async () => {
      await renderApp();

      tell({ phase: 'failed', reason: 'unreadable' });

      expect(screen.getByRole('alert')).toHaveTextContent(
        '녹음 파일 받기 안 됨녹음 파일 목록을 읽지 못했어요',
      );
      expect(screen.getByRole('button', { name: '다시 시도' })).toBeInTheDocument();
    });

    it('로그인이 거절됐으면 관리자에게 알리라고 하고, 눌러 볼 단추는 두지 않는다', async () => {
      await renderApp();

      tell({ phase: 'failed', reason: 'rejected' });

      const bar = screen.getByRole('alert');
      expect(bar).toHaveTextContent(
        '녹음 파일 받기 안 됨센트릭스에 로그인하지 못했어요. 관리자에게 알려 주세요',
      );
      expect(within(bar).queryByRole('button')).not.toBeInTheDocument();
    });

    it('다시 받게 되면 막대가 사라진다', async () => {
      await renderApp();
      tell(NEEDS_CAPTCHA);

      tell({ phase: 'ready' });

      expect(screen.queryByRole('alert')).not.toBeInTheDocument();
    });

    it('키폰에 붙지 못한 것을 먼저 알린다', async () => {
      desktop.startKeyphone.mockImplementation(() => {
        tellKeyphone({ type: 'missing' });
      });
      desktop.getRecordingFetch.mockResolvedValue(NEEDS_CAPTCHA);

      await renderApp();

      expect(await screen.findByRole('alert')).toHaveTextContent('키폰 연결 안 됨');
      expect(screen.queryByText('녹취 인증 필요', { selector: '.infobar *' })).toBeNull();
    });

    it('이 PC 의 키폰 번호가 다르다는 경고보다 먼저 알린다', async () => {
      storePcSeat({ label: '자리 3', number070: '07012340003' });
      desktop.getRecordingFetch.mockResolvedValue(NEEDS_CAPTCHA);

      await renderApp();

      expect(await screen.findByRole('alert')).toHaveTextContent('녹취 인증 필요');
    });
  });

  describe('상태 표시줄', () => {
    it('받고 있으면 적지 않는다', async () => {
      await renderApp();

      tell({ phase: 'ready' });

      expect(statusBar()).not.toHaveTextContent(/녹취|녹음/);
    });

    it('인증이 필요하면 적어 두고, 누르면 인증 창을 보인다', async () => {
      await renderApp();

      tell(NEEDS_CAPTCHA);
      fireEvent.click(within(statusBar()).getByRole('button', { name: '녹취 인증 필요' }));

      expect(desktop.resumeRecordingFetch).toHaveBeenCalledOnce();
    });

    it('로그인이 거절됐으면 글자로만 적는다', async () => {
      await renderApp();

      tell({ phase: 'failed', reason: 'rejected' });

      expect(statusBar()).toHaveTextContent('녹음 파일 받기 안 됨');
      expect(within(statusBar()).queryByRole('button')).not.toBeInTheDocument();
    });
  });

  describe('설정의 녹음 파일 받기 줄', () => {
    it('녹취 묶음에 지금 받고 있는지를 적는다', async () => {
      await renderApp('/settings');
      const row = await fetchRow();

      expect(row).toHaveTextContent('받지 않는 중');
      tell({ phase: 'signingIn' });
      expect(row).toHaveTextContent('연결하는 중');
      tell({ phase: 'ready' });
      expect(row).toHaveTextContent('받는 중');
      expect(within(row).queryByRole('button')).not.toBeInTheDocument();
    });

    it('인증이 필요하면 까닭을 적고 "인증하기" 단추를 둔다', async () => {
      await renderApp('/settings');
      const row = await fetchRow();

      tell(NEEDS_CAPTCHA);

      expect(row).toHaveTextContent('보안문자를 넣어야 녹음 파일을 받아요');
      fireEvent.click(within(row).getByRole('button', { name: '인증하기' }));
      expect(desktop.resumeRecordingFetch).toHaveBeenCalledOnce();
    });

    it('로그인이 거절됐으면 까닭만 적는다', async () => {
      await renderApp('/settings');
      const row = await fetchRow();

      tell({ phase: 'failed', reason: 'rejected' });

      expect(row).toHaveTextContent('센트릭스에 로그인하지 못했어요. 관리자에게 알려 주세요');
      expect(within(row).queryByRole('button')).not.toBeInTheDocument();
    });
  });
});
