import { Dot, formatPhone, t } from '@desk/ui';

import { CONNECTION_LABELS } from '../../../shared/bridge';
import { KEYPHONE_TONES, keyphoneLabel, troubleOf } from '../keyphone/keyphone-labels';
import { recordingFetchTrouble } from '../recordings/recording-fetch-labels';
import { useRecordingFetch } from '../recordings/use-recording-fetch';

import { useAppVersion } from './use-app-version';

import type { ConnectionStatus } from '../../../shared/bridge';
import type { KeyphoneLink } from '../keyphone/keyphone-state';
import type { MyProfile } from '@desk/api';
import type { StatusTone } from '@desk/ui';
import type { ReactElement } from 'react';

export interface StatusBarProps {
  readonly profile: MyProfile | null;
  readonly connection: ConnectionStatus;
  readonly keyphone: KeyphoneLink;
}

const CONNECTION_TONES: Readonly<Record<ConnectionStatus, StatusTone>> = {
  idle: 'neutral',
  online: 'ok',
  reconnecting: 'warn',
  offline: 'miss',
};

export function StatusBar({ profile, connection, keyphone }: StatusBarProps): ReactElement {
  const version = useAppVersion();
  const seat = profile?.phones[0];
  const connectionLabel = CONNECTION_LABELS[connection];
  const keyphoneText = keyphoneLabel(keyphone);
  const fetchTrouble = recordingFetchTrouble(useRecordingFetch());

  return (
    <footer className="statusbar">
      {connectionLabel !== null && (
        <span className="statusbar__item" role="status">
          <Dot tone={CONNECTION_TONES[connection]} />
          {t('서버 {0}', t(connectionLabel))}
        </span>
      )}
      {keyphoneText !== null && (
        <span
          className="statusbar__item"
          role="status"
          data-tone={troubleOf(keyphone) === null ? undefined : 'miss'}
        >
          <Dot tone={KEYPHONE_TONES[keyphone]} />
          {keyphoneText}
        </span>
      )}
      {fetchTrouble !== null && (
        <span className="statusbar__item" role="status" data-tone="miss">
          <Dot tone="miss" />
          {fetchTrouble.action === null ? (
            fetchTrouble.title
          ) : (
            // 정보 막대를 지나쳤어도 여기서 다시 누를 수 있다.
            <button
              type="button"
              className="statusbar__action"
              onClick={() => {
                window.desktop.resumeRecordingFetch();
              }}
            >
              {fetchTrouble.title}
            </button>
          )}
        </span>
      )}
      {seat !== undefined && (
        <span className="statusbar__item num">
          {seat.label} · {formatPhone(seat.number070)}
        </span>
      )}
      <span className="statusbar__end">
        {profile !== null && <span className="statusbar__item">{profile.name}</span>}
        {version !== null && <span className="statusbar__item num">{version}</span>}
      </span>
    </footer>
  );
}
