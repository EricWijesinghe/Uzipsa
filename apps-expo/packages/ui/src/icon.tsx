import { Image } from 'expo-image';

import { icons, type IconId } from './icons';

/** Ids the server or the screens use that share another icon's art. */
const ALIAS: Record<string, IconId> = {
  svc_living: 'group_resident_clean',
  svc_appliance: 'group_appliance_clean',
  group_move_clean: 'svc_move',
  c_banner: 'c_marketing',
  // Each side-menu entry keeps its own picture: no two rows of the console menu share one.
  c_owner_account: 'manager_avatar',
  c_audit: 'notice_pin',
  c_privacy: 'menu_privacy',
  c_rules: 'menu_terms',
  c_notify: 'news_megaphone',
  c_renewals: 'menu_subscriptions',
  c_phone_orders: 'chat_hours',
};

/** An office's own icon: the public link the server sends in place of a bundled key. */
export const isRemoteIcon = (id: string) => /^https?:\/\//.test(id);

export function iconSource(id: string): number | { uri: string } | null {
  if (isRemoteIcon(id)) return { uri: id };
  if (id in icons) return icons[id as IconId];
  const alias = ALIAS[id];
  return alias ? icons[alias] : null;
}

/**
 * DODA's flat art, or an office's own icon by its link. An unknown id renders an empty box of the same size, so
 * layouts never jump.
 */
export function Icon({ id, size = 32, label }: { id: string; size?: number; label?: string }) {
  const source = iconSource(id);
  return (
    <Image
      source={source ?? undefined}
      style={{ width: size, height: size }}
      contentFit="contain"
      accessible={label !== undefined}
      accessibilityLabel={label}
    />
  );
}
