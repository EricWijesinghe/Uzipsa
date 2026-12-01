import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useEffect, useRef, useState, type ComponentRef } from 'react';
import { KeyboardAvoidingView, Platform, ScrollView, StyleSheet, View } from 'react-native';
import { SafeAreaView } from 'react-native-safe-area-context';

import { readTeamChat, sendTeamChat, teamChat, teamChatMessages, useApi, type ChatMessage } from '@uzipsa/api';
import { useT } from '@uzipsa/i18n';
import { EmptyState, ErrorRetry, Field, light, radii, SecondaryButton, space, useToast } from '@uzipsa/ui';
import { GlassHeader } from '@uzipsa/ui/src/glass';

import { teamKeys } from '../../src/api';
import { isMine } from '../../src/comms';
import { Busy, FadeIn, T } from '../../src/kit';

/** Longest message the server takes. */
export const CHAT_MAX = 2000;
/** No live socket in the team app yet (M3.2): the open chat refetches this often. */
const POLL_MS = 15_000;

function Bubble({ m }: { m: ChatMessage }) {
  const { t } = useT();
  const mine = isMine(m);
  const body = (m.body ?? {}) as { text?: unknown };
  const text = m.kind === 'text' && typeof body.text === 'string' ? body.text : t('tmPhoto');
  return (
    <View style={[s.bubbleRow, mine ? s.right : s.left]}>
      {mine ? null : (
        <T variant="small" color={light.inkMuted}>
          {t('tmOffice')}
        </T>
      )}
      <View style={[s.bubble, mine ? s.mine : s.theirs]}>
        <T>{text}</T>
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
  const thread = useQuery({ queryKey: teamKeys.chat, queryFn: () => teamChat(api) });
  const messages = useQuery({
    queryKey: teamKeys.chatMessages,
    queryFn: () => teamChatMessages(api),
    enabled: thread.isSuccess,
    refetchInterval: POLL_MS,
  });
  const loadedAt = messages.dataUpdatedAt;
  useEffect(() => {
    // Fire and forget: a failed read mark only keeps the badge until the next load.
    if (loadedAt) readTeamChat(api).catch(() => undefined);
  }, [api, loadedAt]);
  const send = useMutation({
    mutationFn: (body: string) => sendTeamChat(api, body),
    onSuccess: () => {
      setText('');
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
          <ErrorRetry message={error(failed.error)} retryLabel={t('retry')} onRetry={() => void failed.refetch()} />
        ) : !messages.data ? (
          <Busy />
        ) : messages.data.length === 0 ? (
          <EmptyState message={t('tmChatEmpty')} />
        ) : (
          <ScrollView
            ref={list}
            style={s.grow}
            contentContainerStyle={s.messages}
            onContentSizeChange={() => list.current?.scrollToEnd({ animated: false })}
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
          <SecondaryButton
            label={t('tmSend')}
            onPress={() => send.mutate(trimmed)}
            disabled={!trimmed || send.isPending || !thread.isSuccess}
          />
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
