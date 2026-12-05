import { Button, formatPhone, Segmented, setLang, Switch, t, useLang } from '@desk/ui';
import { useEffect, useState } from 'react';

import { CONNECTION_LABELS } from '../../../shared/bridge';
import { useAuthStore, useProfile } from '../app/auth-context';
import { useLiveState } from '../live/live-context';
import { useAppVersion } from '../shell/use-app-version';

import { KeyphoneSetting, PcSeatSetting } from './KeyphoneSettings';
import { RecordingGroup, VersionSetting } from './ProgramSettings';
import { Setting } from './Setting';

import type { AutoStartState } from '../../../shared/bridge';
import type { MyProfile, UserRole } from '@desk/api';
import type { Lang, SegmentedOption } from '@desk/ui';
import type { ReactElement, ReactNode } from 'react';

// 언어 이름은 늘 그 언어로 적는다.
const LANGUAGE_OPTIONS: readonly SegmentedOption<Lang>[] = [
  { value: 'ko', label: '한국어' },
  { value: 'en', label: 'English' },
];

const ROLE_LABELS: Readonly<Record<UserRole, string>> = { ADMIN: '관리자', AGENT: '상담사' };

// 자리(키폰)는 관리자 웹에서 정한다. 여기서는 보기만 한다.
function seats(profile: MyProfile): ReactNode {
  if (profile.phones.length === 0) {
    return t('없음');
  }
  return profile.phones.map((phone) => (
    <div key={phone.id}>
      {phone.label} · {formatPhone(phone.number070)}
    </div>
  ));
}

function AccountGroup({ profile }: { readonly profile: MyProfile }): ReactElement {
  const auth = useAuthStore();

  return (
    <>
      <h3 className="settings__group-title">{t('계정')}</h3>
      <Setting
        icon="user"
        title={profile.name}
        description={`${profile.loginId} · ${t(ROLE_LABELS[profile.role])}`}
      />
      <Setting icon="phone" title={t('내 자리')} description={seats(profile)} />
      <KeyphoneSetting />
      <PcSeatSetting />
      <Setting icon="logout" title={t('로그아웃')} position="last">
        <Button
          onClick={() => {
            void auth.logout();
          }}
        >
          {t('로그아웃')}
        </Button>
      </Setting>
    </>
  );
}

function ProgramGroup(): ReactElement {
  const [autoStart, setAutoStart] = useState<AutoStartState | null>(null);

  useEffect(() => {
    let active = true;
    void window.desktop.getAutoStart().then((state) => {
      if (active) {
        setAutoStart(state);
      }
    });
    return () => {
      active = false;
    };
  }, []);

  return (
    <>
      <h3 className="settings__group-title">{t('프로그램')}</h3>
      <Setting icon="play" title={t('Windows 시작 때 자동 실행')}>
        <Switch
          label={t('Windows 시작 때 자동 실행')}
          checked={autoStart?.enabled === true}
          // 개발 중에는 바꿀 수 없다(설치본에서만 시작 프로그램에 올린다).
          disabled={autoStart?.available !== true}
          onChange={(enabled) => {
            // 운영체제에 실제로 남은 값으로 스위치를 맞춘다.
            void window.desktop.setAutoStart(enabled).then(setAutoStart);
          }}
        />
      </Setting>
      <LanguageSetting />
    </>
  );
}

// 처음에는 한국어다. 영어는 여기서 고를 때만 쓰고, 고른 말은 이 PC 에 남아 다시 켜도 그대로다.
function LanguageSetting(): ReactElement {
  const lang = useLang();
  return (
    <Setting icon="message" title={t('언어')} position="last">
      <Segmented
        label={t('언어')}
        size="s"
        value={lang}
        onChange={setLang}
        options={LANGUAGE_OPTIONS}
      />
    </Setting>
  );
}

export function SettingsPage(): ReactElement {
  const profile = useProfile();
  const version = useAppVersion();
  const { connection } = useLiveState();

  return (
    <>
      <h1 className="sr-only">{t('설정')}</h1>
      <div className="settings">
        <div className="settings__inner">
          <h2 className="settings__title">{t('설정')}</h2>
          {profile !== null && <AccountGroup profile={profile} />}
          <RecordingGroup />
          <ProgramGroup />
          <h3 className="settings__group-title">{t('정보')}</h3>
          {/* 처음 붙는 동안은 상태 표시줄처럼 비워 두지 않고 그렇다고 적는다 — 이 줄은 늘 보인다. */}
          <Setting
            icon="link"
            title={t('서버')}
            description={t(CONNECTION_LABELS[connection] ?? '연결하는 중')}
          />
          <Setting icon="history" title={t('연결 기록')}>
            <Button
              onClick={() => {
                window.desktop.openLogFolder();
              }}
            >
              {t('폴더 열기')}
            </Button>
          </Setting>
          <VersionSetting version={version ?? ''} />
        </div>
      </div>
    </>
  );
}
