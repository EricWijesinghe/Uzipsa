import type { MessageKey } from '@uzipsa/i18n';

import { ADMIN_BUILD } from './sections/admin/build';
import { DEV_BUILD } from './sections/dev/build';

export interface ConsoleSection {
  /** URL segment: /admin/<slug> */
  slug: string;
  /** Icon id in DODA's flat set. */
  icon: string;
  label: MessageKey;
  hint?: MessageKey;
  adminOnly?: boolean;
  /** Developer variant (plan §5): listed and routed only for the developer (`viewer_is_developer`). */
  devOnly?: boolean;
  /** Listed only while this server switch (`feature.<name>`) is on (GET /v1/admin/features). */
  feature?: string;
  /** The route stays reachable while `feature` is off: the screen says so itself. Otherwise the route waits for the switch. */
  routeOpen?: boolean;
}

export interface ConsoleGroup {
  label: MessageKey;
  sections: readonly ConsoleSection[];
  collapsible?: boolean;
}

/**
 * Version 1 sidebar (design v1.9 k00): 상담함 · 예약 일정 · 서비스 가격 · 배너, under 홈 (the owner's home dashboard,
 * left out while 운영 규칙 says the console opens on 상담함); everything else stays, folded under 더보기. Rows V1 does not
 * use are kept folded, not removed; switched rows and the developer's rows stay hidden until their switch or flag says
 * otherwise.
 */
export const CONSOLE_GROUPS: readonly ConsoleGroup[] = [
  {
    label: 'navGroupMain',
    sections: [
      { slug: 'home', icon: 'c_dashboard', label: 'navHome', hint: 'navHintHome' },
      { slug: 'inbox', icon: 'c_chat', label: 'cInbox', hint: 'navHintChat' },
      { slug: 'schedule', icon: 'c_bookings', label: 'navSchedule', hint: 'navHintBookings' },
      { slug: 'pricing', icon: 'c_pricing', label: 'navPrices', hint: 'navHintPricing' },
      { slug: 'banners', icon: 'c_banner', label: 'navBanners', hint: 'navHintBanner', adminOnly: true },
    ],
  },
  {
    label: 'navGroupMore',
    collapsible: true,
    sections: [
      // Design v1.9 (k00) order first; rows it does not draw follow.
      { slug: 'quotes', icon: 'c_quotes', label: 'cQuoteDesk', hint: 'navHintQuotes' },
      { slug: 'marketing', icon: 'c_marketing', label: 'cMarketing', hint: 'navHintMarketing' },
      { slug: 'partners', icon: 'c_partners', label: 'cPartners', hint: 'navHintPartners' },
      { slug: 'customers', icon: 'c_customers', label: 'cCustomers', hint: 'navHintCustomers' },
      { slug: 'staff', icon: 'c_staff', label: 'cStaff', hint: 'navHintStaff', adminOnly: true },
      // M5.2a: every settlement and payout route is admin rank on the server.
      { slug: 'settlements', icon: 'c_payments', label: 'cSettlements', hint: 'navHintSettlements', adminOnly: true },
      { slug: 'finance', icon: 'c_payouts', label: 'fFinance', hint: 'navHintFinance', adminOnly: true },
      // Admin-only like its server routes (GET /v1/admin/subscriptions is ADMIN).
      {
        slug: 'subscriptions',
        icon: 'c_subscriptions',
        label: 'cSubsTitle',
        hint: 'navHintSubscriptions',
        adminOnly: true,
      },
      { slug: 'account', icon: 'c_owner_account', label: 'oaTitle', hint: 'navHintOwnerAccount', adminOnly: true },
      { slug: 'settings', icon: 'c_settings', label: 'cSetup', hint: 'navHintSettings', adminOnly: true },
      { slug: 'rules', icon: 'c_rules', label: 'rulesTab', hint: 'navHintRules', adminOnly: true },
      { slug: 'notify', icon: 'c_notify', label: 'ntNavLabel', hint: 'navHintNotify', adminOnly: true },
      { slug: 'ops', icon: 'c_monitor', label: 'cOps', hint: 'navHintOps' },
      { slug: 'audit', icon: 'c_audit', label: 'cAudit', hint: 'navHintAudit', adminOnly: true },
      { slug: 'privacy', icon: 'c_privacy', label: 'prqTitle', hint: 'navHintPrivacy' },
      { slug: 'renewals', icon: 'c_renewals', label: 'rnwTitle', hint: 'navHintRenewals', adminOnly: true },
      { slug: 'leads', icon: 'c_customers', label: 'ldTitle', hint: 'navHintLeads' },
      { slug: 'price-matrix', icon: 'c_pricing', label: 'pmTitle', hint: 'navHintPriceMatrix' },
      { slug: 'sms', icon: 'c_notify', label: 'smsNavLabel', hint: 'navHintSms', adminOnly: true },
      // Switch-gated rows go last: appearing once the switches load, they push no row down.
      // M2.2: the row shows once feature.intake_link is on; the route shows an off notice until then.
      {
        slug: 'intake',
        icon: 'c_bookings',
        label: 'navIntake',
        hint: 'navHintIntake',
        feature: 'intake_link',
        routeOpen: true,
      },
      // Not used in V1 (assignment happens outside the system): listed only while feature.team_app is on.
      {
        slug: 'assign',
        icon: 'c_partners',
        label: 'asgTitle',
        hint: 'navHintAssign',
        feature: 'team_app',
        routeOpen: true,
      },
      {
        slug: 'field-settle',
        icon: 'c_payments',
        label: 'navFieldSettle',
        hint: 'navHintFieldSettle',
        feature: 'team_app',
        routeOpen: true,
      },
      { slug: 'phone-orders', icon: 'c_phone_orders', label: 'phnTitle', hint: 'phnHint', feature: 'phone_orders' },
      // M3.1: team leaders' and workers' phones; the office approves a new one or cuts off a lost one.
      {
        slug: 'team-devices',
        icon: 'menu_version',
        label: 'navTeamDevices',
        hint: 'navHintTeamDevices',
        adminOnly: true,
        feature: 'team_app',
      },
      {
        slug: 'workers',
        icon: 'manager_avatar',
        label: 'wkTitle',
        hint: 'navHintWorkers',
        feature: 'team_app',
        routeOpen: true,
      },
      // M3.5: crew stats, crew chat and crew notices, while feature.team_app is on (the screen says so while off).
      {
        slug: 'crew',
        icon: 'c_partners',
        label: 'crwTitle',
        hint: 'navHintCrew',
        feature: 'team_app',
        routeOpen: true,
      },
      // M4.2: the call desk (live board, call log, numbers, order attribution) and, for admins, keyphones and 050 numbers.
      {
        slug: 'calls',
        icon: 'c_phone_orders',
        label: 'clTitle',
        hint: 'navHintCalls',
        feature: 'call_desk',
        routeOpen: true,
      },
      {
        slug: 'call-desk',
        icon: 'c_settings',
        label: 'cdTitle',
        hint: 'navHintCallDesk',
        adminOnly: true,
        feature: 'call_desk',
        routeOpen: true,
      },
      // M10.4: the shared company vault; the developer opens the route while it is off (the self-test round trip).
      {
        slug: 'vault',
        icon: 'c_privacy',
        label: 'navVault',
        hint: 'navHintVault',
        feature: 'company_vault',
        routeOpen: true,
      },
      // M7.5: the owner's sign-off of each old system's final import run, while feature.cutover_tools is on.
      {
        slug: 'cutover-sign-off',
        icon: 'c_audit',
        label: 'cutSignTitle',
        hint: 'navHintCutSign',
        adminOnly: true,
        feature: 'cutover_tools',
      },
      // M5.2d: the server updates and the setup wizard of the previous console, for the developer only.
      { slug: 'server', icon: 'c_monitor', label: 'navServer', hint: 'navHintServer', devOnly: true },
      { slug: 'setup', icon: 'c_settings', label: 'navSetupWizard', hint: 'navHintSetupWizard', devOnly: true },
      { slug: 'cutover', icon: 'c_monitor', label: 'cutTitle', hint: 'navHintCutover', devOnly: true },
      { slug: 'glass-preview', icon: 'c_settings', label: 'gpTitle', hint: 'gpHint', devOnly: true },
    ],
  },
];

/** Opened from the foot of the side menu, not listed in it (design v1.9 x05). */
export const FOOT_SECTIONS: readonly ConsoleSection[] = [
  { slug: 'licenses', icon: 'c_settings', label: 'moreLicenses', hint: 'navHintLicenses' },
];

/** Where signing in lands: 홈, which goes on to 상담함 when the console_home setting says so. */
export const LANDING = 'home';

/** The console_home setting (운영 규칙) as GET /v1/admin/dashboard answers it: 상담함 instead of the home dashboard. */
export const homeOff = (consoleHome: string | undefined) => consoleHome === 'inbox';

/** An admin, in a build that has the admin screens (the staff native app has none: admins sign in as staff there). */
export const isAdmin = (role: string | null) => ADMIN_BUILD && role === 'staff_admin';

/** The switches as GET /v1/admin/features answers them; missing means off. */
export type Features = Record<string, boolean> | undefined;

/** Whether this viewer may open the section by role: admin-only rows need an admin, developer rows the developer. */
const allowed = (sct: ConsoleSection, role: string | null, developer: boolean) =>
  (!sct.adminOnly || isAdmin(role)) && (!sct.devOnly || (DEV_BUILD && developer && isAdmin(role)));

/**
 * Groups as one role sees them: consultants do not get admin-only rows, only the developer gets developer rows;
 * switched rows show only when their switch is on.
 */
export function groupsFor(
  role: string | null,
  features?: Features,
  developer = false,
  consoleHome?: string,
): ConsoleGroup[] {
  return CONSOLE_GROUPS.map((g) => ({
    ...g,
    sections: g.sections.filter(
      (sct) =>
        allowed(sct, role, developer) &&
        (!sct.feature || features?.[sct.feature] === true) &&
        !(sct.slug === 'home' && homeOff(consoleHome)),
    ),
  })).filter((g) => g.sections.length > 0);
}

/** Whether the slug names a section behind a switch or the developer flag: its link waits for them before giving up. */
export const isGated = (slug: string | undefined) =>
  CONSOLE_GROUPS.some((g) =>
    g.sections.some((sct) => sct.slug === slug && (sct.feature !== undefined || sct.devOnly === true)),
  );

export function findSection(
  slug: string | undefined,
  role: string | null,
  features?: Features,
  developer = false,
): ConsoleSection | undefined {
  return [...CONSOLE_GROUPS.flatMap((g) => g.sections), ...FOOT_SECTIONS].find(
    (sct) =>
      sct.slug === slug &&
      allowed(sct, role, developer) &&
      (!sct.feature || sct.routeOpen === true || features?.[sct.feature] === true),
  );
}
