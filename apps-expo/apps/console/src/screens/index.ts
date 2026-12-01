// Section slug -> screen. Slugs without a screen (견적 데스크, 파트너, 정산, 정기 청소 구독, 갱신 일정) open the
// "준비 중이에요" page, as 04_화면_명세_관리자 asks for the rows V1 keeps folded.

import { createElement, type ComponentType, type ReactElement } from 'react';

import AssignScreen from './assign';
import CrewScreen from './crew';
import CustomersScreen from './customers';
import FieldSettleScreen from './field-settle';
import InboxScreen from './inbox';
import IntakeScreen from './intake';
import LeadsScreen from './leads';
import MarketingScreen from './marketing';
import OpsScreen from './ops';
import PhoneOrdersScreen from './phone-orders';
import PriceMatrixScreen from './price-matrix';
import PricingScreen from './pricing';
import PrivacyScreen from './privacy';
import ScheduleScreen from './schedule';
import WorkersScreen from './workers';
import { ADMIN_SCREENS } from '../sections/admin';
import { DEV_SCREENS } from '../sections/dev';

// Admin-only screens come from sections/admin, which the staff native build leaves out; developer screens from
// sections/dev, which only the developer console (/dev/) builds in.
const SCREENS: Record<string, ComponentType> = {
  ...ADMIN_SCREENS,
  ...DEV_SCREENS,
  inbox: InboxScreen,
  schedule: ScheduleScreen,
  assign: AssignScreen,
  'field-settle': FieldSettleScreen,
  'phone-orders': PhoneOrdersScreen,
  pricing: PricingScreen,
  marketing: MarketingScreen,
  customers: CustomersScreen,
  intake: IntakeScreen,
  ops: OpsScreen,
  privacy: PrivacyScreen,
  leads: LeadsScreen,
  'price-matrix': PriceMatrixScreen,
  workers: WorkersScreen,
  crew: CrewScreen,
};

/** The section's screen, or null for a folded row that has none. */
export function renderScreen(slug: string): ReactElement | null {
  const screen = SCREENS[slug];
  return screen ? createElement(screen) : null;
}
