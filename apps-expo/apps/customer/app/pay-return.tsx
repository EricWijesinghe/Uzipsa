import { Redirect, useLocalSearchParams } from 'expo-router';
import { useEffect, useState } from 'react';

import { useApi } from '@uzipsa/api';
import { useT } from '@uzipsa/i18n';
import { useToast } from '@uzipsa/ui';

import { outcomeFromRedirect } from '../src/paylinks';
import { clearPending, loadPending } from '../src/pending';

/**
 * Web build only: the hosted Toss page sends the tab back here (`done.html` adds `paymentId` and, on failure or
 * cancel, `code`). The payment id is the checkout id, as in the WebView. Only the checkout saved before the tab left
 * for Toss is acted on: a cancel or failure drops it, an approval goes to the confirmation.
 */
export default function PayReturn() {
  const { paymentId = '', code } = useLocalSearchParams<{ paymentId?: string; code?: string }>();
  const { error } = useT();
  const api = useApi();
  const toast = useToast();
  const [ours, setOurs] = useState<boolean | null>(null);
  const query = new URLSearchParams(code ? { code } : {}).toString();
  const outcome = paymentId ? outcomeFromRedirect(`https://x/pay/done.html?${query}`, paymentId) : null;
  const failed = outcome?.kind === 'failed' ? error({ code: outcome.code }) : null;

  useEffect(() => {
    let live = true;
    void loadPending(api.session.snapshot().subject).then(async (entry) => {
      const match = !!paymentId && entry?.checkout === paymentId;
      if (match && outcome?.kind !== 'approved') await clearPending();
      if (live) setOurs(match);
    });
    return () => {
      live = false;
    };
    // One look per return address.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [paymentId, code]);
  useEffect(() => {
    if (failed && ours) toast(failed);
  }, [failed, ours, toast]);

  if (ours === null) return null;
  if (ours && outcome?.kind === 'approved') {
    return (
      <Redirect href={{ pathname: '/pay/confirm', params: { checkout: paymentId, payment: outcome.paymentId } }} />
    );
  }
  return <Redirect href="/" />;
}
