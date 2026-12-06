import { useQueryClient } from '@tanstack/react-query';
import { Redirect, useLocalSearchParams } from 'expo-router';
import { useRouter } from '../../src/router';
import { useEffect, useState } from 'react';
import { ActivityIndicator, StyleSheet, View } from 'react-native';

import { confirmWithRetry, isApiError, queryKeys, useApi, type CheckoutResult, type VirtualAccount } from '@uzipsa/api';
import { useT } from '@uzipsa/i18n';
import { Icon, InfoRow, PrimaryButton, SecondaryButton, Txt, light, radii, space } from '@uzipsa/ui';

import { clearPending, loadPending, savePending, type PendingPay } from '../../src/pending';
import { Screen } from '../../src/screen';

/** Further checks while the screen stays open, after the first three retries (Flutter PaymentConfirmingScreen). */
export const POLL_MS = [5_000, 10_000, 20_000, 30_000];

/** Checkout and payment ids as the server issues them. */
const ID = /^[A-Za-z0-9_-]{1,64}$/;

/**
 * Server answers that settle the checkout for good, the only ones that drop the saved payment. A lost session, a rate
 * limit, a timeout or an unreadable answer keep it, so the next start asks again.
 */
const FINAL_CODES = new Set([
  'payment_failed',
  'payment_not_found',
  'payment_not_for_checkout',
  'amount_mismatch',
  'checkout_expired',
  'checkout_closed',
  'not_found',
]);

type State =
  | { kind: 'checking' }
  | { kind: 'ignored' }
  | { kind: 'paid'; booking: string }
  | { kind: 'awaiting'; booking: string; account: VirtualAccount | null }
  | { kind: 'pending' }
  | { kind: 'failed'; message: string };

/**
 * After the Toss page: asks the server to confirm (1, 2, 4 s retries). Runs only for the checkout the app saved before
 * it left for Toss (src/pending.ts); any other link goes home untouched. A missing answer leaves the payment pending,
 * kept on the device so the app asks again on the next start; 결제하기 is not offered again meanwhile.
 */
export default function PayConfirm() {
  const params = useLocalSearchParams<{ checkout?: string; payment?: string; booking?: string }>();
  const { t, won, error } = useT();
  const api = useApi();
  const router = useRouter();
  const queryClient = useQueryClient();
  const [state, setState] = useState<State>({ kind: 'checking' });

  useEffect(() => {
    let live = true;
    let timer: ReturnType<typeof setTimeout> | null = null;
    const settle = async (r: CheckoutResult) => {
      await clearPending();
      void queryClient.invalidateQueries({ queryKey: queryKeys.bookings });
      void queryClient.invalidateQueries({ queryKey: queryKeys.booking(r.booking_id) });
      void queryClient.invalidateQueries({ queryKey: queryKeys.chat });
      if (!live) return;
      setState(
        r.status === 'paid'
          ? { kind: 'paid', booking: r.booking_id }
          : { kind: 'awaiting', booking: r.booking_id, account: r.virtual_account ?? null },
      );
    };
    const attempt = async (entry: PendingPay, poll: number) => {
      try {
        const r = await confirmWithRetry(api, entry.checkout, entry.payment, poll > 0 ? async () => {} : undefined);
        if (r.status !== 'pending') return settle(r);
        await savePending(entry);
        if (!live) return;
        setState({ kind: 'pending' });
        const wait = POLL_MS[poll];
        if (wait !== undefined) timer = setTimeout(() => void attempt(entry, poll + 1), wait);
      } catch (e) {
        if (isApiError(e) && FINAL_CODES.has(e.code)) await clearPending();
        if (live) setState({ kind: 'failed', message: error(e) });
      }
    };
    const start = async () => {
      const { checkout = '', payment = '' } = params;
      const entry = await loadPending(api.session.snapshot().subject);
      if (!entry || entry.checkout !== checkout || !ID.test(checkout) || !ID.test(payment)) {
        if (live) setState({ kind: 'ignored' });
        return;
      }
      await attempt({ ...entry, payment, booking: params.booking || entry.booking }, 0);
    };
    void start();
    return () => {
      live = false;
      if (timer) clearTimeout(timer);
    };
    // One run per checkout; `error` and the clients are stable for the screen's life.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [params.checkout, params.payment]);

  if (state.kind === 'ignored') return <Redirect href="/" />;
  const booking = state.kind === 'paid' || state.kind === 'awaiting' ? state.booking : params.booking;
  const footer =
    state.kind === 'checking' ? undefined : (
      <>
        {booking ? (
          <PrimaryButton label={t('viewBooking')} onPress={() => router.replace(`/booking/${booking}`)} />
        ) : null}
        <SecondaryButton label={t('goHome')} onPress={() => router.replace('/')} />
      </>
    );

  return (
    <Screen footer={footer}>
      {state.kind === 'checking' || state.kind === 'pending' ? (
        <View style={s.head}>
          <ActivityIndicator color={light.brand} size="large" />
          <Txt variant="headline">{t('payConfirmingTitle')}</Txt>
          <Txt color={light.inkSoft} style={s.center}>
            {state.kind === 'pending' ? t('payPendingKeep') : t('payConfirmingBody')}
          </Txt>
        </View>
      ) : null}
      {state.kind === 'paid' ? (
        <View style={s.head}>
          <Icon id="confirm_check" size={96} />
          <Txt variant="headline">{t('apPgDoneTitle')}</Txt>
          <Txt color={light.inkSoft}>{t('doneConfirmedTitle')}</Txt>
        </View>
      ) : null}
      {state.kind === 'awaiting' ? (
        <>
          <View style={s.head}>
            <Txt variant="headline">{t('apVaTitle')}</Txt>
            <Txt color={light.inkSoft} style={s.center}>
              {t('apVaBody')}
            </Txt>
          </View>
          {state.account ? (
            <View style={s.card}>
              <InfoRow
                label={t('apMethodVirtual')}
                value={`${state.account.bank ?? ''} ${state.account.account_number ?? ''}`}
              />
              {state.account.holder ? <InfoRow label={t('accountName')} value={state.account.holder} /> : null}
              <InfoRow label={t('apVaAmount')} value={won(state.account.amount)} strong />
              {state.account.due ? (
                <Txt variant="small" color={light.inkMuted}>
                  {t('apVaDue', { due: state.account.due })}
                </Txt>
              ) : null}
            </View>
          ) : null}
        </>
      ) : null}
      {state.kind === 'failed' ? (
        <View style={s.head}>
          <Txt variant="headline">{t('payFailedTitle')}</Txt>
          <Txt color={light.inkSoft} style={s.center} accessibilityRole="alert">
            {state.message}
          </Txt>
        </View>
      ) : null}
    </Screen>
  );
}

const s = StyleSheet.create({
  head: { alignItems: 'center', gap: space.md, paddingVertical: space.xxxl },
  center: { textAlign: 'center' },
  card: { borderWidth: 1, borderColor: light.line, borderRadius: radii.card, padding: space.lg, gap: space.sm },
});
