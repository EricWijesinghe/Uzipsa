import Constants from 'expo-constants';
import { useRouter } from 'expo-router';
import { useState } from 'react';
import { ScrollView, StyleSheet, View } from 'react-native';
import { SafeAreaView } from 'react-native-safe-area-context';

import { logout, useApi, useSession } from '@uzipsa/api';
import { couponUsable } from '@uzipsa/domain';
import { LANG_NAMES, useT, type Lang } from '@uzipsa/i18n';
import { BottomSheet, Hairline, ListRow, PrimaryButton, Txt, light, space } from '@uzipsa/ui';

import { useCoupons, useMe } from '../../src/api';
import { useOpenChat } from '../../src/chat';
import { setCustomerLang } from '../../src/lang';
import { dropPushToken } from '../../src/push-token';
import { requireSignIn } from '../../src/sign-in';

const APP_VERSION = Constants.expoConfig?.version ?? '';

/**
 * 더보기: the profile line and the menu. Version 1 hides points, subscriptions, saved cards and the partner row.
 * Guests see the public rows and a sign-in button.
 */
export default function More() {
  const { t, brand, lang } = useT();
  const api = useApi();
  const router = useRouter();
  const { signedIn } = useSession();
  const me = useMe();
  const coupons = (useCoupons().data ?? []).filter((c) => couponUsable(c));
  const openChat = useOpenChat();
  const [theme, setTheme] = useState(false);
  const [langSheet, setLangSheet] = useState(false);
  const chooseLang = (next: Lang) => {
    setLangSheet(false);
    void setCustomerLang(next);
  };
  const nameMissing = me.data !== undefined && !me.data.name?.trim();
  const go = (path: string) => () => router.push(path);
  const member = (path: string) => () =>
    void requireSignIn(router, api.session, 'account').then((ok) => ok && router.push(path));

  return (
    <SafeAreaView edges={['top']} style={s.screen}>
      <Txt variant="headline" style={s.title}>
        {t('moreTitle')}
      </Txt>
      <ScrollView contentContainerStyle={s.body}>
        <View style={s.profile}>
          {signedIn ? (
            <>
              <Txt variant="title">{me.data?.name ? t('moreNameSuffix', { name: me.data.name }) : ''}</Txt>
              <Txt variant="small" color={light.inkMuted}>
                {t('moreGreeting', { brand })}
              </Txt>
            </>
          ) : (
            <PrimaryButton label={t('introStart')} onPress={() => void requireSignIn(router, api.session, 'account')} />
          )}
        </View>
        {nameMissing ? (
          <ListRow
            title={t('profileLater')}
            onPress={() => router.push({ pathname: '/sign-in', params: { step: 'profile' } })}
          />
        ) : null}
        <ListRow title={t('moreScope')} onPress={go('/scope')} />
        <ListRow
          title={t('moreCoupons')}
          trailing={signedIn ? <Txt color={light.brand}>{t('moreCouponCount', { n: coupons.length })}</Txt> : undefined}
          onPress={member('/more/coupons')}
        />
        <ListRow title={t('payHistoryTitle')} onPress={member('/more/payments')} />
        <Hairline />
        <ListRow title={t('moreAccount')} onPress={member('/more/account')} />
        <ListRow title={t('moreAddresses')} onPress={member('/more/addresses')} />
        <Hairline />
        <ListRow title={t('moreNotices')} onPress={go('/content/notice')} />
        <ListRow title={t('moreTips')} onPress={go('/content/tip')} />
        <ListRow title={t('moreFaq')} onPress={go('/content/faq')} />
        <ListRow title={t('moreContact')} onPress={() => void openChat('other')} />
        <Hairline />
        <ListRow
          title={t('moreLanguage')}
          trailing={<Txt color={light.inkMuted}>{LANG_NAMES[lang]}</Txt>}
          onPress={() => setLangSheet(true)}
        />
        <ListRow title={t('themeTitle')} onPress={() => setTheme(true)} />
        <ListRow title={t('morePrivacy')} onPress={go('/content/legal')} />
        <ListRow title={t('bizInfoTitle')} onPress={go('/more/business')} />
        <ListRow
          title={t('moreVersionInfo')}
          trailing={<Txt color={light.inkMuted}>{t('moreVersion', { v: APP_VERSION })}</Txt>}
        />
        {signedIn ? (
          <>
            <Hairline />
            <ListRow title={t('logout')} onPress={() => void dropPushToken(api).then(() => logout(api))} />
          </>
        ) : null}
      </ScrollView>
      <BottomSheet visible={theme} title={t('themeTitle')} onClose={() => setTheme(false)} closeLabel={t('close')}>
        <View style={s.sheet}>
          {/* Dark mode is not part of Version 1 (DODA left it untested): light is the only theme for now. */}
          <ListRow title={t('themeLight')} selected onPress={() => setTheme(false)} />
          <Txt variant="small" color={light.inkMuted}>
            {t('themeLightOnly')}
          </Txt>
        </View>
      </BottomSheet>
      <BottomSheet
        visible={langSheet}
        title={t('moreLanguage')}
        onClose={() => setLangSheet(false)}
        closeLabel={t('close')}
      >
        <View style={s.sheet}>
          {(['ko', 'en'] as const).map((code) => (
            <ListRow key={code} title={LANG_NAMES[code]} selected={lang === code} onPress={() => chooseLang(code)} />
          ))}
        </View>
      </BottomSheet>
    </SafeAreaView>
  );
}

const s = StyleSheet.create({
  screen: { flex: 1, backgroundColor: light.surface },
  title: { paddingHorizontal: space.gutter, paddingTop: space.lg, paddingBottom: space.md },
  body: { paddingBottom: space.huge },
  profile: { paddingHorizontal: space.gutter, paddingBottom: space.lg, gap: space.xs },
  sheet: { gap: space.sm, paddingBottom: space.lg },
});
