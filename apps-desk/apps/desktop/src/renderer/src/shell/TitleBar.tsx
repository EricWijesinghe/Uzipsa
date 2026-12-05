import { Avatar, formatPhone, Icon, Menu, PRODUCT_NAME, SearchInput, t, Tooltip } from '@desk/ui';
import { useState } from 'react';
import { useLocation, useNavigate, useSearchParams } from 'react-router';

import { useAuthState, useAuthStore } from '../app/auth-context';
import { keyphoneLabel, troubleOf } from '../keyphone/keyphone-labels';

import { SEARCH_PATH, SETTINGS_PATH } from './pages';

import type { KeyphoneLink } from '../keyphone/keyphone-state';
import type { MyProfile } from '@desk/api';
import type { MenuSections } from '@desk/ui';
import type { KeyboardEvent, ReactElement, RefObject } from 'react';

export interface TitleBarProps {
  // 로그인한 사람. 로그인 전에는 null 이고 자리와 이름이 보이지 않는다.
  readonly profile: MyProfile | null;
  // 내 키폰에 붙어 있는가. 자리 표시가 같이 보인다.
  readonly keyphone: KeyphoneLink;
  readonly searchRef: RefObject<HTMLInputElement | null>;
}

// 서버가 한 번에 받는 찾는 글자의 길이.
const SEARCH_MAX_LENGTH = 50;

function SearchBox({ searchRef }: Pick<TitleBarProps, 'searchRef'>): ReactElement {
  const navigate = useNavigate();
  const [params] = useSearchParams();
  const [text, setText] = useState(params.get('q') ?? '');

  const onKeyDown = (event: KeyboardEvent<HTMLInputElement>): void => {
    if (event.key === 'Enter') {
      // 비워서 찾은 것도 q 를 적어 보낸다 — 검색 화면이 "보던 검색을 지우라"는 뜻으로 읽는다.
      void navigate(`${SEARCH_PATH}?q=${encodeURIComponent(text.trim())}`);
    }
    if (event.key === 'Escape') {
      event.currentTarget.blur();
    }
  };

  return (
    <SearchInput
      ref={searchRef}
      className="titlebar__search"
      label={t('번호나 메모로 검색')}
      placeholder={t('번호 · 메모 검색')}
      autoComplete="off"
      maxLength={SEARCH_MAX_LENGTH}
      shortcutKeys={['Ctrl', 'K']}
      value={text}
      onChange={(event) => {
        setText(event.target.value);
      }}
      onKeyDown={onKeyDown}
    />
  );
}

function MeMenu({ profile }: Pick<TitleBarProps, 'profile'>): ReactElement {
  const navigate = useNavigate();
  const auth = useAuthStore();
  // 서버에 닿지 못해 내 정보를 못 받았어도 로그인은 남아 있다. 그 PC 에서 나갈 길은 있어야 한다.
  const { status } = useAuthState();
  const signedIn = profile !== null || status === 'unreachable';

  const sections: MenuSections = [
    ...(profile === null
      ? []
      : [
          [
            {
              kind: 'item',
              label: `${profile.name} · ${profile.loginId}`,
              icon: 'user',
              disabled: true,
              onSelect: () => undefined,
            },
          ] as const,
        ]),
    [
      {
        kind: 'item',
        label: t('설정'),
        icon: 'sliders',
        onSelect: () => {
          void navigate(SETTINGS_PATH);
        },
      },
    ],
    ...(!signedIn
      ? []
      : [
          [
            {
              kind: 'item',
              label: t('로그아웃'),
              icon: 'logout',
              onSelect: () => {
                void auth.logout();
              },
            },
          ] as const,
        ]),
  ];

  return (
    <Menu
      align="end"
      sections={sections}
      trigger={
        <button
          type="button"
          className="me-btn"
          aria-label={profile === null ? t('메뉴') : t('{0} 메뉴', profile.name)}
        >
          {profile === null ? (
            <span className="avatar" aria-hidden="true">
              <Icon name="user" size={14} />
            </span>
          ) : (
            <Avatar name={profile.name} />
          )}
        </button>
      }
    />
  );
}

export function TitleBar({ profile, keyphone, searchRef }: TitleBarProps): ReactElement {
  const location = useLocation();
  const seat = profile?.phones[0];
  const keyphoneText = keyphoneLabel(keyphone);

  return (
    <header className="titlebar">
      <div className="titlebar__app">
        <span className="appicon" aria-hidden="true">
          <Icon name="phone" size={12} />
        </span>
        <span className="titlebar__name">{t(PRODUCT_NAME)}</span>
      </div>
      <div className="titlebar__center">
        {/* 검색 화면에서 주소의 검색어가 바뀌면 칸의 글자도 그 값으로 새로 시작한다. */}
        <SearchBox key={`${location.pathname}${location.search}`} searchRef={searchRef} />
      </div>
      <div className="titlebar__end">
        {seat !== undefined && (
          <Tooltip
            label={[seat.label, formatPhone(seat.number070), keyphoneText]
              .filter((part) => part !== null)
              .join(' · ')}
          >
            <span
              className="titlebar__seat"
              data-link={keyphone}
              data-tone={troubleOf(keyphone) === null ? undefined : 'miss'}
            >
              <Icon name={troubleOf(keyphone) === null ? 'phone' : 'link-off'} size={14} />
              <span>{seat.label}</span>
            </span>
          </Tooltip>
        )}
        <MeMenu profile={profile} />
      </div>
    </header>
  );
}
