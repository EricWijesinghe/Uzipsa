import { couponUsable, type Coupon } from '@uzipsa/domain';
import { useT } from '@uzipsa/i18n';
import { EmptyState, ListRow, Txt, light } from '@uzipsa/ui';

import { useCoupons } from '../../src/api';
import { monthDay } from '../../src/flow';
import { couponName } from '../../src/pay';
import { Loading, Screen, Section } from '../../src/screen';

/** 쿠폰: usable coupons first, then used or expired ones. One coupon per booking, picked when paying. */
export default function Coupons() {
  const { t, won, service, lang } = useT();
  const coupons = useCoupons();
  const all = coupons.data ?? [];
  const usable = all.filter((c) => couponUsable(c));
  const rest = all.filter((c) => !couponUsable(c));
  const row = (c: Coupon) => (
    <ListRow
      key={c.id}
      inset={0}
      title={`${won(c.amount)} · ${couponName(c.name)}`}
      subtitle={[
        c.service_code ? service(c.service_code) : t('couponAnyService'),
        c.used_booking_id
          ? t('couponUsed')
          : couponUsable(c)
            ? t('couponUntil', { date: monthDay(c.expires_at.slice(0, 10), lang) })
            : t('couponExpired'),
      ].join(' · ')}
    />
  );
  return (
    <Screen title={t('moreCoupons')}>
      {coupons.data === undefined ? <Loading error={coupons.error} onRetry={() => void coupons.refetch()} /> : null}
      {coupons.data && all.length === 0 ? <EmptyState art="banner_coupon" message={t('couponsEmpty')} /> : null}
      {usable.length > 0 ? <Section title={t('couponsAvailableTitle')}>{usable.map(row)}</Section> : null}
      {rest.length > 0 ? <Section title={t('couponsPastTitle')}>{rest.map(row)}</Section> : null}
      <Txt variant="small" color={light.inkMuted}>
        {t('couponsNote')}
      </Txt>
    </Screen>
  );
}
