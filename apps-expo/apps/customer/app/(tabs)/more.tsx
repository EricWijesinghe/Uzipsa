import Constants from 'expo-constants';
import { useRouter } from 'expo-router';
import { useState } from 'react';
import { Pressable, ScrollView, StyleSheet, View } from 'react-native';
import { SafeAreaView } from 'react-native-safe-area-context';

import { logout, useApi, useSession } from '@uzipsa/api';
import { couponUsable, formatKoreanPhone } from '@uzipsa/domain';
import { LANG_NAMES, useT, type Lang } from '@uzipsa/i18n';
import { BottomSheet, Chevron, Hairline, Icon, ListRow, SecondaryButton, Txt, light, space } from '@uzipsa/ui';

import { useCoupons, useMe } from '../../src/api';
import { setCustomerLang } from '../../src/lang';
import { dropPushToken } from '../../src/push-token';
import { requireSignIn } from '../../src/sign-in';

const APP_VERSION = Constants.expoConfig?.version ?? '';

const ICON = 28;
/** ListRow's own height, so 로그아웃 sits in the same 56 pt row. */
const ROW_HEIGHT = 56;
/** A menu row with its flat menu picture in front (m01). */
const icon = (id: string) => <Icon id={id} size={ICON} />;

/**
 * 더보기 (m01): name and phone, then the menu in three groups. Version 1 hides points, subscriptions, saved cards,
 * the partner row and the theme menu (light only). Guests see the public rows and a sign-in button.
 */
export default function More() {
  const { t, lang } = useT();
  const api = useApi();
  const router = useRouter();
  const { signedIn } = useSession();
  const me = useMe();
  const coupons = (useCoupons().data ?? []).filter((c) => couponUsable(c));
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
                {me.data?.phone ? formatKoreanPhone(me.data.phone) : ''}
              </Txt>
            </>
          ) : (
            <SecondaryButton
              label={t('introStart')}
              onPress={() => void requireSignIn(router, api.session, 'account')}
            />
          )}
        </View>
        <Hairline />
        {nameMissing ? (
          <ListRow
            title={t('profileLater')}
            onPress={() => router.push({ pathname: '/sign-in', params: { step: 'profile' } })}
          />
        ) : null}
        <ListRow
          leading={icon('ui_coupon')}
          title={t('moreCoupons')}
          trailing={
            signedIn ? (
              <View style={s.trail}>
                <Txt variant="label" color={light.brand} numberOfLines={1} style={s.trailText}>
                  {t('moreCouponCount', { n: coupons.length })}
                </Txt>
                <Chevron />
              </View>
            ) : undefined
          }
          onPress={member('/more/coupons')}
        />
        <ListRow leading={icon('pay_wallet')} title={t('payHistoryTitle')} onPress={member('/more/payments')} />
        <ListRow leading={icon('ui_pin')} title={t('moreAddresses')} onPress={member('/more/addresses')} />
        <ListRow leading={icon('ui_info')} title={t('moreAccount')} onPress={member('/more/account')} />
        <Hairline />
        <ListRow leading={icon('notice_pin')} title={t('moreNotices')} onPress={go('/content/news')} />
        <ListRow leading={icon('faq_bubble')} title={t('moreFaq')} onPress={go('/content/faq')} />
        <ListRow leading={icon('ui_check_circle')} title={t('moreScope')} onPress={go('/scope')} />
        <Hairline />
        <ListRow leading={icon('menu_terms')} title={t('moreLegal')} onPress={go('/content/legal')} />
        {/* Not drawn in m01, kept: the seller details an online shop must show (전자상거래법). */}
        <ListRow leading={icon('menu_terms')} title={t('bizInfoTitle')} onPress={go('/more/business')} />
        {/* Not drawn in m01, kept: the Korean-first app switches to English here. */}
        <ListRow
          leading={icon('menu_language')}
          title={t('moreLanguage')}
          trailing={
            <Txt variant="small" color={light.inkMuted} numberOfLines={1}>
              {LANG_NAMES[lang]}
            </Txt>
          }
          onPress={() => setLangSheet(true)}
        />
        <ListRow
          leading={icon('menu_version')}
          title={t('moreVersionInfo')}
          trailing={
            <Txt variant="small" color={light.inkMuted} numberOfLines={1}>
              {APP_VERSION}
            </Txt>
          }
        />
        {signedIn ? (
          <Pressable
            accessibilityRole="button"
            onPress={() => void dropPushToken(api).then(() => logout(api))}
            style={s.logout}
          >
            <Txt color={light.inkMuted}>{t('logout')}</Txt>
          </Pressable>
        ) : null}
      </ScrollView>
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
  sheet: { gap: space.sm, paddingBottom: space.lg },
  screen: { flex: 1, backgroundColor: light.surface },
  title: { paddingHorizontal: space.gutter, paddingTop: space.lg, paddingBottom: space.xs },
  body: { paddingBottom: space.huge },
  profile: { paddingHorizontal: space.gutter, paddingTop: space.sm, paddingBottom: space.lg, gap: space.xs },
  trail: { flexDirection: 'row', alignItems: 'center', gap: space.sm, flexShrink: 1 },
  trailText: { flexShrink: 1 },
  // The label lines up with the row titles after their 28 pt picture and 12 pt gap.
  logout: { minHeight: ROW_HEIGHT, justifyContent: 'center', paddingLeft: space.gutter + ICON + space.md },
});
