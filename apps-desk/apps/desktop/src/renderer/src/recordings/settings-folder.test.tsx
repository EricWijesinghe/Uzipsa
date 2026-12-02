import { render, screen, within } from '@testing-library/react';
import { userEvent } from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';

import { createTestApp } from '../test-app';
import { desktop, RECORDING_FOLDER } from '../test-setup';

async function renderSettings(): Promise<void> {
  const app = createTestApp({ path: '/settings' });
  render(app.element);
  await app.start();
}

async function folderRow(): Promise<HTMLElement> {
  const row = (await screen.findByText('저장 폴더')).closest<HTMLElement>('.setting');
  if (row === null) {
    throw new Error('설정에 저장 폴더 줄이 없다');
  }
  return row;
}

describe('설정의 녹취 저장 폴더', () => {
  it('녹취 묶음에 지금의 저장 폴더를 보인다', async () => {
    await renderSettings();

    const row = await folderRow();
    expect(await within(row).findByText(RECORDING_FOLDER)).toHaveClass('selectable');
    expect(screen.getByRole('heading', { level: 3, name: '녹취' })).toBeInTheDocument();
  });

  it('"폴더 열기"를 누르면 탐색기로 녹취 폴더를 연다', async () => {
    const user = userEvent.setup();
    await renderSettings();

    await user.click(within(await folderRow()).getByRole('button', { name: '폴더 열기' }));

    expect(desktop.openRecordingFolder).toHaveBeenCalledExactlyOnceWith();
  });

  it('"바꾸기"를 누르면 폴더를 고르는 창을 띄우고, 고른 폴더로 바꿔 적는다', async () => {
    const user = userEvent.setup();
    desktop.chooseRecordingFolder.mockResolvedValue('D:\\녹취');
    await renderSettings();
    const row = await folderRow();

    await user.click(within(row).getByRole('button', { name: '바꾸기' }));

    expect(await within(row).findByText('D:\\녹취')).toBeInTheDocument();
    expect(desktop.chooseRecordingFolder).toHaveBeenCalledOnce();
  });

  it('고르지 않고 닫으면 쓰던 폴더 그대로다', async () => {
    const user = userEvent.setup();
    await renderSettings();
    const row = await folderRow();
    await within(row).findByText(RECORDING_FOLDER);

    await user.click(within(row).getByRole('button', { name: '바꾸기' }));

    expect(await within(row).findByText(RECORDING_FOLDER)).toBeInTheDocument();
  });
});
