import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { Image } from 'expo-image';
import { useIsFocused } from 'expo-router';
import { useEffect, useRef, useState, type ComponentRef } from 'react';
import {
  KeyboardAvoidingView,
  Platform,
  ScrollView,
  StyleSheet,
  View,
  type NativeScrollEvent,
  type NativeSyntheticEvent,
} from 'react-native';
import { SafeAreaView } from 'react-native-safe-area-context';

import { readTeamChat, sendTeamChat, teamChat, teamChatMessages, useApi, type ChatMessage } from '@uzipsa/api';
import { useT } from '@uzipsa/i18n';
import { EmptyState, ErrorRetry, Field, light, radii, space, useToast } from '@uzipsa/ui';
import { GlassHeader } from '@uzipsa/ui/src/glass';

import { teamKeys } from '../../src/api';
import { isMine } from '../../src/comms';
import { BigButton, Busy, FadeIn, T } from '../../src/kit';

/** Longest message the server takes. */
export const CHAT_MAX = 2000;
/** No live socket in the team app yet (M3.2): the chat refetches this often while its tab is in front. */
const POLL_MS = 15_000;
const PHOTO_SIZE = 200;
/** How near the end (px) still counts as reading the newest line, so a new one scrolls into view. */
const NEAR_END = 48;

function Bubble({ m }: { m: ChatMessage }) {
  const { t } = useT();
  const mine = isMine(m);
  const body = (m.body ?? {}) as { text?: unknown; url?: unknown };
  // A system or card line (배정이 변경되었습니다) carries its own text; only a photo without words reads 사진.
  const text =
    typeof body.text === 'string' && body.text ? body.text : m.kind === 'photo' ? t('tmPhoto') : t('tmChatOther');
  const url = m.kind === 'photo' && typeof body.url === 'string' ? body.url : null;
  return (
    <View
      style={[s.bubbleRow, mine ? s.right : s.left]}
      accessible
      accessibilityLabel={`${mine ? t('tmMe') : t('tmOffice')}: ${text}`}
    >
      {mine ? null : (
        <T variant="small" color={light.inkMuted}>
          {t('tmOffice')}
        </T>
      )}
      <View style={[s.bubble, mine ? s.mine : s.theirs]}>
        {url ? <Image source={{ uri: url }} style={s.photo} contentFit="cover" /> : <T>{text}</T>}
      </View>
    </View>
  );
}

/** 채팅: the caller's one thread with the office. Text only; the office answers from the console's 팀 screen. */
export default function Chat() {
  const api = useApi();
  const queryClient = useQueryClient();
  const toast = useToast();
  const { t, error } = useT();
  const [text, setText] = useState('');
  const list = useRef<ComponentRef<typeof ScrollView>>(null);
  const atEnd = useRef(true);
  const shown = useRef(false);
  // The tab stays mounted after the first visit: poll and mark read only while it is in front.
  const focused = useIsFocused();
  const poll = focused ? POLL_MS : false;
  const thread = useQuery({ queryKey: teamKeys.chat, queryFn: () => teamChat(api), refetchInterval: poll });
  const messages = useQuery({
    queryKey: teamKeys.chatMessages,
    queryFn: () => teamChatMessages(api),
    enabled: thread.isSuccess,
    refetchInterval: poll,
  });
  const unread = thread.data?.unread_member ?? 0;
  useEffect(() => {
    if (!focused || unread === 0) return;
    // A failed read mark only keeps the badge until the next load.
    readTeamChat(api)
      .then(() => queryClient.invalidateQueries({ queryKey: teamKeys.chat }))
      .catch(() => undefined);
  }, [api, focused, unread, queryClient]);
  const onScroll = ({ nativeEvent: e }: NativeSyntheticEvent<NativeScrollEvent>) => {
    atEnd.current = e.contentOffset.y + e.layoutMeasurement.height >= e.contentSize.height - NEAR_END;
  };
  const send = useMutation({
    mutationFn: (body: string) => sendTeamChat(api, body),
    onSuccess: () => {
      setText('');
      atEnd.current = true;
      void queryClient.invalidateQueries({ queryKey: teamKeys.chatMessages });
    },
    onError: (e) => toast(error(e)),
  });
  const trimmed = text.trim();
  const failed = thread.isError ? thread : messages.isError ? messages : null;

  return (
    <SafeAreaView style={s.screen} edges={['top', 'left', 'right']}>
      <GlassHeader style={s.header}>
        <T variant="title" accessibilityRole="header">
          {t('tmChatTitle')}
        </T>
      </GlassHeader>
      <KeyboardAvoidingView style={s.grow} behavior={Platform.OS === 'ios' ? 'padding' : undefined}>
        {failed ? (
          // Fills the space like the list would, so the composer stays at the bottom.
          <View style={s.grow}>
            <ErrorRetry message={error(failed.error)} retryLabel={t('retry')} onRetry={() => void failed.refetch()} />
          </View>
        ) : !messages.data ? (
          <Busy />
        ) : messages.data.length === 0 ? (
          <FadeIn style={s.grow}>
            <EmptyState message={t('tmChatEmpty')} />
          </FadeIn>
        ) : (
          <ScrollView
            ref={list}
            style={s.grow}
            contentContainerStyle={s.messages}
            onScroll={onScroll}
            scrollEventThrottle={100}
            // Follows new lines only while the reader is at the end; someone reading back is left in place.
            onContentSizeChange={() => {
              // The first page opens at the end; later lines glide in.
              if (atEnd.current) list.current?.scrollToEnd({ animated: shown.current });
              shown.current = true;
            }}
          >
            {messages.data.map((m) => (
              <FadeIn key={m.id}>
                <Bubble m={m} />
              </FadeIn>
            ))}
          </ScrollView>
        )}
        <View style={s.composer}>
          <View style={s.grow}>
            <Field
              accessibilityLabel={t('tmChatInput')}
              placeholder={t('tmChatInput')}
              value={text}
              onChangeText={setText}
              maxLength={CHAT_MAX}
              multiline
            />
          </View>
          <View style={s.send}>
            <BigButton
              label={t('tmSend')}
              onPress={() => send.mutate(trimmed)}
              disabled={!trimmed || !thread.isSuccess}
              busy={send.isPending}
            />
          </View>
        </View>
      </KeyboardAvoidingView>
    </SafeAreaView>
  );
}

const s = StyleSheet.create({
  screen: { flex: 1, backgroundColor: light.canvas },
  header: { minHeight: 60, paddingHorizontal: space.gutter, flexDirection: 'row', alignItems: 'center' },
  grow: { flex: 1 },
  messages: { padding: space.gutter, gap: space.md },
  bubbleRow: { gap: space.xs, maxWidth: '85%' },
  left: { alignSelf: 'flex-start' },
  right: { alignSelf: 'flex-end' },
  bubble: {
    borderRadius: radii.card,
    borderCurve: 'continuous',
    paddingHorizontal: space.lg,
    paddingVertical: space.md,
  },
  mine: { backgroundColor: light.primaryTint },
  photo: { width: PHOTO_SIZE, height: PHOTO_SIZE, borderRadius: radii.chip },
  send: { minWidth: 96 },
  theirs: { backgroundColor: light.surface, borderWidth: StyleSheet.hairlineWidth, borderColor: light.line },
  composer: {
    flexDirection: 'row',
    alignItems: 'flex-end',
    gap: space.sm,
    paddingHorizontal: space.gutter,
    paddingTop: space.sm,
    // Room for the floating tab bar.
    paddingBottom: space.huge * 2,
    backgroundColor: light.canvas,
  },
});
