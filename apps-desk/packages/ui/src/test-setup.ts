import '@testing-library/jest-dom/vitest';

import { cleanup } from '@testing-library/react';
import { afterEach } from 'vitest';

// 전역 afterEach 를 쓰지 않아서 Testing Library 가 스스로 화면을 치우지 못한다. 직접 치운다.
afterEach(() => {
  cleanup();
});
