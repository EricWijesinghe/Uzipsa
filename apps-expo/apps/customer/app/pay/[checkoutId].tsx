import { useLocalSearchParams, usePreventRemove } from 'expo-router';
import { useRouter } from '../../src/router';
import { useRef, useState } from 'react';
import { Linking, Platform, StyleSheet } from 'react-native';
import { SafeAreaView } from 'react-native-safe-area-context';
import { WebView, type WebViewNavigation } from 'react-native-webview';

import { useApi } from '@uzipsa/api';
import { useT } from '@uzipsa/i18n';
import { ConfirmDialog, light, useToast } from '@uzipsa/ui';

import { BackHeader } from '../../src/header';
import { payPageUrls } from '../../src/pay';
import { Loading } from '../../src/screen';
import { appLinkTargets, isDoneUrl, isWebUrl, openFirst, outcomeFromRedirect } from '../../src/paylinks';
import { savePending } from '../../src/pending';

/**
 * 결제창: the server's hosted Toss page in a WebView. Card and wallet apps are handed to the OS; the last stop
 * (`/pay/done.html`) closes the page and asks the server to confirm. The app never talks to Toss itself. Leaving early
 * (back button, Android back) asks first; after a card-app hand-off the payment may already be done, so leaving then
 * keeps the checkout and lets the server say.
 */
export default function PayPage() {
  const { checkoutId, booking } = useLocalSearchParams<{ checkoutId: string; booking: string }>();
  const url = payPageUrls.get(checkoutId);
  const { t, error } = useT();
  const api = useApi();
  const router = useRouter();
  const toast = useToast();
  const done = useRef(false);
  const handedOff = useRef(false);
  // Leaving asks first while there is a page; a finished or abandoned page lets go before it navigates.
  const [guarded, setGuarded] = useState(!!url);
  const [leave, setLeave] = useState<(() => void) | null>(null);
  const letGo = usePreventRemove(guarded, ({ repeat }) => setLeave(() => repeat));
  const release = () => {
    done.current = true;
    letGo();
    setGuarded(false);
  };

  const toConfirm = async (paymentId: string) => {
    const subject = api.session.snapshot().subject ?? '';
    await savePending({ checkout: checkoutId, payment: paymentId, booking: booking ?? '', subject });
    router.replace({ pathname: '/pay/confirm', params: { checkout: checkoutId, payment: paymentId, booking } });
  };

  const confirmLeave = () => {
    const repeat = leave;
    setLeave(null);
    release();
    if (handedOff.current) void toConfirm(checkoutId);
    else repeat?.();
  };

  const finish = (doneUrl: string) => {
    if (done.current) return;
    release();
    const outcome = outcomeFromRedirect(doneUrl, checkoutId);
    if (outcome === null) return router.back();
    if (outcome.kind === 'failed') {
      toast(error({ code: outcome.code }));
      return router.back();
    }
    void toConfirm(outcome.paymentId);
  };

  const handoff = (target: string) => {
    const targets = appLinkTargets(target);
    if (targets.length === 0) return; // a blocked or unreadable link: nothing is opened
    handedOff.current = true;
    void openFirst(targets, (u) => Linking.openURL(u)).then((opened) => {
      if (!opened) toast(t('errorGeneric'));
    });
  };

  const onRequest = (req: WebViewNavigation) => {
    if (isDoneUrl(req.url, api.baseUrl)) {
      finish(req.url);
      return false;
    }
    if (!isWebUrl(req.url)) {
      handoff(req.url);
      return false;
    }
    return true;
  };

  return (
    <SafeAreaView style={s.screen}>
      <BackHeader title={t('apPgTitle')} />
      {url ? null : <Loading error={{ code: 'not_found' }} onRetry={() => router.back()} />}
      {/* The web build pays on Toss's own page (openPayPage); this screen holds the in-app page on phones only. */}
      {url && Platform.OS !== 'web' ? (
        <WebView
          source={{ uri: url ?? 'about:blank' }}
          originWhitelist={['*']}
          onShouldStartLoadWithRequest={onRequest}
          // Android drops some card-app links fired inside a card company's frame; they show up here instead.
          onError={(e) => {
            if (!isWebUrl(e.nativeEvent.url)) handoff(e.nativeEvent.url);
          }}
          javaScriptEnabled
          domStorageEnabled
          thirdPartyCookiesEnabled
          sharedCookiesEnabled
          setSupportMultipleWindows={false}
          style={s.web}
        />
      ) : null}
      <ConfirmDialog
        visible={leave !== null}
        title={t('payLeaveTitle')}
        body={t('payLeaveBody')}
        confirmLabel={t('payLeaveGo')}
        cancelLabel={t('payLeaveStay')}
        onConfirm={confirmLeave}
        onCancel={() => setLeave(null)}
      />
    </SafeAreaView>
  );
}

const s = StyleSheet.create({
  screen: { flex: 1, backgroundColor: light.surface },
  web: { flex: 1 },
});
