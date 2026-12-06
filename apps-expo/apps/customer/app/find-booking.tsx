import { useState } from 'react';
import { StyleSheet, View } from 'react-native';

import { isApiError, lookupOldBooking, useApi, useSession, type OldBooking } from '@uzipsa/api';
import { useT } from '@uzipsa/i18n';
import { EmptyState, Field, InfoRow, PrimaryButton, Txt, light, radii, space } from '@uzipsa/ui';

import { useFeatures } from '../src/booking-extras';
import { useRouter } from '../src/router';
import { Screen } from '../src/screen';

const NUMBER_MAX = 64;
const PHONE_MAX = 20;

/**
 * 예전 예약 찾기 (M6.2, switch alias_lookup): an imported CLEANUS or brain booking by its old number and this account's
 * phone. Every miss reads the same (the server answers one 404 for all of them); the result is read-only, since imported
 * bookings stay with the office until the old systems close.
 */
export default function FindBooking() {
  const { t } = useT();
  const { signedIn } = useSession(); // reached from the signed-in bookings tab only
  return <Screen title={t('cxFindTitle')}>{signedIn ? <Find /> : null}</Screen>;
}

function Find() {
  const { t, error, service } = useT();
  const api = useApi();
  const router = useRouter();
  const on = useFeatures().alias_lookup === true;
  const [number, setNumber] = useState('');
  const [phone, setPhone] = useState('');
  const [busy, setBusy] = useState(false);
  const [found, setFound] = useState<OldBooking | null>(null);
  const [problem, setProblem] = useState<string | null>(null);
  // Switched off by the office: say so and lead back, instead of a blank page.
  if (!on)
    return (
      <EmptyState
        art="box_empty"
        message={t('cxFindOff')}
        action={<PrimaryButton label={t('bkGoBookings')} onPress={() => router.replace('/bookings')} />}
      />
    );
  const find = async () => {
    setBusy(true);
    setFound(null);
    setProblem(null);
    try {
      setFound(await lookupOldBooking(api, number.trim(), phone.trim()));
    } catch (e) {
      setProblem(isApiError(e, 'not_found') ? t('cxFindNone') : error(e));
    } finally {
      setBusy(false);
    }
  };
  return (
    <View style={s.body}>
      <Txt variant="small" color={light.inkMuted}>
        {t('cxFindHint')}
      </Txt>
      <Field
        value={number}
        onChangeText={setNumber}
        placeholder={t('cxFindNumber')}
        accessibilityLabel={t('cxFindNumber')}
        maxLength={NUMBER_MAX}
        autoCapitalize="characters"
      />
      <Field
        value={phone}
        onChangeText={setPhone}
        placeholder={t('cxFindPhone')}
        accessibilityLabel={t('cxFindPhone')}
        maxLength={PHONE_MAX}
        keyboardType="phone-pad"
      />
      <PrimaryButton
        label={t('cxFindSubmit')}
        onPress={() => void find()}
        busy={busy}
        disabled={!number.trim() || !phone.trim()}
      />
      {problem ? (
        <Txt color={light.danger} accessibilityRole="alert">
          {problem}
        </Txt>
      ) : null}
      {found ? (
        <View style={s.card}>
          <Txt weight="700">{service(found.service_code)}</Txt>
          <InfoRow label={t('cxFindOld')} value={found.old_number} />
          <InfoRow label={t('cxFindNew')} value={found.number} />
          <InfoRow label={t('cxFindVisit')} value={found.visit_date} />
          {found.road_address ? <InfoRow label={t('cxFindAddress')} value={found.road_address} /> : null}
        </View>
      ) : null}
    </View>
  );
}

const s = StyleSheet.create({
  body: { gap: space.md },
  card: { borderWidth: 1, borderColor: light.line, borderRadius: radii.card, padding: space.lg, gap: space.sm },
});
