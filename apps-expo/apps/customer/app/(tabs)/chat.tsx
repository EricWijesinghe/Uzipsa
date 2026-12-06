import { useQuery } from '@tanstack/react-query';
import { useRouter } from '../../src/router';
import { RefreshControl, ScrollView, StyleSheet, View } from 'react-native';

import { getBrand, useApi } from '@uzipsa/api';
import { timeLabel } from '@uzipsa/domain';
import { textFor, useT } from '@uzipsa/i18n';
import { EmptyState, Icon, ListRow, PrimaryButton, SecondaryButton, Txt, light, radii, space } from '@uzipsa/ui';

import { pick, useContent, useThreads } from '../../src/api';
import { useOpenChat } from '../../src/chat';
import { threadPreview, threadTime, threadTitle } from '../../src/flow';
import { SignInGate } from '../../src/gate';
import { Loading } from '../../src/screen';
import { requireSignIn } from '../../src/sign-in';
import { TAB_BAR_SPACE } from '@uzipsa/ui/src/glass';

export default function Chat() {
  const { t } = useT();
  return (
    <SignInGate title={t('tabChat')} guest={<GuestFaq />}>
      <Threads />
    </SignInGate>
  );
}

/**
 * 상담 for a member (c14): one thread per request plus topic chats, unread counts, support hours. 새 상담 opens an empty
 * general chat (c14b), the one already waiting when there is one; a chat without messages is listed only once it has
 * its first message.
 */
function Threads() {
  const { t, lang, service, system } = useT();
  const api = useApi();
  const router = useRouter();
  const openChat = useOpenChat();
  const threads = useThreads();
  const brand = useQuery({ queryKey: ['brand'], queryFn: () => getBrand(api) });
  const hours =
    textFor(typeof brand.data?.support_hours === 'string' ? brand.data.support_hours : '', lang) || t('chatHours');
  const listed = (threads.data ?? []).filter((th) => th.booking_id || th.last_message);
  const waiting = (threads.data ?? []).find((th) => !th.booking_id && !th.last_message && th.topic === 'other');

  return (
    <View style={s.fill}>
      <View style={s.hours}>
        <Icon id="chat_hours" size={24} />
        <Txt variant="small" color={light.inkSoft}>{`${t('chatHoursTitle')} ${hours}`}</Txt>
      </View>
      <ScrollView
        refreshControl={<RefreshControl refreshing={threads.isRefetching} onRefresh={() => void threads.refetch()} />}
      >
        {threads.data === undefined ? (
          <Loading error={threads.error} onRetry={() => void threads.refetch()} />
        ) : listed.length === 0 ? (
          <EmptyState message={t('chatEmpty')} />
        ) : null}
        {listed.map((th) => (
          <ListRow
            key={th.id}
            leading={<Icon id={th.topic === 'other' ? 'chat_new' : `svc_${th.topic}`} size={36} />}
            title={threadTitle(th.topic, t, service)}
            subtitle={threadPreview(th.last_message, t, system)}
            trailing={
              <View style={s.meta}>
                <Txt variant="small" color={light.inkMuted} numberOfLines={1}>
                  {threadTime(th.last_message_at, t, (at) => timeLabel(at, lang), undefined, lang)}
                </Txt>
                {(th.unread_member ?? 0) > 0 ? (
                  <View style={s.badge}>
                    <Txt variant="label" color={light.surface}>
                      {String(th.unread_member)}
                    </Txt>
                  </View>
                ) : null}
              </View>
            }
            onPress={() => router.push(`/chat/${th.id}`)}
          />
        ))}
      </ScrollView>
      <View style={s.footer}>
        <SecondaryButton label={t('chatNew')} onPress={() => void openChat('other', null, waiting?.id)} />
      </View>
    </View>
  );
}

/** 상담 for a guest: FAQ preview and sign-in. */
function GuestFaq() {
  const { t, lang } = useT();
  const api = useApi();
  const router = useRouter();
  const faq = useContent('faq');
  return (
    <ScrollView contentContainerStyle={[s.guest, { paddingBottom: TAB_BAR_SPACE }]}>
      <Txt variant="title">{t('guestFaqTitle')}</Txt>
      {(faq.data ?? []).slice(0, 5).map((f) => (
        <View key={f.id} style={s.faq}>
          <Txt weight="700">{pick(f.title, lang)}</Txt>
          <Txt variant="small" color={light.inkSoft}>
            {pick(f.body?.text, lang)}
          </Txt>
        </View>
      ))}
      <PrimaryButton label={t('guestChatCta')} onPress={() => void requireSignIn(router, api.session, 'chat')} />
    </ScrollView>
  );
}

const s = StyleSheet.create({
  fill: { flex: 1 },
  hours: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: space.sm,
    marginHorizontal: space.gutter,
    marginBottom: space.sm,
    padding: space.md,
    borderRadius: radii.chip,
    backgroundColor: light.surfaceHigh,
  },
  meta: { alignItems: 'flex-end', gap: space.xs },
  badge: {
    minWidth: 22,
    paddingHorizontal: 6,
    borderRadius: radii.pill,
    backgroundColor: light.badge,
    alignItems: 'center',
  },
  // The floating tab bar covers the bottom: the button sits above it.
  footer: { padding: space.gutter, paddingBottom: TAB_BAR_SPACE },
  guest: { paddingHorizontal: space.gutter, paddingBottom: space.gutter, gap: space.md },
  faq: {
    gap: space.xs,
    paddingVertical: space.sm,
    borderBottomWidth: StyleSheet.hairlineWidth,
    borderBottomColor: light.line,
  },
});
