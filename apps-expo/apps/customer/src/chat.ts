import { useQueryClient } from '@tanstack/react-query';
import { useRouter } from 'expo-router';

import { createThread, listThreads, queryKeys, useApi } from '@uzipsa/api';
import { useT } from '@uzipsa/i18n';
import { useToast } from '@uzipsa/ui';

import { requireSignIn } from './sign-in';

/**
 * Opens the chat for a booking (its own thread, known or looked up) or a topic (a service code or `other`): the
 * existing thread when there is one, else a new one. Guests sign in first.
 */
export function useOpenChat() {
  const api = useApi();
  const router = useRouter();
  const queryClient = useQueryClient();
  const toast = useToast();
  const { error } = useT();
  return async (topic: string, bookingId?: string | null, threadId?: string | null) => {
    if (!(await requireSignIn(router, api.session, 'chat'))) return;
    if (threadId) return router.push(`/chat/${threadId}`);
    try {
      const threads = (await listThreads(api)).items;
      const found = bookingId ? threads.find((th) => th.booking_id === bookingId) : undefined;
      const thread = found ?? (await createThread(api, topic, bookingId ?? undefined));
      void queryClient.invalidateQueries({ queryKey: queryKeys.chat });
      router.push(`/chat/${thread.id}`);
    } catch (e) {
      toast(error(e));
    }
  };
}
