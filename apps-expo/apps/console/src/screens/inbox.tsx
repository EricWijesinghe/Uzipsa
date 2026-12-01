// 상담함 (k02, k03): customer threads only, the thread with its booking summary and 결제 요청 보내기 above it.
// Wide: list and thread side by side; narrow: the thread replaces the list (back returns).
// Admins see pending refund requests above the list (any server event refetches them), each opening its booking.

import { useQuery } from '@tanstack/react-query';
import { Image } from 'expo-image';
import { router, useLocalSearchParams } from 'expo-router';
import { useEffect, useRef, useState, type ComponentRef } from 'react';
import { Platform, Pressable, ScrollView, StyleSheet, View } from 'react-native';

import {
  adminBooking,
  adminMarkRead,
  adminMessages,
  adminSendText,
  adminThreads,
  pendingRefundRequests,
  resendPaymentRequest,
  useApi,
  useSession,
  type AdminBookingDetail,
  type ChatMessage,
  type ChatThread,
} from '@uzipsa/api';
import {
  formatKoreanPhone,
  quotePayable,
  quoteState,
  timeLabel,
  v1Stage,
  visitLabel,
  STAGE_KEYS,
} from '@uzipsa/domain';
import { useT, type T } from '@uzipsa/i18n';
import {
  EmptyState,
  Field,
  Icon,
  iconSource,
  InfoRow,
  MIN_TOUCH,
  PayCard,
  PrimaryButton,
  StatusPill,
  TextButton,
  Txt,
  light,
  radii,
  space,
} from '@uzipsa/ui';
import { useHeld } from '@uzipsa/ui/src/glass';

import {
  adminKey,
  Card,
  Loaded,
  MoreButton,
  str,
  useAdmin,
  useAdminPages,
  useDetailOpen,
  useRun,
  useWide,
} from '../kit';
import { isAdmin } from '../nav';
import { PaymentRequestDialog } from './payment-request';

/** Longest chat message the server takes. */
export const CHAT_MAX = 2000;

/** "이름 · 010-1234-5678"; a missing name reads 이름 없음. */
export function customerLine(t: T, name?: string | null, phone?: string | null): string {
  const who = name?.trim() || t('nameNone');
  return phone ? `${who} · ${formatKoreanPhone(phone)}` : who;
}

type Labels = ReturnType<typeof useT>;

/** One-line preview of a message: system lines as sentences, cards by what they are, never a raw kind. */
export function previewText(
  l: Pick<Labels, 't' | 'won' | 'system'>,
  m?: { kind: string; body: unknown } | null,
): string {
  if (!m) return '';
  const b = (m.body ?? {}) as Record<string, unknown>;
  switch (m.kind) {
    case 'text':
      return str(b.text);
    case 'photo':
      return l.t('chatPhoto');
    case 'quote':
      return l.t('previewQuoteCard', { amount: l.won(Number(b.final_price ?? 0)) });
    case 'card':
      return l.t('previewRequestCard');
    case 'system':
      return l.system(str(b.code), (b.params ?? {}) as Record<string, unknown>);
    default:
      return '';
  }
}

/** Service art for a thread topic; topics without art (receipts, other) get the chat bubble. */
export const topicIcon = (topic: string) => (iconSource(`svc_${topic}`) ? `svc_${topic}` : 'c_chat');

export default function InboxScreen() {
  const wide = useWide();
  const { thread: linked } = useLocalSearchParams<{ thread?: string }>();
  const [selected, setSelected] = useState<ChatThread | null>(null);
  // A thread linked from 예약 일정 opens once; going back shows the list.
  const [linkDone, setLinkDone] = useState(false);
  const pages = useAdminPages(['threads'], (api, cursor) => adminThreads(api, cursor));
  const current = selected ?? (linkDone ? null : pages.rows.find((th) => th.id === linked)) ?? null;
  const back = () => {
    setSelected(null);
    setLinkDone(true);
  };

  useDetailOpen(!wide && current !== null);
  const list = (
    <View style={s.grow}>
      <PendingRefunds />
      <ThreadList pages={pages} selectedId={current?.id} onSelect={setSelected} />
    </View>
  );
  if (!wide) {
    return current ? <ThreadView thread={current} onBack={back} key={current.id} /> : list;
  }
  return (
    <View style={s.split}>
      <View style={s.listPane}>{list}</View>
      <View style={s.grow}>{current ? <ThreadView thread={current} key={current.id} /> : <SelectHint />}</View>
    </View>
  );
}

/** Every pending refund request with its count, for admins; nothing when none wait. */
export function PendingRefunds() {
  const { t, won } = useT();
  const { role } = useSession();
  const q = useAdmin(['refund-requests', 'pending'], pendingRefundRequests, isAdmin(role));
  const items = q.data?.items ?? [];
  if (items.length === 0) return null;
  return (
    <Card title={t('cRefundPendingTitle', { count: items.length })}>
      {items.map((r) => (
        <TextButton
          key={str(r.id)}
          label={t('cRefundPendingLine', {
            number: str(r.booking_number),
            name: str(r.requested_by_name) || '-',
            amount: r.amount == null ? t('cRefundRequestAll') : won(Number(r.amount)),
          })}
          onPress={() => router.push(`/schedule?booking=${encodeURIComponent(str(r.booking_id))}`)}
        />
      ))}
    </Card>
  );
}

function SelectHint() {
  const { t } = useT();
  return <EmptyState art message={t('cSelectThread')} />;
}

function ThreadList({
  pages,
  selectedId,
  onSelect,
}: {
  pages: ReturnType<typeof useAdminPages<ChatThread>>;
  selectedId?: string;
  onSelect: (th: ChatThread) => void;
}) {
  const { t } = useT();
  return (
    <Loaded query={pages}>
      {() =>
        pages.rows.length === 0 ? (
          <EmptyState art message={t('emptyList')} />
        ) : (
          <ScrollView>
            {pages.rows.map((th) => (
              <ThreadRow key={th.id} thread={th} selected={th.id === selectedId} onPress={() => onSelect(th)} />
            ))}
            <MoreButton pages={pages} />
          </ScrollView>
        )
      }
    </Loaded>
  );
}

function ThreadRow({ thread, selected, onPress }: { thread: ChatThread; selected: boolean; onPress: () => void }) {
  const labels = useT();
  const { t, service, lang } = labels;
  // The open thread is being read: its badge goes now, not after the next list refetch.
  const unread = selected ? 0 : (thread.unread_staff ?? 0);
  const title = thread.topic === 'other' ? t('topicOther') : service(thread.topic);
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityState={{ selected }}
      onPress={onPress}
      style={({ hovered }) => [s.threadRow, selected ? s.on : hovered ? s.hover : null]}
    >
      <Icon id={topicIcon(thread.topic)} size={36} />
      <View style={s.grow}>
        <Txt weight={unread > 0 ? '700' : '400'} numberOfLines={1}>
          {title}
        </Txt>
        <Txt variant="small" color={light.inkSoft} numberOfLines={1}>
          {customerLine(t, thread.customer_name, thread.customer_phone)}
        </Txt>
        <Txt variant="small" color={light.inkMuted} numberOfLines={1}>
          {previewText(labels, thread.last_message)}
        </Txt>
      </View>
      <View style={s.rowEnd}>
        <Txt variant="small" color={light.inkMuted}>
          {timeLabel(thread.last_message_at, lang)}
        </Txt>
        {unread > 0 ? (
          <View style={s.badge} accessibilityLabel={t('unreadCount', { n: unread })}>
            <Txt variant="label" color={light.surface}>
              {String(unread)}
            </Txt>
          </View>
        ) : null}
      </View>
    </Pressable>
  );
}

/** One thread with its composer; `title`/`subtitle` replace the customer heading (crew threads in 팀). */
export function ThreadView({
  thread,
  onBack,
  title,
  subtitle,
}: {
  thread: ChatThread;
  onBack?: () => void;
  title?: string;
  subtitle?: string;
}) {
  const { t, service } = useT();
  const api = useApi();
  const messages = useAdmin(['thread', thread.id], (a) => adminMessages(a, thread.id));
  const booking = useQuery({
    queryKey: adminKey('booking', thread.booking_id),
    queryFn: () => adminBooking(api, thread.booking_id as string),
    enabled: !!thread.booking_id,
  });
  const loadedAt = messages.dataUpdatedAt;
  useEffect(() => {
    // Fire and forget: a failed read mark only keeps the badge until the next load.
    if (loadedAt) adminMarkRead(api, thread.id).catch(() => undefined);
  }, [api, thread.id, loadedAt]);

  return (
    <View style={s.grow}>
      {onBack ? (
        <View style={s.backRow}>
          <TextButton label={`‹ ${t('back')}`} onPress={onBack} />
          <View style={s.grow}>
            <Txt weight="700" numberOfLines={1}>
              {title ?? (thread.topic === 'other' ? t('topicOther') : service(thread.topic))}
            </Txt>
            <Txt variant="small" color={light.inkSoft} numberOfLines={1}>
              {subtitle ?? customerLine(t, thread.customer_name, thread.customer_phone)}
            </Txt>
          </View>
        </View>
      ) : null}
      {thread.booking_id ? <BookingSummary query={booking} /> : null}
      <Loaded query={messages}>{(rows) => <MessageList rows={rows} booking={booking.data} />}</Loaded>
      <Composer threadId={thread.id} />
    </View>
  );
}

function BookingSummary({ query }: { query: ReturnType<typeof useQuery<AdminBookingDetail>> }) {
  const { t, service, won, lang } = useT();
  const [open, setOpen] = useState(true);
  const [form, setForm] = useState(false);
  const formHeld = useHeld(form || null);
  if (query.isError)
    return (
      <Txt color={light.inkMuted} style={s.summary}>
        {t('inboxSummaryNoBooking')}
      </Txt>
    );
  const d = query.data;
  if (!d) return null;
  const b = d.booking;
  const stage = v1Stage(b);
  const address = (b.address ?? {}) as Record<string, unknown>;
  const amount = b.final_price ?? b.estimate;
  return (
    <View style={s.summary}>
      <Pressable
        accessibilityRole="button"
        accessibilityState={{ expanded: open }}
        onPress={() => setOpen(!open)}
        style={s.summaryHead}
      >
        <Txt variant="titleSmall" weight="700">
          {t('inboxSummaryTitle')}
        </Txt>
        <StatusPill tone={stage} label={t(STAGE_KEYS[stage])} />
      </Pressable>
      {open ? (
        <>
          <InfoRow label={t('inboxSummaryCustomer')} value={customerLine(t, d.customer.name, d.customer.phone)} />
          <InfoRow label={t('inboxSummaryService')} value={service(b.service_code)} />
          <InfoRow label={t('inboxSummaryVisit')} value={visitLabel(b.visit_date, b.start_hour, lang)} />
          <InfoRow
            label={t('inboxSummaryAddress')}
            value={`${str(address.road_address)} ${str(address.detail)}`.trim()}
          />
          <InfoRow label={t('inboxSummaryAmount')} value={amount == null ? '-' : won(amount)} />
          {b.status === 0 ? (
            <PrimaryButton
              compact
              label={t(b.final_price == null ? 'cSendQuote' : 'cPayRequestAgain')}
              onPress={() => setForm(true)}
            />
          ) : null}
        </>
      ) : null}
      {formHeld ? <PaymentRequestDialog visible={form} detail={d} onClose={() => setForm(false)} /> : null}
    </View>
  );
}

function MessageList({ rows, booking }: { rows: ChatMessage[]; booking?: AdminBookingDetail }) {
  const state = quoteState(rows);
  const list = useRef<ComponentRef<typeof ScrollView>>(null);
  return (
    // Newest message at the bottom, in view.
    <ScrollView
      ref={list}
      style={s.grow}
      contentContainerStyle={s.messages}
      onContentSizeChange={() => list.current?.scrollToEnd({ animated: false })}
    >
      {rows.map((m) => (
        <Message
          key={m.id}
          m={m}
          resendable={booking?.booking.status === 0 && quotePayable(state, m.id)}
          bookingId={booking?.booking.id}
        />
      ))}
    </ScrollView>
  );
}

function Message({ m, resendable, bookingId }: { m: ChatMessage; resendable: boolean; bookingId?: string }) {
  const labels = useT();
  const { t, won, lang, service } = labels;
  const api = useApi();
  const { run, busy } = useRun();
  const b = (m.body ?? {}) as Record<string, unknown>;
  // The office's side: staff and system lines; customers and crew members write on the other side.
  const mine = m.sender !== 'customer' && m.sender !== 'crew';
  if (m.kind === 'system') {
    return (
      <Txt variant="small" color={light.inkMuted} style={s.system}>
        {previewText(labels, m)}
      </Txt>
    );
  }
  if (m.kind === 'quote') {
    const visit = visitLabel(str(b.visit_date), Number(b.start_hour ?? 0), lang);
    return (
      <View style={[s.cardWrap, mine ? s.right : s.left]}>
        <PayCard
          title={t('v1StRequested')}
          amount={won(Number(b.final_price ?? 0))}
          visit={visit}
          notes={b.note ? [str(b.note)] : []}
          action={
            resendable && bookingId
              ? {
                  label: t('quoteResend'),
                  busy,
                  onPress: () => void run(() => resendPaymentRequest(api, bookingId), { done: 'quoteResent' }),
                }
              : undefined
          }
        />
        {bookingId ? (
          <TextButton
            label={t('cOpenBooking')}
            onPress={() => router.push(`/schedule?booking=${encodeURIComponent(bookingId)}`)}
          />
        ) : null}
      </View>
    );
  }
  if (m.kind === 'card') {
    return (
      <View style={[s.bubble, s.left, s.requestCard]}>
        <Txt variant="label" color={light.brand}>
          {t('previewRequestCard')}
        </Txt>
        <Txt weight="700">{service(str(b.service_code))}</Txt>
        {typeof b.estimate === 'number' ? <Txt variant="small">{`${t('estimate')} ${won(b.estimate)}`}</Txt> : null}
      </View>
    );
  }
  return (
    <View style={[s.bubble, mine ? [s.right, s.mine] : s.left]}>
      {m.kind === 'photo' && typeof b.url === 'string' ? (
        <Image source={{ uri: b.url }} style={s.photo} contentFit="cover" accessibilityLabel={t('chatPhoto')} />
      ) : (
        <Txt selectable>{previewText(labels, m)}</Txt>
      )}
      <Txt variant="small" color={light.inkMuted}>
        {timeLabel(m.created_at, lang)}
      </Txt>
    </View>
  );
}

/** Web composer: Enter sends, Shift+Enter breaks the line, and the Enter that ends a Hangul (IME) syllable does nothing. */
export function sendsOnEnter(k: { key: string; shiftKey?: boolean; isComposing?: boolean; keyCode?: number }): boolean {
  return k.key === 'Enter' && !k.shiftKey && !k.isComposing && k.keyCode !== 229;
}

function Composer({ threadId }: { threadId: string }) {
  const { t } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const [text, setText] = useState('');
  const ready = text.trim() !== '' && !busy;
  const send = async () => {
    const sent = await run(() => adminSendText(api, threadId, text.trim()));
    if (sent !== undefined) setText('');
  };
  return (
    <View style={s.composer}>
      <Field
        value={text}
        onChangeText={setText}
        placeholder={t('chatHint')}
        accessibilityLabel={t('chatHint')}
        maxLength={CHAT_MAX}
        multiline
        onKeyPress={(e) => {
          if (Platform.OS !== 'web' || !sendsOnEnter(e.nativeEvent as unknown as Parameters<typeof sendsOnEnter>[0]))
            return;
          e.preventDefault();
          if (ready) void send();
        }}
        // One line tall (the placeholder sits in the middle); longer text scrolls inside the box.
        numberOfLines={1}
        style={s.input}
      />
      <View style={s.sendButton}>
        <PrimaryButton label={t('chatSend')} onPress={() => void send()} disabled={!ready} busy={busy} />
      </View>
    </View>
  );
}

const s = StyleSheet.create({
  split: { flex: 1, flexDirection: 'row' },
  listPane: { width: 360, borderRightWidth: 1, borderRightColor: light.line, backgroundColor: light.surface },
  grow: { flex: 1 },
  threadRow: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: space.md,
    padding: space.md,
    minHeight: MIN_TOUCH + 20,
    borderBottomWidth: StyleSheet.hairlineWidth,
    borderBottomColor: light.line,
  },
  on: { backgroundColor: light.primaryTint },
  hover: { backgroundColor: light.surfaceHigh },
  rowEnd: { alignItems: 'flex-end', gap: space.xs },
  badge: {
    minWidth: 22,
    height: 22,
    borderRadius: 11,
    paddingHorizontal: 6,
    alignItems: 'center',
    justifyContent: 'center',
    backgroundColor: light.badge,
  },
  backRow: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: space.sm,
    paddingHorizontal: space.md,
    paddingVertical: space.xs,
    borderBottomWidth: 1,
    borderBottomColor: light.line,
    backgroundColor: light.surface,
  },
  summary: {
    margin: space.md,
    padding: space.lg,
    gap: space.xs,
    borderRadius: radii.tile,
    borderWidth: 1,
    borderColor: light.line,
    backgroundColor: light.surface,
  },
  summaryHead: { flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', minHeight: MIN_TOUCH },
  // flexGrow + flex-end: a short thread sits at the bottom by the composer, as in a messenger.
  messages: { flexGrow: 1, justifyContent: 'flex-end', padding: space.md, gap: space.sm },
  system: { alignSelf: 'center', textAlign: 'center', paddingVertical: space.xs },
  bubble: {
    maxWidth: '80%',
    padding: space.md,
    borderRadius: radii.input,
    gap: space.xs,
    backgroundColor: light.surface,
  },
  mine: { backgroundColor: light.primaryTint },
  left: { alignSelf: 'flex-start' },
  right: { alignSelf: 'flex-end' },
  cardWrap: { width: 320, maxWidth: '90%', gap: space.xs },
  requestCard: { borderWidth: 1, borderColor: light.line },
  photo: { width: 220, height: 220, borderRadius: radii.input },
  composer: {
    flexDirection: 'row',
    alignItems: 'flex-end',
    gap: space.sm,
    padding: space.md,
    borderTopWidth: 1,
    borderTopColor: light.line,
    backgroundColor: light.surface,
  },
  input: { flex: 1, minHeight: 48, maxHeight: 140, paddingVertical: 13 },
  sendButton: { width: 110 },
});
