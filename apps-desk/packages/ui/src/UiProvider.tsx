import { Toast as BaseToast } from '@base-ui/react/toast';
import { Tooltip as BaseTooltip } from '@base-ui/react/tooltip';

import { Toaster } from './components/Toaster';
import { LangRoot } from './i18n/LangRoot';
import { ThemeProvider } from './theme/ThemeProvider';

import type { ReactElement, ReactNode } from 'react';

// 말풍선은 마우스를 0.5초 올리면 뜬다.
const TOOLTIP_DELAY = 500;

// 앱 맨 바깥에 한 번 두른다. 테마, 말풍선, 떠 있는 알림, 화면 언어가 이 안에서 돈다.
export function UiProvider({ children }: { readonly children: ReactNode }): ReactElement {
  return (
    <ThemeProvider>
      <BaseTooltip.Provider delay={TOOLTIP_DELAY}>
        <BaseToast.Provider>
          <LangRoot>{children}</LangRoot>
          <Toaster />
        </BaseToast.Provider>
      </BaseTooltip.Provider>
    </ThemeProvider>
  );
}
