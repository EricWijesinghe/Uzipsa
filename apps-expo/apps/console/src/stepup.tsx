import { createContext, useCallback, useContext, useEffect, useRef, useState, type ReactNode } from 'react';
import { StyleSheet, View } from 'react-native';

import { isApiError, staffStepUp, useApi, withStepUp } from '@uzipsa/api';
import { useT } from '@uzipsa/i18n';
import { Field, PrimaryButton, TextButton, Txt, light, radii, space } from '@uzipsa/ui';
import { GlassModal, useHeld } from '@uzipsa/ui/src/glass';

type RunSensitive = <T>(action: () => Promise<T>) => Promise<T>;

const StepUpContext = createContext<RunSensitive | null>(null);

/**
 * Sensitive staff calls (refunds, owner settings, exports) go through `useStepUp()`: when the server answers
 * 403 `stepup_required`, a dialog asks for the account password again, then the call runs once more.
 */
export function StepUpProvider({ children }: { children: ReactNode }) {
  const [open, setOpen] = useState(false);
  // A fresh dialog (empty password, no old error) each time it opens; the closing one keeps its state while it fades
  // and unmounts after, so the typed password does not linger.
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
  const run = useCallback<RunSensitive>((action) => withStepUp(action, confirmPassword), [confirmPassword]);

  return (
    <StepUpContext.Provider value={run}>
      {children}
      {held !== null ? (
        <PasswordDialog key={held} visible={open} onDone={() => close(true)} onCancel={() => close(false)} />
      ) : null}
    </StepUpContext.Provider>
  );
}

export function useStepUp(): RunSensitive {
  const run = useContext(StepUpContext);
  if (!run) throw new Error('useStepUp outside StepUpProvider');
  return run;
}

function PasswordDialog({ visible, onDone, onCancel }: { visible: boolean; onDone: () => void; onCancel: () => void }) {
  const { t, error } = useT();
  const api = useApi();
  const [password, setPassword] = useState('');
  const [busy, setBusy] = useState(false);
  const [failure, setFailure] = useState<string | null>(null);
  // Read at call time: a fading dialog keeps showing (and handing out) the handlers it had while open.
  const live = useRef(visible);
  useEffect(() => {
    live.current = visible;
  }, [visible]);

  const confirm = async () => {
    // Enter after Cancel must not store a step-up the user just declined.
    if (!live.current || busy) return;
    setBusy(true);
    setFailure(null);
    try {
      await staffStepUp(api, password);
      onDone();
    } catch (e) {
      setFailure(isApiError(e) && e.status === 401 ? t('cStepUpWrong') : error(e));
      setPassword('');
      setBusy(false);
    }
  };

  return (
    <GlassModal visible={visible} onRequestClose={onCancel} gutter={space.gutter} style={s.dialog}>
      <Txt variant="title" accessibilityRole="header">
        {t('cStepUpTitle')}
      </Txt>
      <Txt color={light.inkSoft}>{t('cStepUpBody')}</Txt>
      <Field
        value={password}
        onChangeText={setPassword}
        placeholder={t('cPassword')}
        accessibilityLabel={t('cPassword')}
        autoComplete="current-password"
        secureTextEntry
        autoFocus
        onSubmitEditing={() => (password ? void confirm() : undefined)}
      />
      {failure ? (
        <Txt color={light.danger} accessibilityRole="alert" accessibilityLiveRegion="polite">
          {failure}
        </Txt>
      ) : null}
      <PrimaryButton
        label={t('cStepUpConfirm')}
        onPress={() => void confirm()}
        disabled={password === ''}
        busy={busy}
      />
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
