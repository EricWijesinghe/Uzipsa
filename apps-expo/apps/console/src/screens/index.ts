// Section slug -> screen. Slugs without a screen (견적 데스크, 파트너, 정산, 정기 청소 구독, 갱신 일정) open the
// "준비 중이에요" page, as 04_화면_명세_관리자 asks for the rows V1 keeps folded.

import { createElement, type ComponentType, type ReactElement } from 'react';

// shortcut: dev sections in all bundles, stub them per APP_VARIANT in M5.1 (the server guard holds meanwhile).
import ServerScreen from '../sections/dev/server';
import SetupWizardScreen from '../sections/dev/setup';

import AccountScreen from './account';
import AssignScreen from './assign';
import AuditScreen from './audit';
import BannersScreen from './content';
import CrewScreen from './crew';
import CustomersScreen from './customers';
import FieldSettleScreen from './field-settle';
import InboxScreen from './inbox';
import IntakeScreen from './intake';
import LeadsScreen from './leads';
import MarketingScreen from './marketing';
import NotifyScreen from './notify';
import OpsScreen from './ops';
import PayoutAccountsScreen from './payout-accounts';
import PhoneOrdersScreen from './phone-orders';
import PriceMatrixScreen from './price-matrix';
import PricingScreen from './pricing';
import PrivacyScreen from './privacy';
import RulesScreen from './rules';
import ScheduleScreen from './schedule';
import SettingsScreen from './settings';
import SmsScreen from './sms';
import StaffScreen from './staff';
import TeamDevicesScreen from './team-devices';
import WorkersScreen from './workers';

const SCREENS: Record<string, ComponentType> = {
  inbox: InboxScreen,
  schedule: ScheduleScreen,
  assign: AssignScreen,
  'field-settle': FieldSettleScreen,
  'phone-orders': PhoneOrdersScreen,
  pricing: PricingScreen,
  banners: BannersScreen,
  marketing: MarketingScreen,
  customers: CustomersScreen,
  intake: IntakeScreen,
  staff: StaffScreen,
  // 재무: payee account approvals (M2.4); payouts themselves are still in the previous console.
  finance: PayoutAccountsScreen,
  account: AccountScreen,
  settings: SettingsScreen,
  rules: RulesScreen,
  notify: NotifyScreen,
  sms: SmsScreen,
  ops: OpsScreen,
  audit: AuditScreen,
  privacy: PrivacyScreen,
  leads: LeadsScreen,
  'price-matrix': PriceMatrixScreen,
  'team-devices': TeamDevicesScreen,
  workers: WorkersScreen,
  crew: CrewScreen,
  // Developer variant (M5.2d): listed and routed for the developer only (nav.ts devOnly).
  server: ServerScreen,
  setup: SetupWizardScreen,
};

/** The section's screen, or null for a folded row that has none. */
export function renderScreen(slug: string): ReactElement | null {
  const screen = SCREENS[slug];
  return screen ? createElement(screen) : null;
}
