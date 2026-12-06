import { useQuery } from '@tanstack/react-query';

import { getBrand, useApi } from '@uzipsa/api';
import { textFor, useT } from '@uzipsa/i18n';
import { InfoRow } from '@uzipsa/ui';

import { Loading, Screen } from '../../src/screen';

const str = (v: unknown) => (typeof v === 'string' ? v : '');

/** 사업자 정보: the seller details the console's business settings publish through `/brand`. */
export default function BusinessInfo() {
  const { t, lang } = useT();
  const api = useApi();
  const brand = useQuery({ queryKey: ['brand'], queryFn: () => getBrand(api) });
  const b = brand.data;
  const c = (b?.company ?? {}) as Record<string, unknown>;
  const rows: [string, string][] = b
    ? [
        [t('cSetupLegalName'), str(c.legal_name)],
        [t('cSetupCeo'), str(c.ceo)],
        [t('cSetupRegNo'), str(c.registration_no)],
        [t('cSetupMailOrderNo'), str(c.mail_order_no)],
        [t('cSetupAddress'), str(c.address)],
        [t('receiptPhone'), str(b.support_phone)],
        [t('accountEmail'), str(b.support_email)],
        [t('cSetupSupportHours'), textFor(str(b.support_hours), lang) || t('chatHours')],
        [t('cSetupHostingProvider'), str(c.hosting_provider)],
      ]
    : [];
  return (
    <Screen title={t('bizInfoTitle')}>
      {b === undefined ? <Loading error={brand.error} onRetry={() => void brand.refetch()} /> : null}
      {rows
        .filter(([, v]) => v !== '')
        .map(([label, value]) => (
          <InfoRow key={label} label={label} value={value} />
        ))}
    </Screen>
  );
}
