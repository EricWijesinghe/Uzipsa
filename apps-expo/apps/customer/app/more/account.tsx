import { useQueryClient } from '@tanstack/react-query';
import { useRouter } from '../../src/router';
import { useState } from 'react';

import { queryKeys, updateMe, useApi } from '@uzipsa/api';
import { formatKoreanPhone } from '@uzipsa/domain';
import { useT } from '@uzipsa/i18n';
import { Field, Hairline, InfoRow, ListRow, SecondaryButton, Txt, light, useToast } from '@uzipsa/ui';

import { useMe } from '../../src/api';
import { fullDate } from '../../src/flow';
import { Loading, Screen, Section } from '../../src/screen';

const NAME_MAX = 40;

/**
 * 계정정보 (m06): name, phone, joined date, then 동의 관리, 내 데이터 내려받기 (m06a) and 회원 탈퇴 (m06b).
 * No identity verification in V1.
 */
export default function Account() {
  const { t, error, lang } = useT();
  const api = useApi();
  const router = useRouter();
  const toast = useToast();
  const queryClient = useQueryClient();
  const me = useMe();
  const [name, setName] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const run = async (action: () => Promise<void>) => {
    setBusy(true);
    try {
      await action();
    } catch (e) {
      toast(error(e));
    } finally {
      setBusy(false);
    }
  };
  const saveName = () =>
    run(async () => {
      await updateMe(api, { name: (name ?? '').trim() });
      await queryClient.invalidateQueries({ queryKey: queryKeys.me });
      void queryClient.invalidateQueries({ queryKey: queryKeys.coupons }); // the first name brings the welcome pack
      setName(null);
    });

  if (!me.data) {
    return (
      <Screen title={t('moreAccount')}>
        <Loading error={me.error} onRetry={() => void me.refetch()} />
      </Screen>
    );
  }
  const current = name ?? me.data.name ?? '';
  return (
    <Screen title={t('moreAccount')}>
      <Section title={t('accountName')}>
        <Field value={current} onChangeText={setName} accessibilityLabel={t('accountName')} maxLength={NAME_MAX} />
        {name !== null ? (
          <SecondaryButton label={t('save')} onPress={() => void saveName()} disabled={busy || current.trim() === ''} />
        ) : null}
      </Section>
      <InfoRow label={t('accountPhone')} value={formatKoreanPhone(me.data.phone)} />
      <Txt variant="small" color={light.inkMuted}>
        {t('accountJoined', { date: fullDate(me.data.created_at.slice(0, 10), lang) })}
      </Txt>
      <Hairline />
      <ListRow inset={0} title={t('pvManage')} onPress={() => router.push('/more/consents')} />
      <ListRow inset={0} title={t('pvExport')} onPress={() => router.push('/more/export')} />
      <ListRow inset={0} title={t('deleteAccount')} onPress={() => router.push('/more/withdraw')} />
    </Screen>
  );
}
