import { Menu, nativeImage, Tray } from 'electron';
import { readFileSync } from 'node:fs';

import { CONNECTION_LABELS } from '../shared/bridge';

import type { ConnectionStatus } from '../shared/bridge';
import type { NativeImage } from 'electron';

const APP_NAME = '상담 데스크';

// 아이콘에 마우스를 올리면 보이는 글.
export function trayTooltip(status: ConnectionStatus): string {
  const label = CONNECTION_LABELS[status];
  return label === null ? APP_NAME : `${APP_NAME} · ${label}`;
}

export interface TrayIconFiles {
  // 화면 배율 100% 용(16px)과 200% 용(32px).
  readonly normal: string;
  readonly double: string;
}

export interface TrayOptions {
  readonly icons: Readonly<Record<ConnectionStatus, TrayIconFiles>>;
  readonly onOpen: () => void;
  readonly onQuit: () => void;
}

export interface AppTray {
  readonly setStatus: (status: ConnectionStatus) => void;
}

function loadIcon(files: TrayIconFiles): NativeImage {
  const image = nativeImage.createFromPath(files.normal);
  image.addRepresentation({ scaleFactor: 2, buffer: readFileSync(files.double) });
  return image;
}

// 창을 닫아도 프로그램은 여기에 남아 울림을 받는다. 끄는 길은 이 메뉴의 "끄기"뿐이다.
export function createTray(options: TrayOptions): AppTray {
  const tray = new Tray(loadIcon(options.icons.idle));
  tray.setToolTip(trayTooltip('idle'));
  tray.setContextMenu(
    Menu.buildFromTemplate([
      { label: '열기', click: options.onOpen },
      { type: 'separator' },
      { label: '끄기', click: options.onQuit },
    ]),
  );
  tray.on('click', options.onOpen);
  tray.on('double-click', options.onOpen);

  return {
    setStatus: (status) => {
      tray.setImage(loadIcon(options.icons[status]));
      tray.setToolTip(trayTooltip(status));
    },
  };
}
