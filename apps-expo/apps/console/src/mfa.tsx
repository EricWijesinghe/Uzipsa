// Pieces shared by the sign-in second step, the step-up dialog and the 로그인 보안 card: the authenticator QR code,
// the TOTP set-up form, the one-time recovery code list and the 6-digit code field.

import { useMemo, useState } from 'react';
import { StyleSheet, View } from 'react-native';
import { toQR } from 'toqr';

import type { TotpSetup } from '@uzipsa/api';
import { useT } from '@uzipsa/i18n';
import { Field, PrimaryButton, Txt, light, radii, space } from '@uzipsa/ui';

/** Quiet zone around a QR code, in modules (the standard asks for 4). */
const QUIET = 4;

/** Dark runs of a QR code, one per row segment: [row, column, length], plus the module count per side. */
export function qrRuns(text: string): { n: number; runs: [number, number, number][] } {
  const m = toQR(text);
  const n = Math.round(Math.sqrt(m.length));
  const runs: [number, number, number][] = [];
  for (let y = 0; y < n; y += 1) {
    let x = 0;
    while (x < n) {
      if (!m[y * n + x]) {
        x += 1;
        continue;
      }
      const start = x;
      while (x < n && m[y * n + x]) x += 1;
      runs.push([y, start, x - start]);
    }
  }
  return { n, runs };
}

/** The otpauth link as a QR code, drawn with plain views (whole pixels per module, so no seams). */
export function Qr({ text, size = 184 }: { text: string; size?: number }) {
  const { t } = useT();
  const { n, runs } = useMemo(() => qrRuns(text), [text]);
  const cell = Math.max(2, Math.floor(size / (n + QUIET * 2)));
  const side = cell * (n + QUIET * 2);
  return (
    <View
      style={[s.qr, { width: side, height: side }]}
      accessible
      accessibilityRole="image"
      accessibilityLabel={t('mfQrLabel')}
    >
      {runs.map(([y, x, w]) => (
        <View
          key={`${y}-${x}`}
          style={[s.module, { left: (x + QUIET) * cell, top: (y + QUIET) * cell, width: w * cell, height: cell }]}
        />
      ))}
    </View>
  );
}

/** "ABCD EFGH …": the setup key in groups of four, easier to type into an authenticator app. */
export const groupKey = (secret: string) => secret.replace(/(.{4})/g, '$1 ').trim();

/** Digits only, at most 6 (pasted codes often carry a space). */
export const codeDigits = (text: string) => text.replace(/\D/g, '').slice(0, 6);

export function CodeField({
  value,
  onChange,
  onSubmit,
}: {
  value: string;
  onChange: (v: string) => void;
  onSubmit: () => void;
}) {
  const { t } = useT();
  return (
    <Field
      value={value}
      onChangeText={(v) => onChange(codeDigits(v))}
      placeholder={t('mfCode')}
      accessibilityLabel={t('mfCode')}
      keyboardType="number-pad"
      autoComplete="one-time-code"
      textContentType="oneTimeCode"
      autoFocus
      onSubmitEditing={() => (value.length === 6 ? onSubmit() : undefined)}
    />
  );
}

/** Scan or type the key, then prove it with the first code. */
export function TotpSetupForm({
  setup,
  onCode,
  busy,
  failure,
}: {
  setup: TotpSetup;
  onCode: (code: string) => void;
  busy: boolean;
  failure: string | null;
}) {
  const { t } = useT();
  const [code, setCode] = useState('');
  return (
    <View style={s.gap}>
      <Txt color={light.inkSoft}>{t('mfTotpScan')}</Txt>
      <View style={s.center}>
        <Qr text={setup.otpauth_uri} />
      </View>
      <Txt variant="label" color={light.inkSoft}>
        {t('mfTotpKey')}
      </Txt>
      <Txt selectable style={s.key}>
        {groupKey(setup.secret)}
      </Txt>
      <CodeField value={code} onChange={setCode} onSubmit={() => onCode(code)} />
      {failure ? (
        <Txt color={light.danger} accessibilityRole="alert" accessibilityLiveRegion="polite">
          {failure}
        </Txt>
      ) : null}
      <PrimaryButton label={t('mfConfirm')} onPress={() => onCode(code)} disabled={code.length !== 6} busy={busy} />
    </View>
  );
}

/** Recovery codes, shown once; the screen moves on when the person says they kept them. */
export function RecoveryCodes({ codes, onDone }: { codes: string[]; onDone: () => void }) {
  const { t } = useT();
  return (
    <View style={s.gap}>
      <Txt color={light.inkSoft}>{t('mfRecoveryShow')}</Txt>
      <View style={s.codes}>
        {codes.map((c) => (
          <Txt key={c} selectable style={s.key}>
            {c}
          </Txt>
        ))}
      </View>
      <PrimaryButton label={t('mfRecoverySaved')} onPress={onDone} />
    </View>
  );
}

const s = StyleSheet.create({
  gap: { gap: space.md },
  center: { alignItems: 'center' },
  qr: { position: 'relative', backgroundColor: light.surface, borderRadius: radii.card, overflow: 'hidden' },
  module: { position: 'absolute', backgroundColor: light.ink },
  key: { fontFamily: 'monospace', letterSpacing: 1 },
  codes: {
    flexDirection: 'row',
    flexWrap: 'wrap',
    columnGap: space.xl,
    rowGap: space.xs,
    padding: space.md,
    borderRadius: radii.card,
    borderWidth: StyleSheet.hairlineWidth,
    borderColor: light.line,
  },
});
