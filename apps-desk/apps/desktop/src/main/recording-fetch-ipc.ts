import { ipcMain } from 'electron';

import { IPC_CHANNEL } from '../shared/ipc';

import { isAppNavigation } from './navigation';

import type { RecordingFetch } from './recording-fetch-types';

export interface RecordingFetchIpcOptions {
  readonly appUrl: string;
  // 메시지를 보낸 화면이 상담 창인가.
  readonly isMainWindow: (sender: { readonly id: number }) => boolean;
  readonly fetch: Pick<RecordingFetch, 'getState' | 'resume'>;
}

// 녹음 파일 받기의 상태를 묻고 인증 창을 다시 띄우게 하는 것은 상담 창만 한다.
export function registerRecordingFetchIpc(options: RecordingFetchIpcOptions): void {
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

  ipcMain.handle(IPC_CHANNEL.recordingFetchGet, (event) => {
    if (!fromMainWindow(event)) {
      throw new Error('상담 창이 아닌 곳에서 온 요청이다');
    }
    return options.fetch.getState();
  });
  ipcMain.on(IPC_CHANNEL.recordingFetchResume, (event) => {
    if (fromMainWindow(event)) {
      options.fetch.resume();
    }
  });
}
