import { errorMessage, hasErrorCode } from '@desk/api';
import { Button, Checkbox, Field, Icon, IconButton, InfoBar, Input, t } from '@desk/ui';
import { useEffect, useRef, useState } from 'react';

import { useAuthStore } from '../app/auth-context';
import { useAppVersion } from '../shell/use-app-version';

import { readRememberedId, storeRememberedId } from './remembered-id';

import type { ReactElement, SubmitEvent } from 'react';

export interface LoginFormProps {
  // 쓰던 세션이 끊겨서 돌아온 것이면 그 사실을 한 줄로 알린다.
  readonly expired: boolean;
}

interface Notice {
  readonly tone: 'neutral' | 'warn' | 'miss';
  readonly text: string;
  // 아이디 · 비밀번호가 틀렸을 때 비밀번호 칸에 빨간 줄을 긋는다.
  readonly wrongPassword: boolean;
}

function noticeOf(error: unknown): Notice {
  return {
    // 코드를 물어보는 것은 잘못이 아니라 다음 단계다.
    tone: hasErrorCode(error, 'MFA_CODE_REQUIRED') ? 'neutral' : 'miss',
    text: errorMessage(error),
    wrongPassword: hasErrorCode(error, 'INVALID_CREDENTIALS'),
  };
}

// 인증 앱의 6자리 코드.
const CODE_LENGTH = 6;

const EXPIRED: Notice = { tone: 'neutral', text: '다시 로그인해 주세요', wrongPassword: false };
const FORGOT: Notice = {
  tone: 'neutral',
  text: '관리자에게 비밀번호 초기화를 요청해 주세요(콘솔에서 합니다)',
  wrongPassword: false,
};

export function LoginForm({ expired }: LoginFormProps): ReactElement {
  const auth = useAuthStore();
  const version = useAppVersion();
  const [loginId, setLoginId] = useState(readRememberedId);
  const [password, setPassword] = useState('');
  const [remember, setRemember] = useState(() => readRememberedId() !== '');
  const [revealed, setRevealed] = useState(false);
  const [notice, setNotice] = useState<Notice | null>(expired ? EXPIRED : null);
  const [loading, setLoading] = useState(false);
  // 비밀번호가 맞아 2단계 인증 코드를 기다리는 중.
  const [askingCode, setAskingCode] = useState(false);
  const [code, setCode] = useState('');
  const codeRef = useRef<HTMLInputElement>(null);
  const loginIdRef = useRef<HTMLInputElement>(null);
  const passwordRef = useRef<HTMLInputElement>(null);

  useEffect(() => {
    // 코드 칸이 열리면 바로 칠 수 있게.
    if (askingCode) {
      codeRef.current?.focus();
    }
  }, [askingCode, notice]);

  useEffect(() => {
    // 아이디를 기억하고 있으면 비밀번호부터 치면 된다.
    (readRememberedId() === '' ? loginIdRef : passwordRef).current?.focus();
  }, []);

  const onSubmit = (event: SubmitEvent<HTMLFormElement>): void => {
    event.preventDefault();
    if (loading) {
      return;
    }
    setLoading(true);
    auth
      .login({ loginId, password, code: askingCode ? code : undefined })
      .then(() => {
        storeRememberedId(remember ? loginId.trim() : null);
      })
      .catch((error: unknown) => {
        setNotice(noticeOf(error));
        setLoading(false);
        if (hasErrorCode(error, 'MFA_CODE_REQUIRED', 'INVALID_CODE')) {
          setAskingCode(true);
          setCode('');
          return;
        }
        setAskingCode(false);
        passwordRef.current?.select();
      });
  };

  return (
    <>
      <span className="login__mark" aria-hidden="true">
        <Icon name="phone" size={24} />
      </span>
      <h1 className="login__title">{t('상담 데스크')}</h1>
      <form className="login__form" noValidate onSubmit={onSubmit}>
        <Field label={t('이메일')}>
          <Input
            ref={loginIdRef}
            autoComplete="username"
            autoCapitalize="off"
            spellCheck={false}
            value={loginId}
            onChange={(event) => {
              setLoginId(event.target.value);
              setAskingCode(false);
            }}
          />
        </Field>
        <Field label={t('비밀번호')}>
          <div className="login__pw">
            <Input
              ref={passwordRef}
              type={revealed ? 'text' : 'password'}
              autoComplete="current-password"
              invalid={notice?.wrongPassword === true ? true : undefined}
              value={password}
              onChange={(event) => {
                setPassword(event.target.value);
              }}
            />
            <IconButton
              icon={revealed ? 'lock' : 'eye'}
              label={revealed ? t('비밀번호 가리기') : t('비밀번호 보기')}
              pressed={revealed}
              onClick={() => {
                setRevealed((current) => !current);
              }}
            />
          </div>
        </Field>
        {askingCode && (
          <Field label={t('인증 코드')}>
            <Input
              ref={codeRef}
              inputMode="numeric"
              autoComplete="one-time-code"
              maxLength={CODE_LENGTH}
              value={code}
              onChange={(event) => {
                setCode(event.target.value.replace(/\D/gu, ''));
              }}
            />
          </Field>
        )}
        <div className="login__row">
          <Checkbox checked={remember} onChange={setRemember}>
            {t('아이디 기억')}
          </Checkbox>
        </div>
        {notice !== null && <InfoBar tone={notice.tone}>{t(notice.text)}</InfoBar>}
        <Button
          type="submit"
          variant="primary"
          size="l"
          block
          className="login__submit"
          loading={loading}
        >
          {t('로그인')}
        </Button>
      </form>
      <div className="login__links">
        <Button
          variant="accentText"
          size="s"
          onClick={() => {
            setNotice(FORGOT);
          }}
        >
          {t('비밀번호를 잊었어요')}
        </Button>
      </div>
      <div className="login__foot">{version}</div>
    </>
  );
}
