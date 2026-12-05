import { formatDuration, Icon, t } from '@desk/ui';
import { useEffect, useState } from 'react';

import { useRecordingsState } from '../recordings/recordings-context';

import { RecordingPlayer } from './RecordingPlayer';

import type { CallRecording, CallStatus } from '@desk/api';
import type { ReactElement } from 'react';

export interface RecordingSectionProps {
  readonly callId: number;
  readonly status: CallStatus;
  // 서버에 남은 녹음 기록. 파일은 서버에 없고 그 자리의 PC 에 있다.
  readonly recordings: readonly CallRecording[];
}

// 그 이름들 가운데 이 PC 의 녹취 폴더에 있는 첫 파일. undefined 는 아직 살펴보는 중이다.
function useLocalFile(fileNames: readonly string[]): string | null | undefined {
  const key = fileNames.join('\n');
  const [found, setFound] = useState<{ key: string; fileName: string | null } | null>(null);

  useEffect(() => {
    let active = true;
    const names = key === '' ? [] : key.split('\n');
    void Promise.all(
      names.map(async (fileName) => window.desktop.hasRecording(fileName).catch(() => false)),
    ).then((here) => {
      if (active) {
        setFound({ key, fileName: names.find((_name, index) => here[index] === true) ?? null });
      }
    });
    return () => {
      active = false;
    };
  }, [key]);

  return found?.key === key ? found.fileName : undefined;
}

// 녹취. 녹음 파일은 받은 자리의 PC 에만 있어서 그 PC 에서만 들을 수 있다.
// 이 PC 에 있으면 듣고, 다른 PC 에 있으면 어느 자리인지 알리고, 받았는데 녹음이 없으면 없다고 적는다.
export function RecordingSection({
  callId,
  status,
  recordings,
}: RecordingSectionProps): ReactElement {
  const justFound = useRecordingsState().files.get(callId);
  const names = [...new Set([...recordings.map((each) => each.fileName), justFound ?? ''])].filter(
    (name) => name !== '',
  );
  const local = useLocalFile(names);
  const [duration, setDuration] = useState<{ fileName: string; seconds: number } | null>(null);
  const [elsewhere] = recordings;

  return (
    <div className="section">
      <div className="section__head">
        <h3 className="section__title">{t('녹취')}</h3>
        {typeof local === 'string' && duration?.fileName === local && duration.seconds > 0 && (
          <span className="section__meta num">{formatDuration(duration.seconds)}</span>
        )}
      </div>
      {typeof local === 'string' && (
        <RecordingPlayer
          key={local}
          fileName={local}
          onDuration={(seconds) => {
            setDuration({ fileName: local, seconds });
          }}
        />
      )}
      {local === null && elsewhere !== undefined && (
        <p className="rec-where">
          <Icon name="monitor" size={14} />
          {t('{0} PC에 있어요', elsewhere.phone.label)}
        </p>
      )}
      {local === null && elsewhere === undefined && (
        <p className="history__none history__none--flush">
          {status === 'ANSWERED' ? t('녹음 없음') : t('없음')}
        </p>
      )}
    </div>
  );
}

// 방금 끝난 내 통화의 녹취. 녹음 파일이 이 PC 의 녹취 폴더에 놓인 것을 본 뒤에 나타난다.
export function JustEndedRecording({ callId }: { readonly callId: number }): ReactElement | null {
  const found = useRecordingsState().files.has(callId);
  return found ? <RecordingSection callId={callId} status="ANSWERED" recordings={[]} /> : null;
}
