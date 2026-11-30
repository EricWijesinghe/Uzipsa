// Section slug -> screen. Slugs without a screen (견적 데스크, 파트너, 정산, 재무, 정기 청소 구독, 갱신 일정) open the
// "준비 중이에요" page, as 04_화면_명세_관리자 asks for the rows V1 keeps folded.

import { createElement, type ComponentType, type ReactElement } from 'react';

import AccountScreen from './account';
import AuditScreen from './audit';
import BannersScreen from './content';
import CustomersScreen from './customers';
import InboxScreen from './inbox';
import LeadsScreen from './leads';
import MarketingScreen from './marketing';
import NotifyScreen from './notify';
import OpsScreen from './ops';
import PriceMatrixScreen from './price-matrix';
import PricingScreen from './pricing';
import PrivacyScreen from './privacy';
import RulesScreen from './rules';
import ScheduleScreen from './schedule';
import SettingsScreen from './settings';
import StaffScreen from './staff';

const SCREENS: Record<string, ComponentType> = {
  inbox: InboxScreen,
  schedule: ScheduleScreen,
  pricing: PricingScreen,
  banners: BannersScreen,
  marketing: MarketingScreen,
  customers: CustomersScreen,
  staff: StaffScreen,
  account: AccountScreen,
  settings: SettingsScreen,
  rules: RulesScreen,
  notify: NotifyScreen,
  ops: OpsScreen,
  audit: AuditScreen,
  privacy: PrivacyScreen,
  leads: LeadsScreen,
  'price-matrix': PriceMatrixScreen,
};

/** The section's screen, or null for a folded row that has none. */
export function renderScreen(slug: string): ReactElement | null {
  const screen = SCREENS[slug];
  return screen ? createElement(screen) : null;
}
