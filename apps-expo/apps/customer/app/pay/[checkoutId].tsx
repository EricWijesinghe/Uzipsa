import { useLocalSearchParams, useRouter } from 'expo-router';
import { useRef } from 'react';
import { Linking, StyleSheet } from 'react-native';
import { SafeAreaView } from 'react-native-safe-area-context';
import { WebView, type WebViewNavigation } from 'react-native-webview';

import { useApi } from '@uzipsa/api';
import { useT } from '@uzipsa/i18n';
import { light, useToast } from '@uzipsa/ui';

import { BackHeader } from '../../src/header';
import { payPageUrls } from '../../src/pay';
import { Loading } from '../../src/screen';
import { appLinkTargets, isDoneUrl, isWebUrl, openFirst, outcomeFromRedirect } from '../../src/paylinks';

/**
 * 결제창: the server's hosted Toss page in a WebView. Card and wallet apps are handed to the OS; the last stop
 * (`/pay/done.html`) closes the page and asks the server to confirm. The app never talks to Toss itself.
 */
export default function PayPage() {
  const { checkoutId, booking } = useLocalSearchParams<{ checkoutId: string; booking: string }>();
  const url = payPageUrls.get(checkoutId);
  const { t, error } = useT();
  const api = useApi();
  const router = useRouter();
  const toast = useToast();
  const done = useRef(false);

  const finish = (doneUrl: string) => {
    if (done.current) return;
    done.current = true;
    const outcome = outcomeFromRedirect(doneUrl, checkoutId);
    if (outcome === null) return router.back();
    if (outcome.kind === 'failed') {
      toast(error({ code: outcome.code }));
      return router.back();
    }
    router.replace({ pathname: '/pay/confirm', params: { checkout: checkoutId, payment: outcome.paymentId, booking } });
  };

  const handoff = (target: string) => {
    void openFirst(appLinkTargets(target), (u) => Linking.openURL(u)).then((opened) => {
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
    </SafeAreaView>
  );
}

const s = StyleSheet.create({
  screen: { flex: 1, backgroundColor: light.surface },
  web: { flex: 1 },
});
