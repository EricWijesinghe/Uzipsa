import { useInfiniteQuery, useQuery, useQueryClient } from '@tanstack/react-query';
import { Image } from 'expo-image';
import { useLocalSearchParams } from 'expo-router';
import { useRouter } from '../../src/router';
import { useEffect, useMemo, useRef, useState, type ComponentRef } from 'react';
import { ActivityIndicator, KeyboardAvoidingView, ScrollView, StyleSheet, View } from 'react-native';
import { SafeAreaView } from 'react-native-safe-area-context';

import {
  getBrand,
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
  PAY_REQUEST_HOURS,
  balanceState,
  dateLabel,
  quotePayable,
  quoteState,
  seoulDate,
  timeLabel,
  v1Stage,
  visitLabel,
  type BalanceState,
  type QuoteState,
} from '@uzipsa/domain';
import { textFor, useT } from '@uzipsa/i18n';
import { Txt, light, radii, space, useToast } from '@uzipsa/ui';

import { useBooking, useThreads } from '../../src/api';
import {
  Bubble,
  ChatHeader,
  ChatPayCard,
  Composer,
  DayPill,
  QuickReplies,
  RequestCard,
  SmallButton,
  TeamRow,
  type PayCardState,
} from '../../src/chat-parts';
import { bookingPath, threadTitle } from '../../src/flow';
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
 * Chat room (c14a, c14b, c15-c19, c21, c24): history oldest first, live through realtime, text and photo, team lines
 * with the avatar, quick replies, and the payment request card, the only place a payment starts. A general chat with
 * no message yet shows the team's greeting (c14b). Older pages load at the top; while the booking waits for
 * payment and its card is not loaded yet, pages above load until it is, so payment never depends on the window.
 */
export default function ChatRoom() {
  const { threadId } = useLocalSearchParams<{ threadId: string }>();
  const { t, service, error, brand, lang, system } = useT();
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
  const brandInfo = useQuery({ queryKey: ['brand'], queryFn: () => getBrand(api) });
  const hours =
    textFor(typeof brandInfo.data?.support_hours === 'string' ? brandInfo.data.support_hours : '', lang) ||
    t('chatHours');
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
  const sendMessage = (value: string) =>
    send(async () => {
      if (value.trim() === '') return;
      await sendText(api, threadId, value.trim());
      if (value === text) setText('');
    });
  const sendPicture = () =>
    send(async () => {
      const file = await pickPhoto();
      if (file) await sendPhoto(api, threadId, await uploadPhoto(api, file));
    });

  const state = quoteState(list);
  const balance = balanceState(list);
  const general = !thread?.booking_id;
  // Only a thread that loaded with no message is new: a failed load is still the existing conversation.
  const fresh = messages.data !== undefined && count === 0;
  const title = !general
    ? t('chatTeamName', { brand })
    : thread?.topic === 'other' || !thread
      ? fresh
        ? t('chatNew')
        : t('chatGeneral')
      : threadTitle(thread.topic, t, service);
  const stage = booking ? v1Stage(booking) : null;
  const quick = general
    ? fresh
      ? QUICK_NEW
      : thread?.topic === 'other'
        ? QUICK_GENERAL
        : []
    : stage === 'consult' || stage === 'requested'
      ? QUICK_BOOKING
      : [];
  return (
    <SafeAreaView style={s.screen}>
      <ChatHeader
        title={title}
        subtitle={t('chatReplyLine', { hours })}
        right={
          booking ? <SmallButton label={t('viewBooking')} onPress={() => router.push(bookingPath(booking))} /> : null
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
          ) : count === 0 && general ? (
            <>
              <DayPill text={dateLabel(seoulDate(), lang)} />
              <TeamRow>
                <Bubble>
                  <Txt>{t('chatWelcome', { brand })}</Txt>
                </Bubble>
              </TeamRow>
            </>
          ) : null}
          {list.map((m, i) => {
            const day = seoulDate(new Date(m.created_at));
            const newDay = i === 0 || seoulDate(new Date(list[i - 1]?.created_at ?? '')) !== day;
            const received = systemCode(m) === RECEIVED;
            return (
              <View key={m.id} style={s.item}>
                {newDay ? (
                  <DayPill text={received ? `${dateLabel(day, lang)} · ${system(RECEIVED)}` : dateLabel(day, lang)} />
                ) : null}
                {newDay && received ? null : (
                  <Message
                    m={m}
                    state={state}
                    balance={balance}
                    onPay={(bookingId) => void pay.start(bookingId, m.id)}
                    onPayBalance={(bookingId) => void pay.startBalance(bookingId)}
                    busy={pay.busy}
                  />
                )}
              </View>
            );
          })}
        </ScrollView>
        <QuickReplies options={quick.map((k) => t(k))} onPick={(q) => void sendMessage(q)} />
        <Composer
          value={text}
          onChange={setText}
          onSend={() => void sendMessage(text)}
          onPhoto={() => void sendPicture()}
          busy={sending}
          maxLength={MAX_TEXT}
        />
      </KeyboardAvoidingView>
      {pay.ui}
    </SafeAreaView>
  );
}

const RECEIVED = 'consultation_received';
/** The 잔금 request after the work (deposit_mode percent): drawn as a payment card, not a bubble. */
const BALANCE_DUE = 'balance_due';
/** Ready answers: a booking still in consultation (c15), a general chat (c14a), a new one (c14b). */
const QUICK_BOOKING = ['chatQuickHello', 'chatQuickPrice', 'chatQuickTime'] as const;
const QUICK_GENERAL = ['chatQuickThanks', 'chatQuickReceipt'] as const;
const QUICK_NEW = ['chatQuickService', 'chatQuickPayment', 'chatQuickOther'] as const;

const systemCode = (m: ChatMessage) =>
  m.kind === 'system' && typeof m.body === 'object' && m.body !== null
    ? String((m.body as { code?: unknown }).code ?? '')
    : null;

function Message({
  m,
  state,
  balance,
  onPay,
  onPayBalance,
  busy,
}: {
  m: ChatMessage;
  state: QuoteState;
  balance: BalanceState;
  onPay: (bookingId: string) => void;
  onPayBalance: (bookingId: string) => void;
  busy: boolean;
}) {
  const { t, system, service, won, lang } = useT();
  const body = (typeof m.body === 'object' && m.body !== null ? m.body : {}) as Record<string, unknown>;
  const time = timeLabel(m.created_at, lang);

  if (m.kind === 'system') {
    const params = (body.params as Record<string, unknown> | undefined) ?? {};
    const line = system(String(body.code ?? ''), params);
    if (body.code === RECEIVED) return <DayPill text={line} />;
    if (body.code === BALANCE_DUE && typeof params.amount === 'number' && typeof params.booking_id === 'string') {
      const bookingId = params.booking_id;
      const card: PayCardState =
        balance.latestId !== m.id
          ? { kind: 'closed', label: t('quoteSuperseded') }
          : balance.paid
            ? { kind: 'paid', label: t('quotePaid') }
            : balance.closed
              ? { kind: 'closed', label: t('quoteClosed') }
              : { kind: 'open', label: t('splitBalancePay'), onPress: () => onPayBalance(bookingId), busy };
      return (
        <TeamRow>
          <ChatPayCard
            title={t('splitBalanceTitle')}
            amount={won(params.amount)}
            note={t('splitBalanceLine')}
            state={card}
          />
        </TeamRow>
      );
    }
    return (
      <TeamRow time={time}>
        <Bubble>
          <Txt>{line}</Txt>
        </Bubble>
      </TeamRow>
    );
  }
  if (m.kind === 'quote') {
    const q = parseQuoteBody(m.body);
    if (!q) return <Txt style={s.center}>{t('sysUnknown')}</Txt>;
    const latest = state.latestQuoteId === m.id;
    const pending = isPendingBooking(q.booking_id);
    // deposit_mode percent: the card asks for the deposit now and names the 잔금 paid after the work.
    const split = q.deposit < q.final_price;
    const card: PayCardState =
      quotePayable(state, m.id) && !pending
        ? {
            kind: 'open',
            label: t(split ? 'splitPayDeposit' : 'quotePayFull'),
            onPress: () => onPay(q.booking_id),
            busy,
          }
        : !latest
          ? { kind: 'closed', label: t('quoteSuperseded') }
          : state.paid
            ? { kind: 'paid', label: t('quotePaid') }
            : state.closed
              ? { kind: 'closed', label: t('quoteClosed') }
              : { kind: 'off', label: t('payStatusPending') };
    return (
      <TeamRow>
        <ChatPayCard
          title={t('quoteConfirmedTitle')}
          amount={won(q.final_price)}
          visit={`${t('quoteVisit')} · ${visitLabel(q.visit_date, q.start_hour, lang)}`}
          note={
            split
              ? `${t('splitQuoteLine', { deposit: won(q.deposit), balance: won(q.final_price - q.deposit) })} ${t('quotePayLine', { hours: PAY_REQUEST_HOURS })}`
              : t('quotePayLine', { hours: PAY_REQUEST_HOURS })
          }
          memo={q.note ?? undefined}
          state={card}
        />
      </TeamRow>
    );
  }
  if (m.kind === 'card') {
    const code = typeof body.service_code === 'string' ? body.service_code : null;
    const date = typeof body.visit_date === 'string' ? body.visit_date : null;
    const hour = typeof body.start_hour === 'number' ? body.start_hour : null;
    const estimate = typeof body.estimate === 'number' ? body.estimate : null;
    const rows: [string, string, boolean?][] = [];
    if (date && hour !== null) rows.push([t('quoteWishedVisit'), visitLabel(date, hour, lang)]);
    if (code) rows.push([t('chatRequestType'), service(code)]);
    if (estimate !== null) rows.push([t('estimate'), won(estimate), true]);
    return (
      <TeamRow time={time}>
        <RequestCard title={code ? t('chatRequestTitle', { service: service(code) }) : t('requestCard')} rows={rows} />
      </TeamRow>
    );
  }
  const url = typeof body.url === 'string' ? body.url : null;
  const content =
    m.kind === 'photo' && url ? (
      <Image source={{ uri: url }} style={s.photo} contentFit="cover" accessibilityLabel={t('chatPhoto')} />
    ) : (
      <Txt selectable>{typeof body.text === 'string' ? body.text : ''}</Txt>
    );
  if (m.sender === 'customer') return <Bubble mine>{content}</Bubble>;
  return (
    <TeamRow time={time}>
      <Bubble>{content}</Bubble>
    </TeamRow>
  );
}

const s = StyleSheet.create({
  screen: { flex: 1, backgroundColor: light.surface },
  list: { paddingTop: space.lg, paddingHorizontal: space.lg, paddingBottom: space.md, gap: space.md },
  item: { gap: space.md },
  center: { textAlign: 'center' },
  photo: { width: PHOTO_SIZE, height: PHOTO_SIZE, borderRadius: radii.chip },
});
