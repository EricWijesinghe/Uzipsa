import { Button, Icon, t } from '@desk/ui';

import type { ReactElement } from 'react';

export interface LoadFailedProps {
  // 무엇을 못 받았는지("통화를 불러오지 못했어요").
  readonly title?: string;
  readonly onRetry: () => void;
}

// 받아 오지 못했을 때. 스스로 다시 받지 않으므로 단추를 둔다.
export function LoadFailed({ title, onRetry }: LoadFailedProps): ReactElement {
  return (
    <div className="empty" role="alert">
      <Icon name="alert" size={24} />
      <div className="empty__title">{title ?? t('통화를 불러오지 못했어요')}</div>
      <Button size="s" className="list-retry" onClick={onRetry}>
        {t('다시 불러오기')}
      </Button>
    </div>
  );
}
