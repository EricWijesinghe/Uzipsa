// 공용 계정 (M10.4, feature.company_vault): the logins the office shared with this leader's crew or the whole team.
// Read-only; a password shows on a press, is recorded on the server, and hides again after REVEAL_SECONDS. While the
// switch is off the server answers 404 and the card stays away.

import { useQuery } from '@tanstack/react-query';
import { useEffect, useState } from 'react';
import { StyleSheet, View } from 'react-native';

import { isApiError, teamRevealVaultItem, teamVaultItems, useApi, type VaultItem } from '@uzipsa/api';
import { useT } from '@uzipsa/i18n';
import { EmptyState, light, space, useToast } from '@uzipsa/ui';

import { Card, SoftButton, T } from './kit';

export const REVEAL_SECONDS = 30;
const VAULT_KEY = ['team', 'vault'] as const;

/** Off answers 404 and another role 403: the 더보기 row shows only once this succeeds. */
export function useTeamVault(enabled = true) {
  const api = useApi();
  return useQuery({ queryKey: VAULT_KEY, queryFn: () => teamVaultItems(api), retry: false, enabled });
}

export function TeamVaultCard() {
  const { t } = useT();
  const items = useTeamVault();
  if (items.isError && isApiError(items.error, 'not_found')) return null;
  const list = items.data?.items ?? [];
  if (list.length === 0) return items.isSuccess ? <EmptyState message={t('vltEmpty')} /> : null;
  // The screen's title already names the page: the hint, then one card per login, evenly spaced.
  return (
    <View style={s.list}>
      <T variant="small" color={light.inkMuted}>
        {t('vltTeamHint')}
      </T>
      {list.map((it) => (
        <Card key={it.id}>
          <VaultLine item={it} />
        </Card>
      ))}
    </View>
  );
}

function VaultLine({ item }: { item: VaultItem }) {
  const api = useApi();
  const { t, error } = useT();
  const toast = useToast();
  // The shown password and its seconds left: one tick a second, gone at 0.
  const [shown, setShown] = useState<{ secret: string; left: number } | null>(null);
  const [busy, setBusy] = useState(false);
  useEffect(() => {
    if (shown === null) return undefined;
    const timer = setTimeout(() => setShown((h) => (h && h.left > 1 ? { ...h, left: h.left - 1 } : null)), 1000);
    return () => clearTimeout(timer);
  }, [shown]);
  const show = async () => {
    setBusy(true);
    try {
      const out = await teamRevealVaultItem(api, item.id);
      if (out.secret !== undefined) setShown({ secret: out.secret, left: REVEAL_SECONDS });
    } catch (e) {
      toast(error(e));
    } finally {
      setBusy(false);
    }
  };
  return (
    <View style={s.line}>
      <T weight="700">{item.title}</T>
      {item.username || item.url ? (
        <T color={light.inkSoft} selectable>
          {[item.username, item.url].filter(Boolean).join(' · ')}
        </T>
      ) : null}
      {shown ? (
        <>
          <T variant="title" selectable accessibilityLabel={item.title}>
            {shown.secret}
          </T>
          <T variant="small" color={light.inkMuted}>
            {t('vltHidesIn', { n: shown.left })}
          </T>
        </>
      ) : (
        <SoftButton label={t('vltShow')} onPress={() => void show()} disabled={busy} />
      )}
    </View>
  );
}

const s = StyleSheet.create({
  list: { gap: space.lg },
  line: { gap: space.xs },
});
