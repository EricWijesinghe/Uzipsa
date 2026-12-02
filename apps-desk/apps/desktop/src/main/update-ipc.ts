import { ipcMain } from 'electron';

import { IPC_CHANNEL } from '../shared/ipc';

import { isAppNavigation } from './navigation';

import type { Updater } from './updater';

export interface UpdateIpcOptions {
  readonly appUrl: string;
  // 메시지를 보낸 화면이 상담 창인가.
  readonly isMainWindow: (sender: { readonly id: number }) => boolean;
  readonly updater: Updater;
}

// 업데이트 상태를 묻고 "다시 시작"을 시키는 것은 상담 창만 한다.
export function registerUpdateIpc(options: UpdateIpcOptions): void {
  const { updater } = options;

  function fromMainWindow(event: {
    readonly senderFrame: { readonly url: string } | null;
    readonly sender: { readonly id: number };
  }): boolean {
    const url = event.senderFrame?.url;
    return (
      url !== undefined &&
      isAppNavigation(url, options.appUrl) &&
      options.isMainWindow(event.sender)
    );
  }

  ipcMain.handle(IPC_CHANNEL.updateGet, (event) => {
    if (!fromMainWindow(event)) {
      throw new Error('상담 창이 아닌 곳에서 온 요청이다');
    }
    return updater.getState();
  });
  ipcMain.on(IPC_CHANNEL.updateInstall, (event) => {
    if (fromMainWindow(event)) {
      updater.install();
    }
  });
}
