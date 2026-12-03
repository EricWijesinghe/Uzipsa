// Admin-only screens by section slug (nav.ts `adminOnly` rows). The only place outside tests that imports them, so the
// staff native build, which resolves this folder to src/stubs/admin, leaves them out (test/variants.test.ts checks).

import type { ComponentType } from 'react';

import AccountScreen from '../../screens/account';
import AuditScreen from '../../screens/audit';
import BannersScreen from '../../screens/banners';
import CallDeskScreen from '../../screens/call-desk';
import CutoverSignOffScreen from '../../screens/cutover-sign-off';
import FinanceScreen from '../../screens/finance';
import NotifyScreen from '../../screens/notify';
import RenewalsScreen from '../../screens/renewals';
import RulesScreen from '../../screens/rules';
import SettingsScreen from '../../screens/settings';
import SettlementsScreen from '../../screens/settlements';
import SmsScreen from '../../screens/sms';
import StaffScreen from '../../screens/staff';
import SubscriptionsScreen from '../../screens/subscriptions';
import TeamDevicesScreen from '../../screens/team-devices';

/** Found in a bundle only when the screen map below was built in (scripts/check-console-bundles.mjs). */
export const ADMIN_MARK = '__ADMIN_ONLY__';

export const ADMIN_SCREENS: Record<string, ComponentType> = {
  banners: BannersScreen,
  staff: StaffScreen,
  settlements: SettlementsScreen,
  // 재무: reports, tax tools and payee account approvals (M5.2b); settlements and payouts are their own row.
  finance: FinanceScreen,
  account: AccountScreen,
  settings: SettingsScreen,
  rules: RulesScreen,
  notify: NotifyScreen,
  sms: SmsScreen,
  audit: AuditScreen,
  'team-devices': TeamDevicesScreen,
  // M4.2: 키폰·050 (keyphones and 050 numbers).
  'call-desk': CallDeskScreen,
  // M7.5: the owner signs the final import run of an old system before its cutover.
  'cutover-sign-off': CutoverSignOffScreen,
  // M5.2c: ported from the previous console.
  subscriptions: SubscriptionsScreen,
  renewals: RenewalsScreen,
};
