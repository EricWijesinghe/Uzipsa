import type { MessageKey } from '@uzipsa/i18n';

export interface ConsoleSection {
  /** URL segment: /admin/<slug> */
  slug: string;
  /** Icon id in DODA's flat set. */
  icon: string;
  label: MessageKey;
  hint?: MessageKey;
  adminOnly?: boolean;
  /** A feature switch (GET /v1/admin/features) the sidebar row waits for; the route itself stays reachable. */
  feature?: string;
}

export interface ConsoleGroup {
  label: MessageKey;
  sections: readonly ConsoleSection[];
  collapsible?: boolean;
}

/**
 * Version 1 sidebar (04_화면_명세_관리자): four main screens; everything else stays, folded under 더보기, in the spec's
 * order. Rows for screens V1 does not use (파트너, 정산, 재무, 정기 청소 구독, 갱신 일정) are kept folded, not removed.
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
      { slug: 'quotes', icon: 'c_quotes', label: 'cQuoteDesk', hint: 'navHintQuotes' },
      { slug: 'marketing', icon: 'c_marketing', label: 'cMarketing', hint: 'navHintMarketing' },
      { slug: 'partners', icon: 'c_partners', label: 'cPartners', hint: 'navHintPartners' },
      { slug: 'customers', icon: 'c_customers', label: 'cCustomers', hint: 'navHintCustomers' },
      // M2.2: the row shows once feature.intake_link is on; the route shows an off notice until then.
      { slug: 'intake', icon: 'c_bookings', label: 'navIntake', hint: 'navHintIntake', feature: 'intake_link' },
      { slug: 'staff', icon: 'c_staff', label: 'cStaff', hint: 'navHintStaff', adminOnly: true },
      { slug: 'settlements', icon: 'c_payments', label: 'cSettlements', hint: 'navHintPayments' },
      { slug: 'finance', icon: 'c_payouts', label: 'fFinance', adminOnly: true },
      { slug: 'subscriptions', icon: 'c_subscriptions', label: 'cSubsTitle' },
      { slug: 'account', icon: 'c_owner_account', label: 'oaTitle', hint: 'navHintOwnerAccount', adminOnly: true },
      { slug: 'settings', icon: 'c_settings', label: 'cSetup', hint: 'navHintSettings', adminOnly: true },
      { slug: 'rules', icon: 'c_rules', label: 'rulesTab', hint: 'navHintRules', adminOnly: true },
      { slug: 'notify', icon: 'c_notify', label: 'ntNavLabel', hint: 'navHintNotify', adminOnly: true },
      { slug: 'ops', icon: 'c_monitor', label: 'cOps', hint: 'navHintOps' },
      { slug: 'audit', icon: 'c_audit', label: 'cAudit', hint: 'navHintAudit', adminOnly: true },
      { slug: 'privacy', icon: 'c_privacy', label: 'prqTitle', hint: 'navHintPrivacy' },
      { slug: 'renewals', icon: 'c_renewals', label: 'rnwTitle', hint: 'navHintRenewals', adminOnly: true },
    ],
  },
];

export const LANDING = 'inbox';

export const isAdmin = (role: string | null) => role === 'staff_admin';

/**
 * Groups as one role sees them: consultants do not get admin-only rows. With `features` (the sidebar), rows behind a
 * switch that is not on are left out too; without it (route lookup) every allowed row counts.
 */
export function groupsFor(role: string | null, features?: Record<string, boolean>): ConsoleGroup[] {
  return CONSOLE_GROUPS.map((g) => ({
    ...g,
    sections: g.sections.filter(
      (sct) => (!sct.adminOnly || isAdmin(role)) && (!features || !sct.feature || features[sct.feature] === true),
    ),
  })).filter((g) => g.sections.length > 0);
}

export function findSection(slug: string | undefined, role: string | null): ConsoleSection | undefined {
  return groupsFor(role)
    .flatMap((g) => g.sections)
    .find((sct) => sct.slug === slug);
}
