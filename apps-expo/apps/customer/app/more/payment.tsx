import { useLocalSearchParams } from 'expo-router';
import { useRouter } from '../../src/router';
import { StyleSheet, View } from 'react-native';

import { visitLabel } from '@uzipsa/domain';
import { useT } from '@uzipsa/i18n';
import { Hairline, Icon, InfoRow, ListRow, StatusPill, Txt, light, space } from '@uzipsa/ui';

import { useBooking } from '../../src/api';
import { bookingPath, methodLabel } from '../../src/flow';
import { isRefund, stampLabel, useCheckouts, useRefund } from '../../src/payments';
import { Loading, Screen } from '../../src/screen';

const ART = 60;
const ART_GAP = 14;

/**
 * 결제 상세 (m04a) and, for a refunded payment, 환불 상세 (m04b): the service and amount on top, the money lines as on
 * 결제 금액 확인 (c17) or the cancel sheet (c20a), then method and times.
 * shortcut: no 카드 영수증 보기 yet: the server keeps no PG receipt link; add the button when checkouts carry one.
 */
export default function PaymentDetail() {
  const { id } = useLocalSearchParams<{ id: string }>();
  const { t, won, lang, service } = useT();
  const router = useRouter();
  const list = useCheckouts();
  const c = list.data?.find((x) => x.id === id);
  const booking = useBooking(c?.bookingId || null);
  const b = booking.data;
  const refund = c !== undefined && isRefund(c, b);
  const money = useRefund(refund ? b?.number : undefined).data;

  if (!c || !b) {
    const error = list.error ?? booking.error;
    return (
      <Screen title={t('payDetailTitle')}>
        <Loading error={error} onRetry={() => void (list.error ? list.refetch() : booking.refetch())} />
      </Screen>
    );
  }
  const discount = b.discount ?? 0;
  const refunded = money?.refunded ?? 0;
  return (
    <Screen title={t('payDetailTitle')}>
      <View style={s.head}>
        <Icon id={`svc_${b.service_code}`} size={ART} />
        <View style={s.headText}>
          {refund ? (
            <StatusPill tone="cancelled" label={t('payRefundPill')} />
          ) : (
            <StatusPill tone="paid" label={t('payStatusPaid')} />
          )}
          <Txt variant="title">{won(c.amount)}</Txt>
          <Txt variant="small" color={light.inkMuted}>
            {`${service(b.service_code)} · ${visitLabel(b.visit_date, b.start_hour, lang)}`}
          </Txt>
        </View>
      </View>
      <Hairline />
      {refund ? (
        <View style={s.lines}>
          <InfoRow label={t('payDueAmount')} value={won(c.amount)} />
          <InfoRow label={t('payCancelFee')} value={money ? won(Math.max(0, c.amount - refunded)) : ''} />
          <Hairline />
          <InfoRow label={t('payRefundAmount')} value={money ? won(refunded) : ''} strong />
        </View>
      ) : (
        <View style={s.lines}>
          <InfoRow label={t('payQuoteAmount')} value={won(b.final_price ?? c.amount + discount)} />
          {discount > 0 ? <InfoRow label={t('payCouponDiscount')} value={`−${won(discount)}`} /> : null}
          <Hairline />
          <InfoRow label={t('payDueAmount')} value={won(c.amount)} strong />
        </View>
      )}
      <Hairline />
      <View style={s.lines}>
        <InfoRow label={t('payMethodLabel')} value={methodLabel(c.method, t)} />
        <InfoRow label={t('payPaidAt')} value={c.createdAt ? stampLabel(c.createdAt, lang) : ''} />
        {refund ? (
          <InfoRow
            label={t('payRefundedAt')}
            value={typeof b.cancelled_at === 'string' ? stampLabel(b.cancelled_at, lang) : ''}
          />
        ) : (
          <InfoRow label={t('payOrderNumber')} value={b.number} />
        )}
      </View>
      {refund ? (
        <Txt variant="small" color={light.inkMuted}>
          {t('payRefundNote')}
        </Txt>
      ) : (
        <>
          <Hairline />
          <ListRow inset={0} title={t('payBookingDetail')} onPress={() => router.push(bookingPath(b))} />
        </>
      )}
    </Screen>
  );
}

/** The m04a lines sit 6 apart, closer than the page's section gap. */
const LINE_GAP = 6;

const s = StyleSheet.create({
  head: { flexDirection: 'row', alignItems: 'flex-start', gap: ART_GAP },
  headText: { flex: 1, gap: space.xs },
  lines: { gap: LINE_GAP },
});
