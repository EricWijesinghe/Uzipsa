// 탈퇴·개인정보 요청: find the customer by phone, then hand over a copy of their data (CSV) or delete the account.
// Both ask for the password again (step-up); a deletion also needs the customer's phone typed again and is
// idempotent. The log lists every request handled.

import { useState } from 'react';
import { StyleSheet, View } from 'react-native';

import {
  isApiError,
  privacyCustomer,
  privacyDelete,
  privacyExport,
  privacyRequests,
  useApi,
  useSession,
  type Json,
} from '@uzipsa/api';
import { formatKoreanPhone, phoneDigits } from '@uzipsa/domain';
import { useT, type T } from '@uzipsa/i18n';
import { PrimaryButton, SecondaryButton, TextButton, Txt, light, space, useToast } from '@uzipsa/ui';
import { GlassDialog } from '@uzipsa/ui/src/glass';

import { saveBlob } from '../files';
import { Card, LabeledField, Loaded, Muted, Screen, str, useAdmin, useRun } from '../kit';
import { isAdmin } from '../nav';
import { auditStamp } from './audit';

/** True when the typed phone is the customer's (digits compared). */
export const phoneMatches = (typed: string, phone: string) =>
  phoneDigits(typed) !== '' && phoneDigits(typed) === phoneDigits(phone);

/** "자료 사본 · 완료 · 김직원 · 2026.11.26 14:05". */
export const requestLine = (t: T, r: Json, lang: 'ko' | 'en' = 'ko') =>
  [
    t(r.kind === 'delete' ? 'prqKindDelete' : 'prqKindExport'),
    t(r.status === 'failed' ? 'prqStatusFailed' : 'prqStatusDone'),
    str(r.staff_name),
    auditStamp(str(r.created_at), lang),
  ]
    .filter(Boolean)
    .join(' · ');

export default function PrivacyScreen() {
  const { t, lang } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const [phone, setPhone] = useState('');
  const [found, setFound] = useState<Json[] | null>(null);
  const log = useAdmin(['privacy-requests'], privacyRequests);
  const find = async () => {
    const rows = await run(() => privacyCustomer(api, phoneDigits(phone)));
    if (rows) setFound(rows);
  };
  return (
    <Screen>
      <Muted>{t('prqIntro')}</Muted>
      <Card>
        <LabeledField
          label={t('prqPhone')}
          value={phone}
          onChangeText={setPhone}
          keyboardType="phone-pad"
          onSubmitEditing={() => void find()}
        />
        <PrimaryButton
          compact
          label={t('prqFind')}
          onPress={() => void find()}
          disabled={phoneDigits(phone).length < 9}
          busy={busy}
        />
        {found?.length === 0 ? <Muted>{t('prqNotFound')}</Muted> : null}
        {(found ?? []).map((c) => (
          <CustomerRow key={str(c.id)} c={c} onDeleted={() => setFound(null)} />
        ))}
      </Card>
      <Card title={t('prqLog')}>
        <Loaded query={log}>
          {(rows) =>
            rows.length === 0 ? (
              <Muted>{t('prqLogEmpty')}</Muted>
            ) : (
              <>
                {rows.map((r, i) => (
                  <Txt key={str(r.id) || i}>{requestLine(t, r, lang)}</Txt>
                ))}
              </>
            )
          }
        </Loaded>
      </Card>
    </Screen>
  );
}

function CustomerRow({ c, onDeleted }: { c: Json; onDeleted: () => void }) {
  const { t } = useT();
  const api = useApi();
  const toast = useToast();
  const { role } = useSession();
  const { run, busy } = useRun();
  const [asking, setAsking] = useState(false);
  const [typed, setTyped] = useState('');
  const id = str(c.id);
  const exportCsv = async () => {
    const blob = await run(() => privacyExport(api, id), { done: 'prqExported' });
    if (blob) saveBlob(blob, `customer-${id}.csv`);
  };
  const remove = async () => {
    if (!phoneMatches(typed, str(c.phone))) return toast(t('prqPhoneMismatch'));
    const ok = await run(() => privacyDelete(api, id, phoneDigits(typed)), {
      done: 'prqDeleteDone',
      failure: (e) => (isApiError(e, 'phone_confirmation_mismatch') ? t('prqPhoneMismatch') : null),
    });
    if (ok !== undefined) {
      setAsking(false);
      onDeleted();
    }
  };
  return (
    <View style={s.customer}>
      <Txt weight="700">{`${str(c.name) || t('nameNone')} · ${formatKoreanPhone(str(c.phone))}`}</Txt>
      <Muted>{`${t('prqBookings')} ${str(c.bookings ?? 0)}`}</Muted>
      <View style={s.buttons}>
        <SecondaryButton label={t('prqExport')} onPress={() => void exportCsv()} disabled={busy} />
        {isAdmin(role) ? (
          <TextButton label={t('prqDelete')} color={light.danger} onPress={() => setAsking(true)} />
        ) : (
          <Muted>{t('prqDeleteAdminOnly')}</Muted>
        )}
      </View>
      <GlassDialog
        visible={asking}
        title={t('prqDelete')}
        body={t('prqDeleteAsk')}
        confirmLabel={t('prqDelete')}
        danger
        cancelLabel={t('cancel')}
        busy={busy}
        onCancel={() => setAsking(false)}
        onConfirm={() => void remove()}
      >
        <LabeledField label={t('prqPhoneAgain')} value={typed} onChangeText={setTyped} keyboardType="phone-pad" />
      </GlassDialog>
    </View>
  );
}

const s = StyleSheet.create({
  customer: {
    gap: space.xs,
    paddingTop: space.md,
    borderTopWidth: StyleSheet.hairlineWidth,
    borderTopColor: light.line,
  },
  buttons: { flexDirection: 'row', alignItems: 'center', gap: space.md, flexWrap: 'wrap' },
});
