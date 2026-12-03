import { useQueryClient } from '@tanstack/react-query';
import { useRouter } from 'expo-router';
import { useState, type ReactNode } from 'react';
import { Modal, Platform, StyleSheet, View } from 'react-native';

import {
  bookCovered,
  bookingPrice,
  listCoupons,
  myPoints,
  paymentMethods,
  queryKeys,
  startBookingCheckout,
  useApi,
  type BookingPrice,
  type Wallet,
} from '@uzipsa/api';
import { couponDiscount, couponsFor, type ConsultDraft, type Coupon } from '@uzipsa/domain';
import { useT } from '@uzipsa/i18n';
import { BottomSheet, Field, InfoRow, ListRow, PayButton, Txt, light, space, useToast } from '@uzipsa/ui';

import { setDraft } from './draft';
import { couponName, openPayPage } from './pay';
import { checkIntent, maxPoints, payNowAmounts, pointsFromInput } from './paynow';
import { Screen } from './screen';

type Step =
  | { kind: 'coupon'; base: BookingPrice; coupons: Coupon[]; wallet: Wallet | null }
  | { kind: 'confirm'; price: BookingPrice; couponId: string | null; wallet: Wallet | null };

/**
 * Pay-now with coupons and points (switch pay_now_discounts): the coupon sheet (skipped without usable coupons), the
 * checkout screen with the server's price and a points field capped by the programme, then Toss for the final amount.
 * A coupon covering the whole price books with no payment method.
 */
export function usePayNowDiscounts(body: ConsultDraft | null): {
  start: () => Promise<void>;
  busy: boolean;
  ui: ReactNode;
} {
  const { t, won, error } = useT();
  const api = useApi();
  const router = useRouter();
  const toast = useToast();
  const queryClient = useQueryClient();
  const [step, setStep] = useState<Step | null>(null);
  const [points, setPoints] = useState(0);
  const [busy, setBusy] = useState(false);

  const run = async (action: () => Promise<void>) => {
    setBusy(true);
    try {
      await action();
    } catch (e) {
      setStep(null);
      toast(error(e));
    } finally {
      setBusy(false);
    }
  };

  const confirm = async (draft: ConsultDraft, couponId: string | null, wallet: Wallet | null) => {
    const price = await bookingPrice(api, draft, couponId);
    setPoints(0);
    setStep({ kind: 'confirm', price, couponId, wallet });
  };

  const start = () =>
    run(async () => {
      if (!body) return;
      const [base, coupons, wallet] = await Promise.all([
        bookingPrice(api, body, null),
        queryClient.fetchQuery({ queryKey: queryKeys.coupons, queryFn: () => listCoupons(api), staleTime: 0 }),
        // Paying without points still works: the field is simply not offered.
        myPoints(api).catch(() => null),
      ]);
      const options = couponsFor(coupons, { serviceCode: body.service_code, bookingId: '' });
      if (options.length === 0) await confirm(body, null, wallet);
      else setStep({ kind: 'coupon', base, coupons: options, wallet });
    });

  const pickCoupon = (couponId: string | null, wallet: Wallet | null) =>
    run(async () => {
      if (body) await confirm(body, couponId, wallet);
    });

  const pay = (s: Extract<Step, { kind: 'confirm' }>) =>
    run(async () => {
      if (!body) return;
      const total = s.price.total;
      if (total === 0) {
        const booking = await bookCovered(api, body, s.couponId);
        setStep(null);
        setDraft(null);
        void queryClient.invalidateQueries({ queryKey: queryKeys.bookings });
        void queryClient.invalidateQueries({ queryKey: queryKeys.coupons });
        toast(t('apPgDoneTitle'));
        if (router.canDismiss()) router.dismissAll();
        router.push({ pathname: '/booking/[id]', params: { id: booking.id } });
        return;
      }
      const used = Math.min(points, maxPoints(total, s.wallet));
      const methods = (await paymentMethods(api))
        .filter((m) => m.flow === 'checkout' && m.gateway === 'tosspayments')
        .filter((m) => m.code !== 'applepay' || Platform.OS === 'ios')
        .map((m) => m.code);
      // shortcut: card when offered, else the first method, as the pay-now button without discounts.
      const method = methods.includes('card') ? 'card' : methods[0];
      if (!method) throw Object.assign(new Error('disabled'), { code: 'payment_method_disabled' });
      const intent = await startBookingCheckout(api, method, body, {
        couponId: s.couponId,
        expectedTotal: total,
        points: used,
      });
      checkIntent(intent, total, used);
      setStep(null);
      await openPayPage(api, router, intent, '');
    });

  const close = () => {
    if (!busy) setStep(null);
  };
  const ui = (
    <>
      <BottomSheet visible={step?.kind === 'coupon'} title={t('coupon')} onClose={close} closeLabel={t('close')}>
        {step?.kind === 'coupon' ? (
          <View style={s.list}>
            {step.coupons.map((c) => (
              <ListRow
                key={c.id}
                title={`−${won(couponDiscount(c.amount, step.base.list_price - step.base.multi_discount))}`}
                subtitle={couponName(c.name)}
                onPress={() => void pickCoupon(c.id, step.wallet)}
              />
            ))}
            <ListRow title={t('couponNone')} onPress={() => void pickCoupon(null, step.wallet)} />
          </View>
        ) : null}
      </BottomSheet>
      <Modal visible={step?.kind === 'confirm'} animationType="slide" onRequestClose={close}>
        {step?.kind === 'confirm' ? (
          <ConfirmScreen
            step={step}
            points={points}
            setPoints={setPoints}
            busy={busy}
            onPay={() => void pay(step)}
            onBack={close}
          />
        ) : null}
      </Modal>
    </>
  );
  return { start, busy, ui };
}

function ConfirmScreen({
  step,
  points,
  setPoints,
  busy,
  onPay,
  onBack,
}: {
  step: Extract<Step, { kind: 'confirm' }>;
  points: number;
  setPoints: (n: number) => void;
  busy: boolean;
  onPay: () => void;
  onBack: () => void;
}) {
  const { t, won } = useT();
  const max = maxPoints(step.price.total, step.wallet);
  const a = payNowAmounts(step.price, Math.min(points, max));
  return (
    <Screen
      title={t('payConfirmTitle')}
      onBack={onBack}
      footer={
        <PayButton
          label={a.due > 0 ? t('payAmount', { amount: won(a.due) }) : t('quotePayFull')}
          note={t('payNoExtraCharge')}
          busy={busy}
          onPress={onPay}
        />
      }
    >
      <View style={s.list}>
        <InfoRow label={t('payQuoteAmount')} value={won(a.before)} />
        {a.coupon > 0 ? (
          <InfoRow label={t(step.couponId ? 'payCouponDiscount' : 'pnWelcomeDiscount')} value={`−${won(a.coupon)}`} />
        ) : null}
        {max > 0 ? (
          <View style={s.points}>
            <Txt variant="body" weight="700">
              {t('checkoutPointsUse')}
            </Txt>
            <Field
              accessibilityLabel={t('checkoutPointsUse')}
              keyboardType="number-pad"
              value={points > 0 ? String(a.points) : ''}
              placeholder="0"
              onChangeText={(v) => setPoints(pointsFromInput(v, max))}
            />
            <Txt variant="small" color={light.inkMuted}>
              {t('checkoutPointsAvail', { count: step.wallet?.balance ?? 0, max })}
            </Txt>
            <ListRow
              title={t('dfPointsFirst')}
              selected={a.points === max}
              onPress={() => setPoints(a.points === max ? 0 : max)}
            />
          </View>
        ) : null}
        {a.points > 0 ? <InfoRow label={t('dfPoints')} value={`−${won(a.points)}`} /> : null}
        <InfoRow label={t('payDueAmount')} value={won(a.due)} strong />
      </View>
    </Screen>
  );
}

const s = StyleSheet.create({
  list: { gap: space.xs, paddingBottom: space.lg },
  points: { gap: space.xs, paddingVertical: space.sm },
});
