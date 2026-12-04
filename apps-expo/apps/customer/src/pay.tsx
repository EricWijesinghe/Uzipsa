import MaterialIcons from '@expo/vector-icons/MaterialIcons';
import { useQueryClient } from '@tanstack/react-query';
import { useRouter } from 'expo-router';
import { useState, type ReactNode } from 'react';
import { Platform, StyleSheet, View } from 'react-native';

import {
  applyCoupon,
  confirmCovered,
  getBooking,
  isApiError,
  listCoupons,
  paymentMethods,
  queryKeys,
  startBalanceCheckout,
  startCheckout,
  tossPayUrl,
  useApi,
  type Api,
  type Booking,
  type CheckoutIntent,
} from '@uzipsa/api';
import { couponDiscount, couponsFor, seoulDate, type Coupon } from '@uzipsa/domain';
import { i18next, useT, type MessageKey } from '@uzipsa/i18n';
import { BottomSheet, ConfirmDialog, Hairline, Icon, InfoRow, ListRow, Txt, light, space, useToast } from '@uzipsa/ui';

import { methodLabel, monthDay } from './flow';
import { PAY_APP_SCHEME } from './paylinks';
import { savePending } from './pending';

/**
 * Hosted page address per checkout, for the WebView screen. Kept here rather than in route params, which the router
 * decodes and would break a query value holding `&` or `=`.
 */
export const payPageUrls = new Map<string, string>();

/** Base path of the customer web build (app.config.ts `experiments.baseUrl`; update-path §7.1 serves it at /app/). */
export const WEB_BASE = '/app';

/** Where the hosted page sends a web customer back (done.html only follows `/app/` paths). */
export const WEB_PAY_RETURN = `${WEB_BASE}/pay-return`;

/**
 * Saves the checkout and leaves for its Toss page; a dev gateway (DEV_MODE server, no Toss key) has no page, so the
 * confirm screen pays the checkout id. `booking` is empty for a new booking paid at booking time.
 */
export async function openPayPage(
  api: Api,
  router: ReturnType<typeof useRouter>,
  intent: CheckoutIntent,
  booking: string,
) {
  const pending = { checkout: intent.id, payment: intent.id, booking, subject: api.session.snapshot().subject ?? '' };
  if (!intent.channel_key) {
    await savePending(pending);
    router.push({ pathname: '/pay/confirm', params: { checkout: intent.id, payment: intent.id, booking } });
    return;
  }
  if (Platform.OS === 'web') {
    // The tab leaves the app; pay-return and the next start only confirm the checkout saved here.
    await savePending(pending);
    window.location.assign(tossPayUrl(api, intent, { back: WEB_PAY_RETURN }));
    return;
  }
  payPageUrls.set(intent.id, tossPayUrl(api, intent, { app: PAY_APP_SCHEME }));
  router.push({ pathname: '/pay/[checkoutId]', params: { checkoutId: intent.id, booking } });
}

/** Answers after which the card on screen is out of date: the chat and booking are loaded again. */
const STALE_CODES = ['price_changed', 'quote_not_payable', 'payment_request_expired'];

type Priced = Booking & { final_price: number; deposit: number };
type Step =
  | { kind: 'coupon'; booking: Booking; quoteId: string; coupons: Coupon[] }
  | { kind: 'confirm'; booking: Priced; quoteId: string }
  | { kind: 'method'; booking: Priced; quoteId: string; methods: string[] }
  | { kind: 'balanceMethod'; bookingId: string; methods: string[] };

/** The server names its built-in coupons `welcome_any` / `welcome_studio`; the console's coupons are free text. */
const BUILT_IN_COUPONS: Record<string, MessageKey> = {
  welcome_any: 'coupon_welcome_any',
  welcome_studio: 'coupon_welcome_studio',
};
export const couponName = (name: string) => {
  const key = BUILT_IN_COUPONS[name];
  return key ? i18next.t(key) : name;
};

/** Amounts as sent when no coupon is involved: the full price is due. */
function priced(b: Booking): Priced | null {
  if (b.final_price == null) return null;
  return { ...b, final_price: b.final_price, deposit: b.deposit ?? b.final_price };
}

/**
 * The payment of a payment request card (c16-c18): coupon sheet (skipped without usable coupons), the amount check
 * (확정 금액 / 쿠폰 할인 / 결제 금액), the Toss method when there is more than one, then the hosted Toss page. The
 * coupon is put on the booking before the amount check, so the amount shown is the amount charged.
 */
export function usePay(): {
  start: (bookingId: string, quoteId: string) => Promise<void>;
  /** The 잔금 the server asked for after the work (deposit_mode percent): method, then the hosted Toss page. */
  startBalance: (bookingId: string) => Promise<void>;
  busy: boolean;
  ui: ReactNode;
} {
  const { t, won, error, lang } = useT();
  const api = useApi();
  const router = useRouter();
  const toast = useToast();
  const queryClient = useQueryClient();
  const [step, setStep] = useState<Step | null>(null);
  const [busy, setBusy] = useState(false);

  const run = async (action: () => Promise<void>) => {
    setBusy(true);
    try {
      await action();
    } catch (e) {
      setStep(null);
      if (STALE_CODES.some((code) => isApiError(e, code))) {
        void queryClient.invalidateQueries({ queryKey: queryKeys.chat });
        void queryClient.invalidateQueries({ queryKey: queryKeys.bookings });
      }
      toast(error(e));
    } finally {
      setBusy(false);
    }
  };

  const confirmAmount = (b: Booking, quoteId: string) => {
    const p = priced(b);
    if (!p) throw Object.assign(new Error('quote_not_sent'), { code: 'quote_not_sent' });
    setStep({ kind: 'confirm', booking: p, quoteId });
  };

  const start = (bookingId: string, quoteId: string) =>
    run(async () => {
      const [booking, coupons] = await Promise.all([
        getBooking(api, bookingId),
        queryClient.fetchQuery({ queryKey: queryKeys.coupons, queryFn: () => listCoupons(api), staleTime: 0 }),
      ]);
      const options = couponsFor(coupons, { serviceCode: booking.service_code, bookingId });
      if (options.length === 0) confirmAmount(booking, quoteId);
      else setStep({ kind: 'coupon', booking, quoteId, coupons: options });
    });

  const pickCoupon = (b: Booking, quoteId: string, couponId: string | null) =>
    run(async () => {
      const result = await applyCoupon(api, b.id, couponId);
      void queryClient.invalidateQueries({ queryKey: queryKeys.coupons });
      confirmAmount(result, quoteId);
    });

  const checkout = (b: Priced, quoteId: string, method: string) =>
    run(async () => {
      const intent = await startCheckout(api, {
        booking_id: b.id,
        method,
        expected_deposit: b.deposit,
        expected_final_price: b.final_price,
        expected_quote_message_id: quoteId,
      });
      setStep(null);
      await openPayPage(api, router, intent, b.id);
    });

  /** The Toss checkout methods this device can open. */
  const checkoutMethods = async () => {
    const methods = (await paymentMethods(api))
      .filter((m) => m.flow === 'checkout' && m.gateway === 'tosspayments')
      // Apple Pay opens only on Apple devices.
      .filter((m) => m.code !== 'applepay' || Platform.OS === 'ios')
      .map((m) => m.code);
    if (methods.length === 0) throw Object.assign(new Error('disabled'), { code: 'payment_method_disabled' });
    return methods;
  };

  const balanceCheckout = (bookingId: string, method: string) =>
    run(async () => {
      const intent = await startBalanceCheckout(api, bookingId, method);
      setStep(null);
      await openPayPage(api, router, intent, bookingId);
    });

  const startBalance = (bookingId: string) =>
    run(async () => {
      const methods = await checkoutMethods();
      const only = methods.length === 1 ? methods[0] : undefined;
      if (only) await balanceCheckout(bookingId, only);
      else setStep({ kind: 'balanceMethod', bookingId, methods });
    });

  const pay = (b: Priced, quoteId: string) =>
    run(async () => {
      if (b.deposit === 0) {
        // A coupon covering the whole price: nothing is charged, but the booking is confirmed only by this call.
        await confirmCovered(api, b.id, { expected_final_price: b.final_price, expected_quote_message_id: quoteId });
        setStep(null);
        await Promise.all([
          queryClient.invalidateQueries({ queryKey: queryKeys.bookings }),
          queryClient.invalidateQueries({ queryKey: queryKeys.booking(b.id) }),
          queryClient.invalidateQueries({ queryKey: queryKeys.chat }),
        ]);
        toast(t('apPgDoneTitle'));
        return;
      }
      const methods = await checkoutMethods();
      const only = methods.length === 1 ? methods[0] : undefined;
      if (only) await checkout(b, quoteId, only);
      else setStep({ kind: 'method', booking: b, quoteId, methods });
    });

  const close = () => setStep(null);
  const ui = (
    <>
      <BottomSheet visible={step?.kind === 'coupon'} title={t('coupon')} onClose={close} closeLabel={t('close')}>
        {step?.kind === 'coupon' ? (
          <View style={[s.list, s.bleed]}>
            <Txt variant="small" color={light.inkMuted} style={s.order}>
              {t('couponOrder')}
            </Txt>
            {step.coupons.map((c) => {
              const on = step.booking.coupon_id === c.id;
              return (
                <ListRow
                  key={c.id}
                  leading={<Icon id="ui_coupon" size={28} />}
                  title={`−${won(couponDiscount(c.amount, step.booking.final_price ?? 0))}`}
                  subtitle={`${couponName(c.name)} · ${t('couponUntil', { date: monthDay(seoulDate(new Date(c.expires_at)), lang) })}`}
                  trailing={on ? <MaterialIcons name="check" size={22} color={light.brand} /> : undefined}
                  selected={on}
                  onPress={() => void pickCoupon(step.booking, step.quoteId, c.id)}
                />
              );
            })}
            <Hairline />
            <ListRow
              leading={<MaterialIcons name="block" size={24} color={light.inkMuted} style={s.none} />}
              title={t('couponNone')}
              selected={!step.booking.coupon_id}
              onPress={() => void pickCoupon(step.booking, step.quoteId, null)}
            />
          </View>
        ) : null}
      </BottomSheet>
      <ConfirmDialog
        visible={step?.kind === 'confirm'}
        title={t('payConfirmTitle')}
        confirmLabel={t(
          step?.kind === 'confirm' && laterBalance(step.booking) > 0 ? 'splitPayDeposit' : 'quotePayFull',
        )}
        cancelLabel={t('cancel')}
        busy={busy}
        onCancel={close}
        onConfirm={() => step?.kind === 'confirm' && void pay(step.booking, step.quoteId)}
      >
        {step?.kind === 'confirm' ? (
          <View style={s.list}>
            <InfoRow label={t('payQuoteAmount')} value={won(step.booking.final_price)} />
            <InfoRow label={t('payCouponDiscount')} value={`−${won(step.booking.discount ?? 0)}`} />
            {laterBalance(step.booking) > 0 ? (
              <InfoRow label={t('splitBalanceLater')} value={won(laterBalance(step.booking))} />
            ) : null}
            <Hairline />
            <InfoRow
              label={t(laterBalance(step.booking) > 0 ? 'splitDepositNow' : 'payDueAmount')}
              value={won(step.booking.deposit)}
              strong
            />
          </View>
        ) : null}
      </ConfirmDialog>
      <BottomSheet
        visible={step?.kind === 'method'}
        title={t('apPgPickMethod')}
        onClose={close}
        closeLabel={t('close')}
      >
        {step?.kind === 'method' ? (
          <View style={s.list}>
            {step.methods.map((m) => (
              <ListRow key={m} title={methodLabel(m, t)} onPress={() => void checkout(step.booking, step.quoteId, m)} />
            ))}
          </View>
        ) : null}
      </BottomSheet>
      <BottomSheet
        visible={step?.kind === 'balanceMethod'}
        title={t('apPgPickMethod')}
        onClose={close}
        closeLabel={t('close')}
      >
        {step?.kind === 'balanceMethod' ? (
          <View style={s.list}>
            {step.methods.map((m) => (
              <ListRow key={m} title={methodLabel(m, t)} onPress={() => void balanceCheckout(step.bookingId, m)} />
            ))}
          </View>
        ) : null}
      </BottomSheet>
    </>
  );
  return { start, startBalance, busy, ui };
}

/** The 잔금 left for after the work once the amount due now is paid (deposit_mode percent); 0 when paid in full. */
export const laterBalance = (b: Priced) => Math.max(0, b.final_price - (b.discount ?? 0) - b.deposit);

const s = StyleSheet.create({
  list: { gap: space.xs, paddingBottom: space.lg },
  // The rows run to the sheet's edges (c16); the sheet pads its content by the gutter.
  bleed: { marginHorizontal: -space.gutter },
  order: { paddingHorizontal: space.gutter },
  none: { width: 28, textAlign: 'center' },
});
