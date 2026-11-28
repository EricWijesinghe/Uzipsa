import { createContext, useCallback, useContext, useRef, useState, type ReactNode } from 'react';
import { Modal, StyleSheet, View } from 'react-native';

import { isApiError, staffStepUp, useApi, withStepUp } from '@uzipsa/api';
import { useT } from '@uzipsa/i18n';
import { Field, PrimaryButton, TextButton, Txt, light, radii, space } from '@uzipsa/ui';

type RunSensitive = <T>(action: () => Promise<T>) => Promise<T>;

const StepUpContext = createContext<RunSensitive | null>(null);

/**
 * Sensitive staff calls (refunds, owner settings, exports) go through `useStepUp()`: when the server answers
 * 403 `stepup_required`, a dialog asks for the account password again, then the call runs once more.
 */
export function StepUpProvider({ children }: { children: ReactNode }) {
  const [open, setOpen] = useState(false);
  const resolver = useRef<((ok: boolean) => void) | null>(null);

  const confirmPassword = useCallback(
    () =>
      new Promise<boolean>((resolve) => {
        resolver.current?.(false);
        resolver.current = resolve;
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
      {open ? <PasswordDialog onDone={() => close(true)} onCancel={() => close(false)} /> : null}
    </StepUpContext.Provider>
  );
}

export function useStepUp(): RunSensitive {
  const run = useContext(StepUpContext);
  if (!run) throw new Error('useStepUp outside StepUpProvider');
  return run;
}

function PasswordDialog({ onDone, onCancel }: { onDone: () => void; onCancel: () => void }) {
  const { t, error } = useT();
  const api = useApi();
  const [password, setPassword] = useState('');
  const [busy, setBusy] = useState(false);
  const [failure, setFailure] = useState<string | null>(null);

  const confirm = async () => {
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
    <Modal transparent animationType="fade" onRequestClose={onCancel}>
      <View style={s.scrim}>
        <View style={s.dialog} accessibilityViewIsModal>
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
            onSubmitEditing={() => (password && !busy ? void confirm() : undefined)}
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
        </View>
      </View>
    </Modal>
  );
}

const s = StyleSheet.create({
  scrim: {
    flex: 1,
    alignItems: 'center',
    justifyContent: 'center',
    padding: space.gutter,
    backgroundColor: 'rgba(23,35,44,0.4)',
  },
  dialog: {
    width: '100%',
    maxWidth: 400,
    gap: space.md,
    padding: space.xxl,
    borderRadius: radii.card,
    backgroundColor: light.surface,
  },
  cancel: { alignItems: 'center' },
});
