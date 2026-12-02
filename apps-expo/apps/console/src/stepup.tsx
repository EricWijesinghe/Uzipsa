import { createContext, useCallback, useContext, useEffect, useRef, useState, type ReactNode } from 'react';
import { StyleSheet, View } from 'react-native';

import {
  ApiError,
  isApiError,
  mfaStatus,
  passkeysSupported,
  staffStepUp,
  staffStepUpPasskey,
  useApi,
  withStepUp,
  type MfaStatus,
} from '@uzipsa/api';
import { useT } from '@uzipsa/i18n';
import { Field, PrimaryButton, SecondaryButton, TextButton, Txt, light, radii, space } from '@uzipsa/ui';

import { GlassModal, useHeld } from '@uzipsa/ui/src/glass';

import { CodeField } from './mfa';

/** `first`: ask before the call. Developer server jobs need it: a refused replayable call carries no `stepup_required`. */
type RunSensitive = <T>(action: () => Promise<T>, first?: boolean) => Promise<T>;

const StepUpContext = createContext<RunSensitive | null>(null);

/**
 * Sensitive staff calls (refunds, owner settings, exports) go through `useStepUp()`: when the server answers
 * 403 `stepup_required`, a dialog asks again (the password, or the second factor once the account has one), then the
 * call runs once more.
 */
export function StepUpProvider({ children }: { children: ReactNode }) {
  const [open, setOpen] = useState(false);
  // A fresh dialog (empty field, no old error) each time it opens; the closing one keeps its state while it fades
  // and unmounts after, so the typed password or code does not linger.
  const [round, setRound] = useState(0);
  const held = useHeld(open ? round : null);
  const resolver = useRef<((ok: boolean) => void) | null>(null);

  const confirmPassword = useCallback(
    () =>
      new Promise<boolean>((resolve) => {
        resolver.current?.(false);
        resolver.current = resolve;
        setRound((r) => r + 1);
        setOpen(true);
      }),
    [],
  );
  const close = (ok: boolean) => {
    setOpen(false);
    const resolve = resolver.current;
    resolver.current = null;
    resolve?.(ok);
  };
  const run = useCallback<RunSensitive>(
    async (action, first = false) => {
      // A closed dialog is the user's choice: `cancelled` is not reported as a failure.
      if (first && !(await confirmPassword())) throw new ApiError(0, 'cancelled');
      return withStepUp(action, confirmPassword);
    },
    [confirmPassword],
  );

  return (
    <StepUpContext.Provider value={run}>
      {children}
      {held !== null ? (
        <StepUpDialog key={held} visible={open} onDone={() => close(true)} onCancel={() => close(false)} />
      ) : null}
    </StepUpContext.Provider>
  );
}

export function useStepUp(): RunSensitive {
  const run = useContext(StepUpContext);
  if (!run) throw new Error('useStepUp outside StepUpProvider');
  return run;
}

/** Which proof the dialog asks for: the password while the account has no factor. */
export const stepUpMode = (m: Pick<MfaStatus, 'totp' | 'passkeys'> | null) =>
  m && (m.totp || m.passkeys.length > 0) ? 'factor' : 'password';

/** A passkey answers only on the host it was made on: the server lists `passkey` in `methods` only for this host. */
export const stepUpPasskeyHere = (m: Pick<MfaStatus, 'methods'> | null) => m?.methods.includes('passkey') ?? false;

function StepUpDialog({ visible, onDone, onCancel }: { visible: boolean; onDone: () => void; onCancel: () => void }) {
  const { t, error } = useT();
  const api = useApi();
  const [status, setStatus] = useState<MfaStatus | null | undefined>(undefined);
  const [value, setValue] = useState('');
  const [busy, setBusy] = useState(false);
  const [failure, setFailure] = useState<string | null>(null);
  useEffect(() => {
    let live = true;
    // Unknown (an older server, a network hiccup) falls back to the password, which such a server takes.
    mfaStatus(api).then(
      (m) => (live ? setStatus(m) : undefined),
      () => (live ? setStatus(null) : undefined),
    );
    return () => {
      live = false;
    };
  }, [api]);
  const mode = stepUpMode(status ?? null);
  const here = stepUpPasskeyHere(status ?? null);
  const passkey = mode === 'factor' && here && passkeysSupported();

  // Read at call time: a fading dialog keeps showing (and handing out) the handlers it had while open.
  const live = useRef(visible);
  useEffect(() => {
    live.current = visible;
    // Unmounted (a newer dialog took over) counts as closed too.
    return () => {
      live.current = false;
    };
  }, [visible]);

  const attempt = async (action: () => Promise<void>) => {
    // Enter after Cancel must not store a step-up the user just declined.
    if (!live.current || busy) return;
    setBusy(true);
    setFailure(null);
    try {
      await action();
      // Closed while the proof was in flight: the user declined, so the token it just stored must not stay.
      if (!live.current) {
        api.clearStepUp();
        return;
      }
      onDone();
    } catch (e) {
      // The server answers a wrong proof with 400; a 401 is an expired session and reads as such.
      const wrong = isApiError(e, 'wrong_password') || isApiError(e, 'wrong_code');
      // The status read failed and the password was refused: the account has a factor, so ask again what to show.
      if (isApiError(e, 'mfa_required')) void mfaStatus(api).then(setStatus, () => undefined);
      setFailure(
        isApiError(e, 'cancelled') ? null : wrong ? t(mode === 'factor' ? 'mfWrong' : 'cStepUpWrong') : error(e),
      );
      setValue('');
      setBusy(false);
    }
  };
  const confirm = () => void attempt(() => staffStepUp(api, mode === 'factor' ? { code: value } : value));
  // The dialog fades in once it knows what to ask, so the password field never swaps for a code field in view.
  if (status === undefined) return null;

  return (
    <GlassModal
      visible={visible}
      onRequestClose={busy ? () => undefined : onCancel}
      gutter={space.gutter}
      style={s.dialog}
    >
      <Txt variant="title" accessibilityRole="header">
        {t(mode === 'factor' ? 'mfStepUpTitle' : 'cStepUpTitle')}
      </Txt>
      <Txt color={light.inkSoft}>{t(mode === 'factor' ? 'mfStepUpBody' : 'cStepUpBody')}</Txt>
      {mode === 'factor' ? (
        <>
          {passkey ? (
            <SecondaryButton
              label={t('mfUsePasskey')}
              onPress={() => void attempt(() => staffStepUpPasskey(api))}
              disabled={busy}
            />
          ) : null}
          {status?.totp ? <CodeField value={value} onChange={setValue} onSubmit={confirm} /> : null}
          {!passkey && !status?.totp ? (
            <Txt color={light.inkSoft}>{t(here ? 'err_passkey_unsupported' : 'err_passkey_none')}</Txt>
          ) : null}
        </>
      ) : (
        <Field
          value={value}
          onChangeText={setValue}
          placeholder={t('cPassword')}
          accessibilityLabel={t('cPassword')}
          autoComplete="current-password"
          textContentType="password"
          secureTextEntry
          autoFocus
          onSubmitEditing={() => (value && !busy ? confirm() : undefined)}
        />
      )}
      {failure ? (
        <Txt color={light.danger} accessibilityRole="alert" accessibilityLiveRegion="polite">
          {failure}
        </Txt>
      ) : null}
      {mode === 'factor' && !status?.totp ? null : (
        <PrimaryButton
          label={t('cStepUpConfirm')}
          onPress={confirm}
          disabled={mode === 'factor' ? value.length !== 6 : value === ''}
          busy={busy}
        />
      )}
      <View style={s.cancel}>
        <TextButton label={t('cStepUpCancel')} onPress={onCancel} color={light.inkSoft} disabled={busy} />
      </View>
    </GlassModal>
  );
}

const s = StyleSheet.create({
  dialog: {
    alignSelf: 'center',
    width: '100%',
    maxWidth: 400,
    gap: space.md,
    padding: space.xxl,
    borderRadius: radii.card,
  },
  cancel: { alignItems: 'center' },
});
