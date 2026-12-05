import { Button, t } from '@desk/ui';
import { useEffect, useState } from 'react';

import {
  RECORDING_FETCH_LABELS,
  recordingFetchTrouble,
} from '../recordings/recording-fetch-labels';
import { useRecordingFetch } from '../recordings/use-recording-fetch';
import { useUpdateState } from '../shell/use-update-state';

import { Setting } from './Setting';

import type { ReactElement } from 'react';

// 센트릭스에 쌓인 녹음 파일을 이 PC 로 받고 있는지. 받지 못하고 있으면 까닭과 해 볼 것을 둔다.
function RecordingFetchSetting(): ReactElement {
  const state = useRecordingFetch();
  const trouble = recordingFetchTrouble(state);
  const action = trouble?.action ?? null;
  return (
    <Setting
      icon="download"
      title={t('녹음 파일 받기')}
      description={trouble?.description ?? t(RECORDING_FETCH_LABELS[state.phase])}
      {...(trouble === null ? {} : { tone: 'miss' as const })}
      position="last"
    >
      {action === null ? undefined : (
        <Button
          onClick={() => {
            window.desktop.resumeRecordingFetch();
          }}
        >
          {action}
        </Button>
      )}
    </Setting>
  );
}

// 녹취는 이 PC 에 저장한다(서버에 올리지 않는다). 날마다의 폴더로 쌓인다.
export function RecordingGroup(): ReactElement {
  const [folder, setFolder] = useState<string | null>(null);

  useEffect(() => {
    let active = true;
    void window.desktop.getRecordingFolder().then((path) => {
      if (active) {
        setFolder(path);
      }
    });
    return () => {
      active = false;
    };
  }, []);

  return (
    <>
      <h3 className="settings__group-title">{t('녹취')}</h3>
      <Setting
        icon="folder"
        title={t('저장 폴더')}
        description={<span className="selectable">{folder ?? ''}</span>}
      >
        <Button
          onClick={() => {
            window.desktop.openRecordingFolder();
          }}
        >
          {t('폴더 열기')}
        </Button>
        <Button
          onClick={() => {
            // 고르지 않고 닫으면 쓰던 폴더가 돌아온다.
            void window.desktop.chooseRecordingFolder().then(setFolder);
          }}
        >
          {t('바꾸기')}
        </Button>
      </Setting>
      <RecordingFetchSetting />
    </>
  );
}

// 지금 버전. 새 버전을 받는 중이거나 다 받았으면 옆에 적고, 다 받았으면 다시 시작해 적용하는 단추를 둔다.
export function VersionSetting({ version }: { readonly version: string }): ReactElement {
  const update = useUpdateState();
  if (update.phase === 'idle') {
    return <Setting icon="info" title={t('버전')} description={version} position="last" />;
  }
  const ready = update.phase === 'ready';
  return (
    <Setting
      icon="info"
      title={t('버전')}
      description={t(
        '{0} · 새 버전 {1} {2}',
        version,
        update.version,
        ready ? t('준비됨') : t('받는 중'),
      )}
      position="last"
    >
      {ready ? (
        <Button
          onClick={() => {
            window.desktop.installUpdate();
          }}
        >
          {t('다시 시작해서 적용')}
        </Button>
      ) : undefined}
    </Setting>
  );
}
