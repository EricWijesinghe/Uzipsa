import '@desk/ui/styles.css';
import '../styles/appicon.css';
import '../styles/popup.css';

import { applyStoredTheme, LangRoot } from '@desk/ui';
import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';

import { PopupApp } from './PopupApp';

// 밝은 테마 하나뿐이다.
applyStoredTheme();

const container = document.getElementById('root');
if (container === null) {
  throw new Error('popup.html 에 #root 가 없다');
}

createRoot(container).render(
  <StrictMode>
    <LangRoot>
      <PopupApp bridge={window.popup} />
    </LangRoot>
  </StrictMode>,
);
