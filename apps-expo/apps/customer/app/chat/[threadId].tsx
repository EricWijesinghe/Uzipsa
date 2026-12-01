import MaterialIcons from '@expo/vector-icons/MaterialIcons';
import { useInfiniteQuery, useQueryClient } from '@tanstack/react-query';
import { Image } from 'expo-image';
import { useLocalSearchParams, useRouter } from 'expo-router';
import { useEffect, useMemo, useRef, useState, type ComponentRef } from 'react';
import { ActivityIndicator, KeyboardAvoidingView, Pressable, ScrollView, StyleSheet, View } from 'react-native';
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
  payHoursLeft,
  quotePayable,
  quoteState,
  seoulDate,
  v1Stage,
  visitLabel,
  type QuoteState,
} from '@uzipsa/domain';
import { useT } from '@uzipsa/i18n';
import { Field, MIN_TOUCH, PayButton, PayCard, TextButton, Txt, light, radii, space, useToast } from '@uzipsa/ui';

import { useBooking, useThreads } from '../../src/api';
import { bookingPath, threadTitle } from '../../src/flow';
import { BackHeader } from '../../src/header';
import { usePay } from '../../src/pay';
import { isPendingBooking } from '../../src/pending';
import { pickPhoto } from '../../src/photo';
import { Loading } from '../../src/screen';

const MAX_TEXT = 1000;
const PHOTO_SIZE = 200;
/** Messages per page (the server's default); a full page means there may be older ones. */
const PAGE = 50;
/** Distance from the top (px) at which the page above is loaded. */
const LOAD_OLDER_AT = 80;

/**
 * Chat room (c15-c19, c21, c24): history oldest first, live through realtime, text and photo, system lines, and the
 * payment request card, paid only from the pay bar fixed above the composer while the latest card is payable. Older pages load at the top; while the booking waits for
 * payment and its card is not loaded yet, pages above load until it is, so payment never depends on the window.
 */
export default function ChatRoom() {
  const { threadId } = useLocalSearchParams<{ threadId: string }>();
  const { t, service, error, won } = useT();
  const api = useApi();
  const router = useRouter();
  const toast = useToast();
  const queryClient = useQueryClient();
  const thread = useThreads().data?.find((th) => th.id === threadId);
  const booking = useBooking(thread?.booking_id).data;
  // Page 0 is the newest; each next page is the one above it (`before` its oldest message).
  const messages = useInfiniteQuery({
    queryKey: queryKeys.thread(threadId),
    queryFn: ({ pageParam }) => listMessages(api, threadId, pageParam, PAGE),
    initialPageParam: undefined as string | undefined,
    getNextPageParam: (older) => (older.length >= PAGE ? older[0]?.created_at : undefined),
  });
  const pay = usePay();
  const [text, setText] = useState('');
  const [sending, setSending] = useState(false);
  const scroll = useRef<ComponentRef<typeof ScrollView>>(null);
  const scrolledTo = useRef<string | null>(null);
  const list = useMemo(() => [...(messages.data?.pages ?? [])].reverse().flat(), [messages.data]);
  const count = list.length;
  const lastId = list.at(-1)?.id ?? null;
  const { hasNextPage, isFetchingNextPage, fetchNextPage } = messages;
  const loadOlder = () => {
    if (hasNextPage && !isFetchingNextPage) void fetchNextPage();
  };
  const cardMissing = !!booking && v1Stage(booking) === 'requested' && !list.some((m) => m.kind === 'quote');

  useEffect(() => {
    if (cardMissing && hasNextPage && !isFetchingNextPage) void fetchNextPage();
  }, [cardMissing, hasNextPage, isFetchingNextPage, fetchNextPage]);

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
  const latest = list.find((m) => m.id === state.latestQuoteId);
  const due = latest && quotePayable(state, latest.id) ? parseQuoteBody(latest.body) : null;
  const payable = due && !isPendingBooking(due.booking_id) ? due : null;
  return (
    <SafeAreaView style={s.screen}>
      <BackHeader
        title={thread ? threadTitle(thread.topic, t, service) : t('chatTitle')}
        right={
          booking ? <TextButton label={t('viewBooking')} onPress={() => router.push(bookingPath(booking))} /> : null
        }
      />
      <KeyboardAvoidingView style={s.screen} behavior="padding">
        <ScrollView
          ref={scroll}
          contentContainerStyle={s.list}
          // Older pages added at the top keep the message in view where they are; only a new last message scrolls.
          maintainVisibleContentPosition={{ minIndexForVisible: 0 }}
          onContentSizeChange={() => {
            if (scrolledTo.current === lastId) return;
            scrolledTo.current = lastId;
            scroll.current?.scrollToEnd({ animated: false });
          }}
          onScroll={(e) => {
            if (e.nativeEvent.contentOffset.y < LOAD_OLDER_AT) loadOlder();
          }}
          scrollEventThrottle={200}
        >
          {isFetchingNextPage ? <ActivityIndicator color={light.brand} /> : null}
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
              <Message m={m} state={state} />
            </View>
          ))}
        </ScrollView>
        {payable && latest ? (
          <View style={s.payBar}>
            <PayButton
              label={t('payAmount', { amount: won(payable.final_price) })}
              note={t('payNoExtraCharge')}
              busy={pay.busy}
              onPress={() => void pay.start(payable.booking_id, latest.id)}
            />
          </View>
        ) : null}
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

function Message({ m, state }: { m: ChatMessage; state: QuoteState }) {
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
        visit={`${t('quoteVisit')} ${visitLabel(q.visit_date, q.start_hour, lang)}`}
        notes={[
          t('quotePayFullLine'),
          ...(q.note ? [q.note] : []),
          ...(payable && state.deadline ? [t('payHoursLeft', { hours: payHoursLeft(state.deadline) })] : []),
        ]}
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
        {date && hour !== null ? <Txt>{`${t('quoteWishedVisit')} ${visitLabel(date, hour, lang)}`}</Txt> : null}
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
  payBar: {
    padding: space.gutter,
    borderTopWidth: StyleSheet.hairlineWidth,
    borderTopColor: light.line,
    backgroundColor: light.surface,
  },
  iconButton: { width: MIN_TOUCH, height: MIN_TOUCH, alignItems: 'center', justifyContent: 'center' },
  input: { flex: 1, maxHeight: 120 },
});
