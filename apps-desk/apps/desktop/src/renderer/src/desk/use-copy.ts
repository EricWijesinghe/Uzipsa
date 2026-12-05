import { t, useToast } from '@desk/ui';
import { useCallback } from 'react';

// 글을 클립보드에 넣고, 넣었다고 잠깐 알린다.
export function useCopy(): (text: string, done: string) => void {
  const toast = useToast();
  return useCallback(
    (text, done) => {
      void navigator.clipboard.writeText(text).then(
        () => {
          toast(done);
        },
        () => {
          toast(t('복사하지 못했어요'), { done: false });
        },
      );
    },
    [toast],
  );
}
