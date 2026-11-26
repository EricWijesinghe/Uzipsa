import MaterialIcons from '@expo/vector-icons/MaterialIcons';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { Image } from 'expo-image';
import { useLocalSearchParams, useRouter } from 'expo-router';
import { useEffect, useRef, useState, type ComponentRef } from 'react';
import { KeyboardAvoidingView, Platform, Pressable, ScrollView, StyleSheet, View } from 'react-native';
import { SafeAreaView } from 'react-native-safe-area-context';

import {
  listMessages,
  markThreadRead,
  parseQuoteBody,
  queryKeys,
  sendPhoto,
  sendText,
  uploadPhoto,
  useApi,
  type ChatMessage,
} from '@uzipsa/api';
import {
  dateLabel,
  hourLabel,
  payHoursLeft,
  quotePayable,
  quoteState,
  seoulDate,
  type QuoteState,
} from '@uzipsa/domain';
import { useT } from '@uzipsa/i18n';
import { Field, MIN_TOUCH, PayCard, TextButton, Txt, light, radii, space, useToast } from '@uzipsa/ui';

import { useBooking, useThreads } from '../../src/api';
import { bookingPath, threadTitle } from '../../src/flow';
import { BackHeader } from '../../src/header';
import { usePay } from '../../src/pay';
import { isPendingBooking } from '../../src/pending';
import { pickPhoto } from '../../src/photo';
import { Loading } from '../../src/screen';

const MAX_TEXT = 1000;
const PHOTO_SIZE = 200;

/**
 * Chat room (c15-c19, c21, c24): history oldest first, live through realtime, text and photo, system lines, and the
 * payment request card, the only place a payment starts.
 */
export default function ChatRoom() {
  const { threadId } = useLocalSearchParams<{ threadId: string }>();
  const { t, service, error } = useT();
  const api = useApi();
  const router = useRouter();
  const toast = useToast();
  const queryClient = useQueryClient();
  const thread = useThreads().data?.find((th) => th.id === threadId);
  const booking = useBooking(thread?.booking_id).data;
  const messages = useQuery({ queryKey: queryKeys.thread(threadId), queryFn: () => listMessages(api, threadId) });
  const pay = usePay();
  const [text, setText] = useState('');
  const [sending, setSending] = useState(false);
  const scroll = useRef<ComponentRef<typeof ScrollView>>(null);
  const list = messages.data ?? [];
  const count = list.length;

  useEffect(() => {
    if (count === 0) return;
    void markThreadRead(api, threadId)
      .then(() => queryClient.invalidateQueries({ queryKey: [...queryKeys.chat, 'threads'] }))
      .catch(() => undefined); // the unread badge catches up on the next list load
  }, [api, threadId, count, queryClient]);

  const send = async (action: () => Promise<unknown>) => {
    setSending(true);
    try {
      await action();
      await queryClient.invalidateQueries({ queryKey: queryKeys.thread(threadId) });
    } catch (e) {
      toast(error(e));
    } finally {
      setSending(false);
    }
  };
  const sendMessage = () =>
    send(async () => {
      await sendText(api, threadId, text.trim());
      setText('');
    });
  const sendPicture = () =>
    send(async () => {
      const file = await pickPhoto();
      if (file) await sendPhoto(api, threadId, await uploadPhoto(api, file));
    });

  const state = quoteState(list);
  return (
    <SafeAreaView style={s.screen}>
      <BackHeader
        title={thread ? threadTitle(thread.topic, t, service) : t('chatTitle')}
        right={
          booking ? <TextButton label={t('viewBooking')} onPress={() => router.push(bookingPath(booking))} /> : null
        }
      />
      <KeyboardAvoidingView style={s.screen} behavior={Platform.OS === 'ios' ? 'padding' : undefined}>
        <ScrollView
          ref={scroll}
          contentContainerStyle={s.list}
          onContentSizeChange={() => scroll.current?.scrollToEnd({ animated: false })}
        >
          {messages.data === undefined ? (
            <Loading error={messages.error} onRetry={() => void messages.refetch()} />
          ) : count === 0 ? (
            <Txt color={light.inkMuted} style={s.center}>
              {t('chatEmpty')}
            </Txt>
          ) : null}
          {list.map((m, i) => (
            <View key={m.id} style={s.item}>
              {i === 0 || seoulDate(new Date(list[i - 1]?.created_at ?? '')) !== seoulDate(new Date(m.created_at)) ? (
                <DayDivider at={m.created_at} />
              ) : null}
              <Message m={m} state={state} onPay={(bookingId) => void pay.start(bookingId, m.id)} busy={pay.busy} />
            </View>
          ))}
        </ScrollView>
        <View style={s.composer}>
          <Pressable
            accessibilityRole="button"
            accessibilityLabel={t('chatPhoto')}
            disabled={sending}
            onPress={() => void sendPicture()}
            style={s.iconButton}
          >
            <MaterialIcons name="photo-camera" size={24} color={light.inkSoft} />
          </Pressable>
          <Field
            value={text}
            onChangeText={setText}
            placeholder={t('chatHint')}
            accessibilityLabel={t('chatHint')}
            maxLength={MAX_TEXT}
            multiline
            style={s.input}
          />
          <TextButton
            label={t('chatSend')}
            onPress={() => void sendMessage()}
            disabled={sending || text.trim() === ''}
          />
        </View>
      </KeyboardAvoidingView>
      {pay.ui}
    </SafeAreaView>
  );
}

function DayDivider({ at }: { at: string }) {
  const { lang } = useT();
  return (
    <Txt variant="small" color={light.inkMuted} style={s.center}>
      {dateLabel(seoulDate(new Date(at)), lang)}
    </Txt>
  );
}

function Message({
  m,
  state,
  onPay,
  busy,
}: {
  m: ChatMessage;
  state: QuoteState;
  onPay: (bookingId: string) => void;
  busy: boolean;
}) {
  const { t, system, service, won, lang } = useT();
  const body = (typeof m.body === 'object' && m.body !== null ? m.body : {}) as Record<string, unknown>;
  const mine = m.sender === 'customer';

  if (m.kind === 'system') {
    return (
      <Txt variant="small" color={light.inkSoft} style={[s.center, s.system]}>
        {system(String(body.code ?? ''), (body.params as Record<string, unknown> | undefined) ?? {})}
      </Txt>
    );
  }
  if (m.kind === 'quote') {
    const q = parseQuoteBody(m.body);
    if (!q) return <Txt style={s.center}>{t('sysUnknown')}</Txt>;
    const latest = state.latestQuoteId === m.id;
    const pending = isPendingBooking(q.booking_id);
    const payable = quotePayable(state, m.id) && !pending;
    const closed = !latest
      ? t('quoteSuperseded')
      : state.paid
        ? t('quotePaid')
        : state.closed
          ? t('quoteClosed')
          : pending
            ? t('payStatusPending')
            : undefined;
    return (
      <PayCard
        title={t('quoteConfirmedTitle')}
        amount={won(q.final_price)}
        visit={`${t('quoteVisit')} ${dateLabel(q.visit_date, lang)} ${hourLabel(q.start_hour, lang)}`}
        notes={[
          t('quotePayFullLine'),
          ...(q.note ? [q.note] : []),
          ...(payable ? [t('payHoursLeft', { hours: payHoursLeft(m.created_at) })] : []),
        ]}
        action={payable ? { label: t('quotePayFull'), onPress: () => onPay(q.booking_id), busy } : undefined}
        closedLabel={closed}
      />
    );
  }
  if (m.kind === 'card') {
    const code = typeof body.service_code === 'string' ? body.service_code : null;
    const date = typeof body.visit_date === 'string' ? body.visit_date : null;
    const hour = typeof body.start_hour === 'number' ? body.start_hour : null;
    const estimate = typeof body.estimate === 'number' ? body.estimate : null;
    return (
      <View style={s.card}>
        <Txt variant="label" color={light.brand}>
          {code ? t('chatRequestTitle', { service: service(code) }) : t('requestCard')}
        </Txt>
        {date && hour !== null ? (
          <Txt>{`${t('quoteWishedVisit')} ${dateLabel(date, lang)} ${hourLabel(hour, lang)}`}</Txt>
        ) : null}
        {estimate !== null ? <Txt>{`${t('estimate')} ${won(estimate)}`}</Txt> : null}
      </View>
    );
  }
  const url = typeof body.url === 'string' ? body.url : null;
  return (
    <View style={[s.bubble, mine ? s.mine : s.theirs]}>
      {!mine ? (
        <Txt variant="label" color={light.inkMuted}>
          {t('chatTeam')}
        </Txt>
      ) : null}
      {m.kind === 'photo' && url ? (
        <Image source={{ uri: url }} style={s.photo} contentFit="cover" accessibilityLabel={t('chatPhoto')} />
      ) : (
        <Txt selectable>{typeof body.text === 'string' ? body.text : ''}</Txt>
      )}
    </View>
  );
}

const s = StyleSheet.create({
  screen: { flex: 1, backgroundColor: light.surface },
  list: { padding: space.gutter, gap: space.md },
  item: { gap: space.sm },
  center: { textAlign: 'center' },
  system: { paddingHorizontal: space.xl },
  bubble: { maxWidth: '80%', padding: space.md, borderRadius: radii.input, gap: 2 },
  mine: { alignSelf: 'flex-end', backgroundColor: light.primaryTint },
  theirs: { alignSelf: 'flex-start', backgroundColor: light.surfaceHigh },
  photo: { width: PHOTO_SIZE, height: PHOTO_SIZE, borderRadius: radii.chip },
  card: { borderWidth: 1, borderColor: light.line, borderRadius: radii.card, padding: space.lg, gap: space.xs },
  composer: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: space.sm,
    padding: space.sm,
    borderTopWidth: StyleSheet.hairlineWidth,
    borderTopColor: light.line,
  },
  iconButton: { width: MIN_TOUCH, height: MIN_TOUCH, alignItems: 'center', justifyContent: 'center' },
  input: { flex: 1, maxHeight: 120 },
});
