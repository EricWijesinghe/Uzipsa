import { DeskPage } from './pages/DeskPage';
import { HistoryPage } from './pages/HistoryPage';
import { SearchPage } from './pages/SearchPage';
import { SettingsPage } from './pages/SettingsPage';
import { AppShell } from './shell/AppShell';

import type { RouteObject } from 'react-router';

// 틀은 하나고, 일하는 영역만 화면마다 바뀐다.
export const routes: RouteObject[] = [
  {
    path: '/',
    element: <AppShell />,
    children: [
      { index: true, element: <DeskPage /> },
      { path: 'history', element: <HistoryPage /> },
      { path: 'search', element: <SearchPage /> },
      { path: 'settings', element: <SettingsPage /> },
    ],
  },
];
