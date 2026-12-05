import { t } from '@desk/ui';

import type { RecordingFetchState } from '../../../shared/recording-fetch';

// 설정의 "녹음 파일 받기" 줄에 적는 말.
export const RECORDING_FETCH_LABELS: Readonly<Record<RecordingFetchState['phase'], string>> = {
  idle: '받지 않는 중',
  signingIn: '연결하는 중',
  needsCaptcha: '인증 필요',
  ready: '받는 중',
  failed: '받지 못함',
};

// 녹음 파일을 받지 못하고 있을 때 정보 막대 · 상태 표시줄 · 설정에 적는 말.
export interface RecordingFetchTrouble {
  readonly title: string;
  readonly description: string;
  // 사람이 눌러 해 볼 것의 이름. 해 볼 것이 없으면 null.
  readonly action: string | null;
}

const NOT_FETCHING = '녹음 파일 받기 안 됨';

export function recordingFetchTrouble(state: RecordingFetchState): RecordingFetchTrouble | null {
  if (state.phase === 'needsCaptcha') {
    return {
      title: t('녹취 인증 필요'),
      description: t('보안문자를 넣어야 녹음 파일을 받아요'),
      action: t('인증하기'),
    };
  }
  if (state.phase !== 'failed') {
    return null;
  }
  switch (state.reason) {
    case 'rejected':
      // 같은 값으로 다시 로그인하면 또 거절된다. 눌러 볼 것을 두지 않는다.
      return {
        title: t(NOT_FETCHING),
        description: t('센트릭스에 로그인하지 못했어요. 관리자에게 알려 주세요'),
        action: null,
      };
    case 'unreachable':
      return {
        title: t(NOT_FETCHING),
        description: t('센트릭스에 연결하지 못했어요'),
        action: t('다시 시도'),
      };
    case 'unreadable':
      return {
        title: t(NOT_FETCHING),
        description: t('녹음 파일 목록을 읽지 못했어요'),
        action: t('다시 시도'),
      };
  }
}
