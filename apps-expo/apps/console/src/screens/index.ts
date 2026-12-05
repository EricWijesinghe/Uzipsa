// Section slug -> screen. Slugs without a screen (파트너) open the "준비 중이에요" page, as 04_화면_명세_관리자 asks
// for the rows V1 keeps folded.

import { createElement, type ComponentType, type ReactElement } from 'react';

import AssignScreen from './assign';
import CallsScreen from './calls';
import CrewScreen from './crew';
import CustomersScreen from './customers';
import FieldSettleScreen from './field-settle';
import HomeScreen from './home';
import InboxScreen from './inbox';
import IntakeScreen from './intake';
import LeadsScreen from './leads';
import LicensesScreen from './licenses';
import MarketingScreen from './marketing';
import OpsScreen from './ops';
import PhoneOrdersScreen from './phone-orders';
import PriceMatrixScreen from './price-matrix';
import PricingScreen from './pricing';
import PrivacyScreen from './privacy';
import QuotesScreen from './quotes';
import ScheduleScreen from './schedule';
import VaultScreen from './vault';
import WorkersScreen from './workers';
import { ADMIN_SCREENS } from '../sections/admin';
import { DEV_SCREENS } from '../sections/dev';

// Admin-only screens come from sections/admin, which the staff native build leaves out; developer screens from
// sections/dev, which only the developer console (/dev/) builds in.
const SCREENS: Record<string, ComponentType> = {
  ...ADMIN_SCREENS,
  ...DEV_SCREENS,
  home: HomeScreen,
  inbox: InboxScreen,
  licenses: LicensesScreen,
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
  calls: CallsScreen,
  // M5.2c: ported from the previous console.
  quotes: QuotesScreen,
  // M10.4: every staff rank reads; admins edit (the screen asks the role).
  vault: VaultScreen,
};

/** The section's screen, or null for a folded row that has none. */
export function renderScreen(slug: string): ReactElement | null {
  const screen = SCREENS[slug];
  return screen ? createElement(screen) : null;
}
