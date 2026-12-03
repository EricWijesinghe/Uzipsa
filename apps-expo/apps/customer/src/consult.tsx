import { useQueryClient } from '@tanstack/react-query';
import { useRouter } from 'expo-router';
import { useState } from 'react';

import {
  getFeatures,
  getMe,
  paymentMethods,
  queryKeys,
  requestConsultation,
  startBookingCheckout,
  useApi,
  type CheckoutIntent,
} from '@uzipsa/api';
import { useT } from '@uzipsa/i18n';
import { ConfirmDialog, PrimaryButton, useToast } from '@uzipsa/ui';

import { consultDraft, setDraft, useDraft } from './draft';
import { useConsultFirst } from './gates';
import { openPayPage } from './pay';
import { usePayNowDiscounts } from './paynow-flow';

/**
 * The last step's button. With the owner's consult_first switch off (the Uzipsa default) it shows the final price and
 * pays it at once; on, it asks for a consultation.
 */
export function ConsultButton({ label }: { label?: string }) {
  return useConsultFirst() ? <AskButton label={label} /> : <PayNowButton label={label} />;
}

/**
 * Pay-now: the server prices the booking (a checkout), the dialog shows that final amount, and 결제하기 opens the Toss
 * page. Nothing is added after payment. A nameless account gives its name first. With the owner's pay_now_discounts
 * switch on, the coupon sheet and points come first (usePayNowDiscounts).
 */
function PayNowButton({ label }: { label?: string }) {
  const { t, won, error } = useT();
  const api = useApi();
  const router = useRouter();
  const toast = useToast();
  const queryClient = useQueryClient();
  const body = consultDraft(useDraft());
  const [intent, setIntent] = useState<CheckoutIntent | null>(null);
  const [busy, setBusy] = useState(false);
  const discounts = usePayNowDiscounts(body);

  const run = async (step: () => Promise<void>) => {
    setBusy(true);
    try {
      await step();
    } catch (e) {
      toast(error(e));
    } finally {
      setBusy(false);
    }
  };
  const price = () =>
    run(async () => {
      if (!body) return;
      const me = await queryClient.fetchQuery({ queryKey: queryKeys.me, queryFn: () => getMe(api) });
      if (!me.name?.trim()) {
        router.push({ pathname: '/sign-in', params: { step: 'profile' } });
        return;
      }
      const features = await queryClient.fetchQuery({ queryKey: ['features'], queryFn: () => getFeatures(api) });
      if (features.pay_now_discounts === true) {
        await discounts.start();
        return;
      }
      const methods = (await paymentMethods(api))
        .filter((m) => m.flow === 'checkout' && m.gateway === 'tosspayments')
        .map((m) => m.code);
      // shortcut: card when offered, else the first method; add pay.tsx's method sheet if several must be chosen here.
      const method = methods.includes('card') ? 'card' : methods[0];
      if (!method) throw Object.assign(new Error('disabled'), { code: 'payment_method_disabled' });
      setIntent(await startBookingCheckout(api, method, body));
    });
  const pay = (i: CheckoutIntent) =>
    run(async () => {
      setIntent(null);
      await openPayPage(api, router, i, '');
    });

  return (
    <>
      <PrimaryButton
        label={label ?? t('next')}
        onPress={() => void price()}
        disabled={!body}
        busy={busy || discounts.busy}
      />
      {discounts.ui}
      <ConfirmDialog
        visible={intent !== null}
        title={intent ? t('payAmount', { amount: won(intent.amount) }) : ''}
        body={t('payNoExtraCharge')}
        confirmLabel={t('payDeposit')}
        cancelLabel={t('cancel')}
        onConfirm={() => intent && void pay(intent)}
        onCancel={() => setIntent(null)}
        busy={busy}
      />
    </>
  );
}

/**
 * Consult-first: asks once, then sends the request without payment (`consult: true`) and opens the done screen (c12)
 * in place of the flow. A nameless account gives its name first.
 */
function AskButton({ label }: { label?: string }) {
  const { t, error } = useT();
  const api = useApi();
  const router = useRouter();
  const toast = useToast();
  const queryClient = useQueryClient();
  const draft = useDraft();
  const body = consultDraft(draft);
  const [asking, setAsking] = useState(false);
  const [busy, setBusy] = useState(false);

  const send = async () => {
    if (!body) return;
    setBusy(true);
    try {
      const me = await queryClient.fetchQuery({ queryKey: queryKeys.me, queryFn: () => getMe(api) });
      if (!me.name?.trim()) {
        setAsking(false);
        router.push({ pathname: '/sign-in', params: { step: 'profile' } });
        return;
      }
      const booking = await requestConsultation(api, body);
      queryClient.setQueryData(queryKeys.booking(booking.id), booking);
      void queryClient.invalidateQueries({ queryKey: queryKeys.bookings });
      void queryClient.invalidateQueries({ queryKey: queryKeys.chat });
      setAsking(false);
      setDraft(null);
      if (router.canDismiss()) router.dismissAll();
      router.push({ pathname: '/book/done', params: { id: booking.id } });
    } catch (e) {
      setAsking(false);
      toast(error(e));
    } finally {
      setBusy(false);
    }
  };

  return (
    <>
      <PrimaryButton label={label ?? t('next')} onPress={() => setAsking(true)} disabled={!body} />
      <ConfirmDialog
        visible={asking}
        title={t('consultAskTitle')}
        body={t('consultAskBody')}
        confirmLabel={t('consultAskButton')}
        cancelLabel={t('cancel')}
        onConfirm={() => void send()}
        onCancel={() => setAsking(false)}
        busy={busy}
      />
    </>
  );
}
