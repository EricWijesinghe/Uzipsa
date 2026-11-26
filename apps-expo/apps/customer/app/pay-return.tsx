import { Redirect, useLocalSearchParams } from 'expo-router';
import { useEffect } from 'react';

import { useT } from '@uzipsa/i18n';
import { useToast } from '@uzipsa/ui';

import { outcomeFromRedirect } from '../src/paylinks';

/**
 * Web build only: the hosted Toss page sends the tab back here (`done.html` adds `paymentId` and, on failure or
 * cancel, `code`). The payment id is the checkout id, as in the WebView.
 */
export default function PayReturn() {
  const { paymentId = '', code } = useLocalSearchParams<{ paymentId?: string; code?: string }>();
  const { error } = useT();
  const toast = useToast();
  const query = new URLSearchParams(code ? { code } : {}).toString();
  const outcome = paymentId ? outcomeFromRedirect(`https://x/pay/done.html?${query}`, paymentId) : null;
  const failed = outcome?.kind === 'failed' ? error({ code: outcome.code }) : null;
  useEffect(() => {
    if (failed) toast(failed);
  }, [failed, toast]);
  if (outcome?.kind === 'approved') {
    return (
      <Redirect href={{ pathname: '/pay/confirm', params: { checkout: paymentId, payment: outcome.paymentId } }} />
    );
  }
  return <Redirect href="/" />;
}
