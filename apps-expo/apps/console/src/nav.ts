import type { MessageKey } from '@uzipsa/i18n';

export interface ConsoleSection {
  /** URL segment: /admin/<slug> */
  slug: string;
  /** Icon id in DODA's flat set. */
  icon: string;
  label: MessageKey;
  hint?: MessageKey;
  adminOnly?: boolean;
}

export interface ConsoleGroup {
  label: MessageKey;
  sections: readonly ConsoleSection[];
  collapsible?: boolean;
}

/**
 * Version 1 sidebar (DODA's nav_sections.dart): four main screens, the rest folded under 더보기.
 * Left out of V1: 견적 데스크, 파트너, 정산, 재무, 정기 청소 구독, 갱신 일정 (no partner app, no subscriptions).
 */
export const CONSOLE_GROUPS: readonly ConsoleGroup[] = [
  {
    label: 'navGroupMain',
    sections: [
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
      { slug: 'marketing', icon: 'c_marketing', label: 'cMarketing', hint: 'navHintMarketing' },
      { slug: 'customers', icon: 'c_customers', label: 'cCustomers', hint: 'navHintCustomers' },
      { slug: 'staff', icon: 'c_staff', label: 'cStaff', hint: 'navHintStaff', adminOnly: true },
      { slug: 'account', icon: 'c_owner_account', label: 'oaTitle', hint: 'navHintOwnerAccount', adminOnly: true },
      { slug: 'settings', icon: 'c_settings', label: 'cSetup', hint: 'navHintSettings', adminOnly: true },
      { slug: 'rules', icon: 'c_rules', label: 'rulesTab', hint: 'navHintRules', adminOnly: true },
      { slug: 'notify', icon: 'c_notify', label: 'ntNavLabel', hint: 'navHintNotify', adminOnly: true },
      { slug: 'ops', icon: 'c_monitor', label: 'cOps' },
      { slug: 'audit', icon: 'c_audit', label: 'cAudit', adminOnly: true },
      { slug: 'privacy', icon: 'c_privacy', label: 'prqTitle' },
    ],
  },
];

export const LANDING = 'inbox';

export const isAdmin = (role: string | null) => role === 'staff_admin';

/** Groups as one role sees them: consultants do not get admin-only rows. */
export function groupsFor(role: string | null): ConsoleGroup[] {
  return CONSOLE_GROUPS.map((g) => ({
    ...g,
    sections: g.sections.filter((sct) => !sct.adminOnly || isAdmin(role)),
  })).filter((g) => g.sections.length > 0);
}

export function findSection(slug: string | undefined, role: string | null): ConsoleSection | undefined {
  return groupsFor(role)
    .flatMap((g) => g.sections)
    .find((sct) => sct.slug === slug);
}
