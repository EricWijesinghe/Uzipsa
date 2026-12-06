import { useCallback, useEffect, useRef, useState, type ReactNode } from 'react';
import { AppState, StyleSheet, View } from 'react-native';

import { Field, PrimaryButton, TextButton } from './controls';
import { Txt } from './text';
import { light, space } from './tokens';

/** M10.2 phone unlock, as @uzipsa/api's AppLock shapes it (kept structural: ui does not import the api package). */
export type LockKind = 'none' | 'pin' | 'biometric';
export interface LockLike {
  kind(): Promise<LockKind>;
  tryPin(pin: string): Promise<'ok' | 'wrong' | 'wiped'>;
  tryBiometric(prompt: string): Promise<boolean>;
}

export interface LockLabels {
  title: string;
  pinHint: string;
  wrong: string;
  biometric: string;
  prompt: string;
}

const PIN_DIGITS = 6;
/** Back from the background after this long, the app asks again. */
export const RELOCK_MS = 60_000;

/**
 * Asks for the PIN (or the fingerprint / face first) before showing `children`: at a cold start and after a minute in
 * the background, while `active` (signed in). A fifth wrong PIN signs out (AppLock), and the sign-in screen follows.
 */
export function LockGate({
  lock,
  active,
  labels,
  children,
  now = Date.now,
}: {
  lock: LockLike;
  active: boolean;
  labels: LockLabels;
  children: ReactNode;
  now?: () => number;
}) {
  const [state, setState] = useState<'checking' | 'locked' | 'open'>(active ? 'checking' : 'open');
  const [kind, setKind] = useState<LockKind>('none');
  const [pin, setPin] = useState('');
  const [error, setError] = useState(false);
  const away = useRef<number | null>(null);

  const bio = useCallback(async () => {
    if (await lock.tryBiometric(labels.prompt)) setState('open');
  }, [lock, labels.prompt]);

  /** Locks for the kind the phone holds (after the read, so no state is set inside an effect body). */
  const show = useCallback(
    (k: LockKind) => {
      setKind(k);
      if (k === 'none') return setState('open');
      setPin('');
      setError(false);
      setState('locked');
      if (k === 'biometric') void bio();
    },
    [bio],
  );
  const check = useCallback(
    () =>
      lock
        .kind()
        .catch((): LockKind => 'none')
        .then(show),
    [lock, show],
  );

  useEffect(() => {
    if (active) void check();
    // Only a cold start locks; a sign-in that just happened is its own proof.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  useEffect(() => {
    const sub = AppState.addEventListener('change', (s) => {
      if (s === 'background') away.current = now();
      else if (s === 'active' && away.current !== null) {
        const gone = now() - away.current;
        away.current = null;
        if (active && gone >= RELOCK_MS) void check();
      }
    });
    return () => sub.remove();
  }, [active, check, now]);

  const enter = async (value: string) => {
    setPin(value);
    if (value.length < PIN_DIGITS) return;
    const r = await lock.tryPin(value);
    setPin('');
    if (r === 'wrong') return setError(true);
    setState('open'); // 'ok', or 'wiped': signed out, so the sign-in screen shows
  };

  if (!active || state === 'open') return <>{children}</>;
  if (state === 'checking') return <View style={s.page} />;
  return (
    <View style={s.page}>
      <View style={s.box}>
        <Txt variant="title">{labels.title}</Txt>
        <Txt color={light.inkMuted}>{labels.pinHint}</Txt>
        <Field
          value={pin}
          onChangeText={(v) => void enter(v.replace(/\D/g, '').slice(0, PIN_DIGITS))}
          keyboardType="number-pad"
          secureTextEntry
          maxLength={PIN_DIGITS}
          autoFocus={kind === 'pin'}
          accessibilityLabel={labels.pinHint}
          testID="lock-pin"
        />
        {error ? <Txt color={light.danger}>{labels.wrong}</Txt> : null}
        {kind === 'biometric' ? <TextButton label={labels.biometric} onPress={() => void bio()} /> : null}
      </View>
    </View>
  );
}

export interface UnlockSetupLabels {
  state: Record<LockKind, string>;
  setPin: string;
  pin: string;
  pinAgain: string;
  mismatch: string;
  save: string;
  biometric: string;
  off: string;
  /** Closes the PIN fields without saving (the screen's own 취소). */
  cancel?: string;
}

/** The settings card's body: the unlock now, a PIN (entered twice), fingerprint / face on top of it, or none. */
export function UnlockSetup({
  kind,
  biometricAvailable,
  labels,
  busy = false,
  onPin,
  onBiometric,
  onOff,
  required = false,
}: {
  /** The office requires a lock: no "opens without a lock" line, and setting a PIN is the screen's main button. */
  required?: boolean;
  kind: LockKind;
  biometricAvailable: boolean;
  labels: UnlockSetupLabels;
  busy?: boolean;
  onPin: (pin: string) => void;
  onBiometric: () => void;
  onOff: () => void;
}) {
  const [editing, setEditing] = useState(false);
  const [a, setA] = useState('');
  const [b, setB] = useState('');
  const digits = (v: string) => v.replace(/\D/g, '').slice(0, PIN_DIGITS);
  const ready = a.length === PIN_DIGITS && a === b;
  return (
    <View style={s.setup}>
      {required && kind === 'none' ? null : <Txt>{labels.state[kind]}</Txt>}
      {editing ? (
        <>
          <Field
            value={a}
            onChangeText={(v) => setA(digits(v))}
            keyboardType="number-pad"
            secureTextEntry
            placeholder={labels.pin}
            accessibilityLabel={labels.pin}
            testID="setup-pin"
          />
          <Field
            value={b}
            onChangeText={(v) => setB(digits(v))}
            keyboardType="number-pad"
            secureTextEntry
            placeholder={labels.pinAgain}
            accessibilityLabel={labels.pinAgain}
            testID="setup-pin-again"
          />
          {b.length === PIN_DIGITS && a !== b ? <Txt color={light.danger}>{labels.mismatch}</Txt> : null}
          <PrimaryButton
            label={labels.save}
            disabled={!ready}
            busy={busy}
            onPress={() => {
              onPin(a);
              setEditing(false);
              setA('');
              setB('');
            }}
          />
          {labels.cancel ? (
            <TextButton
              label={labels.cancel}
              onPress={() => {
                setEditing(false);
                setA('');
                setB('');
              }}
              disabled={busy}
            />
          ) : null}
        </>
      ) : required ? (
        <PrimaryButton label={labels.setPin} onPress={() => setEditing(true)} disabled={busy} />
      ) : (
        <TextButton label={labels.setPin} onPress={() => setEditing(true)} disabled={busy} />
      )}
      {kind === 'pin' && biometricAvailable ? (
        <TextButton label={labels.biometric} onPress={onBiometric} disabled={busy} />
      ) : null}
      {kind !== 'none' ? <TextButton label={labels.off} color={light.danger} onPress={onOff} disabled={busy} /> : null}
    </View>
  );
}

const s = StyleSheet.create({
  page: { flex: 1, backgroundColor: light.canvas, justifyContent: 'center', padding: space.gutter },
  box: { gap: space.md },
  setup: { gap: space.sm },
});
