import MaterialIcons from '@expo/vector-icons/MaterialIcons';
import { useRouter } from '../../src/router';
import { useState } from 'react';
import { StyleSheet, View } from 'react-native';

import { deleteMe, useApi } from '@uzipsa/api';
import { couponUsable } from '@uzipsa/domain';
import { useT } from '@uzipsa/i18n';
import { CheckRow, ConfirmDialog, Hairline, PrimaryButton, Txt, light, space, useToast } from '@uzipsa/ui';

import { useCoupons } from '../../src/api';
import { clearPending } from '../../src/pending';
import { dropPushToken } from '../../src/push-token';
import { Screen } from '../../src/screen';

const NOTE_ICON = 20;
/** m06b spaces the three notes 10 apart. */
const NOTE_GAP = 10;

function Note({ text }: { text: string }) {
  return (
    <View style={s.note}>
      <MaterialIcons name="info-outline" size={NOTE_ICON} color={light.inkMuted} style={s.noteIcon} />
      <Txt style={s.grow}>{text}</Txt>
    </View>
  );
}

/**
 * 회원 탈퇴 (m06b): what leaving means, a check that turns the button on, then the last question (m06c). The server
 * refuses while a booking is in progress and says why.
 */
export default function Withdraw() {
  const { t, error } = useT();
  const api = useApi();
  const router = useRouter();
  const toast = useToast();
  const coupons = (useCoupons().data ?? []).filter((c) => couponUsable(c)).length;
  const [agreed, setAgreed] = useState(false);
  const [asking, setAsking] = useState(false);
  const [busy, setBusy] = useState(false);

  const remove = async () => {
    setBusy(true);
    try {
      // The push token goes first, while the session can still unlink it: no more pushes for this member here.
      await dropPushToken(api);
      await deleteMe(api);
      setAsking(false);
      await clearPending();
      await api.session.clear();
      toast(t('withdrawDone'));
      router.replace('/');
    } catch (e) {
      setAsking(false);
      toast(error(e));
    } finally {
      setBusy(false);
    }
  };

  return (
    <Screen
      title={t('deleteAccount')}
      footer={<PrimaryButton label={t('withdrawCta')} disabled={!agreed} onPress={() => setAsking(true)} />}
    >
      <Txt variant="headline">{t('withdrawHeadline')}</Txt>
      <View style={s.notes}>
        <Note text={t('withdrawActive')} />
        {coupons > 0 ? <Note text={t('withdrawCoupons', { n: coupons })} /> : null}
        <Note text={t('withdrawRecords')} />
      </View>
      <Hairline />
      <CheckRow label={t('withdrawAgree')} checked={agreed} onChange={setAgreed} />
      <ConfirmDialog
        visible={asking}
        title={t('withdrawConfirmTitle')}
        body={t('withdrawConfirmBody')}
        confirmLabel={t('withdrawConfirm')}
        cancelLabel={t('close')}
        danger
        busy={busy}
        onConfirm={() => void remove()}
        onCancel={() => setAsking(false)}
      />
    </Screen>
  );
}

const s = StyleSheet.create({
  notes: { gap: NOTE_GAP },
  note: { flexDirection: 'row', alignItems: 'flex-start', gap: space.sm },
  noteIcon: { marginTop: 1 },
  grow: { flex: 1 },
});
