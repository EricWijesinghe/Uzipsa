// 상담함 (k02, k03): customer threads only, the thread with its booking summary and 결제 요청 보내기 above it.
// Wide: list and thread side by side; narrow: the thread replaces the list (back returns). Design v1.9: sentences, not
// codes, in previews; the summary says 희망 일시 / 예상 금액 until a payment request is sent; replies go with Ctrl+Enter.
// Admins see pending refund requests above the list (any server event refetches them), each opening its booking.

import MaterialIcons from '@expo/vector-icons/MaterialIcons';
import { useQuery } from '@tanstack/react-query';
import { Image } from 'expo-image';
import { router } from 'expo-router';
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
  dateLabel,
  formatKoreanPhone,
  payDeadline,
  payHoursLeft,
  quotePayable,
  quoteState,
  timeLabel,
  v1Stage,
  visitLabel,
  STAGE_KEYS,
  seoulDate,
} from '@uzipsa/domain';
import { useT, type T } from '@uzipsa/i18n';
import {
  EmptyState,
  Field,
  Icon,
  iconSource,
  MIN_TOUCH,
  PayCard,
  StatusPill,
  TextButton,
  Txt,
  light,
  radii,
  space,
  useFill,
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
  useDetailParam,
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
      return l.t('chatDayReceived');
    case 'system':
      return l.system(str(b.code), (b.params ?? {}) as Record<string, unknown>);
    default:
      return '';
  }
}

/** Service art for a thread topic; topics without art (receipts, other) get the speech bubble. */
export const topicIcon = (topic: string) => (iconSource(`svc_${topic}`) ? `svc_${topic}` : 'faq_bubble');

/** A thread's name: its service, or 일반 문의 for a question about no service. */
export const topicTitle = (l: Pick<Labels, 't' | 'service'>, topic: string) =>
  topic === 'other' ? l.t('cTopicGeneral') : l.service(topic);

export default function InboxScreen() {
  const wide = useWide();
  const [linked, open, back] = useDetailParam('thread', '/inbox', wide);
  // The tapped row, until the list has it (a thread linked from 예약 일정 is found in the list).
  const [selected, setSelected] = useState<ChatThread | null>(null);
  const pages = useAdminPages(['threads'], (api, cursor) => adminThreads(api, cursor));
  const current = !linked
    ? null
    : selected?.id === linked
      ? selected
      : (pages.rows.find((th) => th.id === linked) ?? null);
  const select = (th: ChatThread) => {
    setSelected(th);
    open(th.id);
  };

  useDetailOpen(!wide && current !== null);
  const list = (
    <View style={s.grow}>
      <PendingRefunds />
      <ThreadList pages={pages} selectedId={current?.id} onSelect={select} />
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
  return (
    <View style={s.hintPane}>
      <Txt variant="titleSmall" weight="700">
        {t('cSelectThread')}
      </Txt>
      <Txt variant="small" color={light.inkMuted}>
        {t('cSelectThreadHint')}
      </Txt>
    </View>
  );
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
          <EmptyState message={t('emptyList')} />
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
  const { t, lang } = labels;
  // The open thread is being read: its badge goes now, not after the next list refetch.
  const unread = selected ? 0 : (thread.unread_staff ?? 0);
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityState={{ selected }}
      onPress={onPress}
      style={({ hovered }) => [s.threadRow, selected ? s.on : hovered ? s.hover : null]}
    >
      <Icon id={topicIcon(thread.topic)} size={36} />
      <View style={s.grow}>
        <View style={s.between}>
          <Txt weight="700" numberOfLines={1} style={s.shrink}>
            {topicTitle(labels, thread.topic)}
          </Txt>
          <Txt variant="small" color={light.inkMuted}>
            {timeLabel(thread.last_message_at, lang)}
          </Txt>
        </View>
        <Txt variant="small" color={light.inkMuted} numberOfLines={1}>
          {customerLine(t, thread.customer_name, thread.customer_phone)}
        </Txt>
        <View style={s.between}>
          <Txt variant="small" color={light.inkSoft} numberOfLines={1} style={s.shrink}>
            {previewText(labels, thread.last_message)}
          </Txt>
          {unread > 0 ? (
            <View style={s.badge} accessibilityLabel={t('unreadCount', { n: unread })}>
              <Txt variant="label" weight="700" color={light.surface} style={s.badgeText}>
                {String(unread)}
              </Txt>
            </View>
          ) : null}
        </View>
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
  const labels = useT();
  const { t } = labels;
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
    <View style={s.threadPane}>
      {onBack ? (
        <View style={s.backRow}>
          <TextButton label={`‹ ${t('back')}`} onPress={onBack} />
          <View style={s.grow}>
            <Txt weight="700" numberOfLines={1}>
              {title ?? topicTitle(labels, thread.topic)}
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

/** "결제 요청 · 11월 27일 (금) 오전 9시 · 50,000원 · 47시간 남음" for a sent request, else null. */
export function requestLine(l: Pick<Labels, 't' | 'won' | 'lang'>, b: AdminBookingDetail['booking'], now = new Date()) {
  const due = payDeadline(b.pay_due_at);
  if (b.status !== 0 || b.final_price == null || !due) return null;
  return l.t('cPayRequestLine', {
    visit: visitLabel(b.visit_date, b.start_hour, l.lang),
    amount: l.won(b.final_price),
    hours: payHoursLeft(due, now),
  });
}

function BookingSummary({ query }: { query: ReturnType<typeof useQuery<AdminBookingDetail>> }) {
  const labels = useT();
  const { t, service, won, lang } = labels;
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
  // Until a payment request is sent the day and the price are the customer's wish and the estimate.
  const wish = b.final_price == null;
  const visit = visitLabel(b.visit_date, b.start_hour, lang);
  const address = (b.address ?? {}) as Record<string, unknown>;
  const size = typeof address.size_pyeong === 'number' ? t('pyeong', { n: address.size_pyeong }) : '';
  const place = [`${str(address.road_address)} ${str(address.detail)}`.trim(), size].filter(Boolean).join(' · ');
  const amount = wish ? b.estimate : b.final_price;
  const sent = requestLine(labels, b);
  const open = () => router.push(`/schedule?booking=${encodeURIComponent(b.id)}`);
  return (
    <View style={s.summary}>
      <View style={s.between}>
        <View style={s.shrink}>
          <Txt variant="small" color={light.inkMuted}>
            {t('inboxSummaryTitle')}
          </Txt>
          <Txt weight="700">
            {wish
              ? t('cSummaryHeadHope', { service: service(b.service_code), visit })
              : `${service(b.service_code)} · ${visit}`}
          </Txt>
        </View>
        <StatusPill tone={stage} label={t(STAGE_KEYS[stage])} />
      </View>
      <View style={s.kv}>
        <Fact label={t('inboxSummaryCustomer')} value={customerLine(t, d.customer.name, d.customer.phone)} />
        <Fact label={t(wish ? 'inboxSummaryHope' : 'inboxSummaryVisit')} value={visit} />
        <Fact label={t('inboxSummaryAddress')} value={place || '-'} />
        <Fact label={t(wish ? 'estimate' : 'inboxSummaryAmount')} value={amount == null ? '-' : won(amount)} strong />
      </View>
      {sent ? <Txt weight="700">{sent}</Txt> : null}
      <View style={s.actions}>
        {b.status === 0 ? (
          <ActionButton
            filled={wish}
            icon={wish ? 'request-quote' : undefined}
            label={t(wish ? 'cSendQuote' : 'cPayRequestAgain')}
            onPress={() => setForm(true)}
          />
        ) : null}
        <Pressable accessibilityRole="link" accessibilityLabel={t('cOpenBooking')} onPress={open} style={s.openLink}>
          <MaterialIcons name="open-in-new" size={18} color={light.brand} />
          <Txt variant="label" color={light.brand}>
            {t('cOpenBooking')}
          </Txt>
        </Pressable>
      </View>
      {formHeld ? <PaymentRequestDialog visible={form} detail={d} onClose={() => setForm(false)} /> : null}
    </View>
  );
}

/** One summary line: 80 wide name, then the value (design v1.9 k03). */
function Fact({ label, value, strong = false }: { label: string; value: string; strong?: boolean }) {
  return (
    <View style={s.fact}>
      <Txt variant="small" color={light.inkMuted} style={s.factLabel}>
        {label}
      </Txt>
      <Txt weight={strong ? '700' : '400'} style={[s.factValue, s.text14]}>
        {value}
      </Txt>
    </View>
  );
}

/** The summary's one main button (filled, with its icon) or, once a request went out, the outlined resend. */
function ActionButton({
  label,
  onPress,
  filled,
  icon,
  busy = false,
  disabled = false,
}: {
  label: string;
  onPress: () => void;
  filled: boolean;
  icon?: 'request-quote';
  busy?: boolean;
  disabled?: boolean;
}) {
  const { fill, label: onFill } = useFill();
  const off = busy || disabled;
  const ink = filled ? onFill : light.ink;
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityLabel={label}
      accessibilityState={{ disabled: off, busy }}
      disabled={off}
      onPress={onPress}
      style={({ pressed }) => [
        filled ? [s.filled, { backgroundColor: fill }] : s.outlined,
        off ? s.off : null,
        pressed ? s.pressed : null,
      ]}
    >
      {icon ? <MaterialIcons name={icon} size={20} color={ink} /> : null}
      <Txt variant={filled ? 'titleSmall' : 'label'} weight={filled ? '700' : '600'} color={off ? light.inkMuted : ink}>
        {label}
      </Txt>
    </Pressable>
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
    // "11월 24일 (화) · 상담이 접수됐어요": the line also marks the day.
    return (
      <Txt variant="small" color={light.inkMuted} style={s.system}>
        {`${dateLabel(seoulDate(new Date(m.created_at)), lang)} · ${previewText(labels, m)}`}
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
  const text =
    m.kind === 'card'
      ? typeof b.estimate === 'number'
        ? t('cRequestCardEstimate', { service: service(str(b.service_code)), amount: won(b.estimate) })
        : t('cRequestCardLine', { service: service(str(b.service_code)) })
      : previewText(labels, m);
  return (
    <View style={[s.bubble, mine && m.kind !== 'card' ? [s.right, s.mine] : [s.left, s.theirs]]}>
      {m.kind === 'photo' && typeof b.url === 'string' ? (
        <ChatPhoto url={b.url} label={t('chatPhoto')} failed={t('cPhotoFailed')} />
      ) : (
        <Txt selectable style={s.text14}>
          {text}
        </Txt>
      )}
      <Txt variant="small" color={light.inkMuted}>
        {timeLabel(m.created_at, lang)}
      </Txt>
    </View>
  );
}

/** A photo, or a grey tile with an icon and words when it cannot load (never a blank white bubble). */
function ChatPhoto({ url, label, failed }: { url: string; label: string; failed: string }) {
  const [broken, setBroken] = useState(false);
  if (broken) {
    return (
      <View style={[s.photo, s.photoBroken]} accessibilityLabel={failed}>
        <MaterialIcons name="broken-image" size={32} color={light.inkMuted} />
        <Txt variant="small" color={light.inkMuted}>
          {failed}
        </Txt>
      </View>
    );
  }
  // The placeholder sits under the picture: a photo that never paints (no error event on some browsers) still shows it.
  return (
    <View style={[s.photo, s.photoBroken]}>
      <MaterialIcons name="image" size={32} color={light.inkMuted} />
      <Image
        source={{ uri: url }}
        style={StyleSheet.absoluteFill}
        contentFit="cover"
        accessibilityLabel={label}
        onError={() => setBroken(true)}
      />
    </View>
  );
}

/**
 * Web composer (design v1.9: "Ctrl+Enter 전송"): Ctrl+Enter (⌘+Enter on a Mac) sends, a plain Enter breaks the line,
 * and the Enter that ends a Hangul (IME) syllable does nothing.
 */
export function sendsOnEnter(k: {
  key: string;
  ctrlKey?: boolean;
  metaKey?: boolean;
  isComposing?: boolean;
  keyCode?: number;
}): boolean {
  return k.key === 'Enter' && (k.ctrlKey === true || k.metaKey === true) && !k.isComposing && k.keyCode !== 229;
}

function Composer({ threadId }: { threadId: string }) {
  const { t } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const [text, setText] = useState('');
  const ready = text.trim() !== '' && !busy;
  const send = async () => {
    const sent = await run(() => adminSendText(api, threadId, text.trim()), { done: 'cReplySent' });
    if (sent !== undefined) setText('');
  };
  return (
    <View style={s.composer}>
      <Field
        value={text}
        onChangeText={setText}
        placeholder={t('cReplyHint')}
        accessibilityLabel={t('cReplyHint')}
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
      {/* The thread's one filled button is 결제 요청 above: 보내기 is the outlined one. */}
      <ActionButton filled={false} label={t('chatSend')} onPress={() => void send()} disabled={!ready} busy={busy} />
    </View>
  );
}

const s = StyleSheet.create({
  split: { flex: 1, flexDirection: 'row' },
  listPane: { width: 380, borderRightWidth: 1, borderRightColor: light.line, backgroundColor: light.surface },
  grow: { flex: 1 },
  shrink: { flex: 1, minWidth: 0 },
  between: { flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', gap: space.sm },
  hintPane: { flex: 1, alignItems: 'center', justifyContent: 'center', gap: space.xs, backgroundColor: light.canvas },
  threadPane: { flex: 1, backgroundColor: light.canvas },
  threadRow: {
    flexDirection: 'row',
    alignItems: 'flex-start',
    gap: space.md,
    paddingVertical: space.md,
    paddingHorizontal: space.lg,
    minHeight: MIN_TOUCH,
    borderBottomWidth: 1,
    borderBottomColor: light.line,
  },
  on: { backgroundColor: light.primaryTint },
  hover: { backgroundColor: light.surfaceHigh },
  badge: {
    minWidth: 20,
    height: 20,
    borderRadius: 10,
    paddingHorizontal: 6,
    alignItems: 'center',
    justifyContent: 'center',
    backgroundColor: light.badge,
  },
  badgeText: { fontSize: 12, lineHeight: 16 },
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
  // Design v1.9 k03: a band under the page header, not a card.
  summary: {
    paddingVertical: space.lg,
    paddingHorizontal: space.xxl,
    gap: space.md,
    borderBottomWidth: 1,
    borderBottomColor: light.line,
    backgroundColor: light.surface,
  },
  kv: { gap: 6 },
  fact: { flexDirection: 'row', gap: space.md },
  factLabel: { width: 80, lineHeight: 22 },
  factValue: { flex: 1 },
  text14: { fontSize: 14 },
  actions: { flexDirection: 'row', alignItems: 'center', flexWrap: 'wrap', gap: space.md },
  filled: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'center',
    gap: space.sm,
    minHeight: 52,
    paddingHorizontal: 28,
    borderRadius: radii.input,
  },
  outlined: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'center',
    minHeight: 48,
    paddingHorizontal: space.xxl,
    borderRadius: radii.pill,
    borderWidth: 1,
    borderColor: light.line,
    backgroundColor: light.surface,
  },
  off: { opacity: 0.6 },
  pressed: { opacity: 0.85 },
  openLink: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: space.xs,
    minHeight: MIN_TOUCH,
    paddingHorizontal: space.sm,
  },
  // flexGrow + flex-end: a short thread sits at the bottom by the composer, as in a messenger.
  messages: {
    flexGrow: 1,
    justifyContent: 'flex-end',
    paddingVertical: space.xl,
    paddingHorizontal: space.xxl,
    gap: space.md,
  },
  system: { alignSelf: 'center', textAlign: 'center', fontSize: 12 },
  bubble: {
    maxWidth: '70%',
    paddingVertical: 10,
    paddingHorizontal: 14,
    borderRadius: radii.tile,
    gap: 2,
  },
  theirs: { backgroundColor: light.surface, borderWidth: 1, borderColor: light.line },
  mine: { backgroundColor: light.primaryTint },
  left: { alignSelf: 'flex-start' },
  right: { alignSelf: 'flex-end' },
  cardWrap: { width: 320, maxWidth: '90%', gap: space.xs },
  photo: { width: 220, height: 220, borderRadius: radii.input },
  photoBroken: {
    alignItems: 'center',
    justifyContent: 'center',
    gap: space.xs,
    backgroundColor: light.surfaceHigh,
    overflow: 'hidden',
  },
  composer: {
    flexDirection: 'row',
    alignItems: 'flex-end',
    gap: space.md,
    paddingVertical: space.md,
    paddingHorizontal: space.xxl,
    borderTopWidth: 1,
    borderTopColor: light.line,
    backgroundColor: light.surface,
  },
  input: { flex: 1, minHeight: 48, maxHeight: 140, paddingVertical: 13 },
});
