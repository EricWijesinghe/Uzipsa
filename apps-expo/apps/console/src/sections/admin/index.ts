// Admin-only screens by section slug (nav.ts `adminOnly` rows). The only place outside tests that imports them, so the
// staff native build, which resolves this folder to src/stubs/admin, leaves them out (test/variants.test.ts checks).

import type { ComponentType } from 'react';

import AccountScreen from '../../screens/account';
import AuditScreen from '../../screens/audit';
import BannersScreen from '../../screens/banners';
import CallDeskScreen from '../../screens/call-desk';
import NotifyScreen from '../../screens/notify';
import PayoutAccountsScreen from '../../screens/payout-accounts';
import RulesScreen from '../../screens/rules';
import SettingsScreen from '../../screens/settings';
import SettlementsScreen from '../../screens/settlements';
import SmsScreen from '../../screens/sms';
import StaffScreen from '../../screens/staff';
import TeamDevicesScreen from '../../screens/team-devices';

/** Found in a bundle only when the screen map below was built in (scripts/check-console-bundles.mjs). */
export const ADMIN_MARK = '__ADMIN_ONLY__';

export const ADMIN_SCREENS: Record<string, ComponentType> = {
  banners: BannersScreen,
  staff: StaffScreen,
  settlements: SettlementsScreen,
  // 재무: payee account approvals (M2.4); settlements and payouts are their own row (settlements).
  finance: PayoutAccountsScreen,
  account: AccountScreen,
  settings: SettingsScreen,
  rules: RulesScreen,
  notify: NotifyScreen,
  sms: SmsScreen,
  audit: AuditScreen,
  'team-devices': TeamDevicesScreen,
  // M4.2: 키폰·050 (keyphones and 050 numbers).
  'call-desk': CallDeskScreen,
};
