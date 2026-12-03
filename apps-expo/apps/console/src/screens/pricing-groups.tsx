// 상품 묶음 (k08b): the four big menus of the customer home. Title (ko/en), order, shown or hidden, what a tap does
// (move questions, a list, or one service directly) and the member services in the order the apps show them.

import { useState } from 'react';
import { StyleSheet, View } from 'react-native';

import {
  adminServiceGroups,
  adminServices,
  isApiError,
  updateServiceGroup,
  useApi,
  useSession,
  type Json,
} from '@uzipsa/api';
import type { ServiceGroup } from '@uzipsa/domain';
import { useT, type MessageKey } from '@uzipsa/i18n';
import { FilterChips, Icon, Txt, light, space, useToast } from '@uzipsa/ui';
import { GlassDialog, useHeld } from '@uzipsa/ui/src/glass';

import { IconPicker } from '../icon-picker';
import { DialogScroll, LabeledField, Loaded, Muted, toInt, ToggleRow, useAdmin, useRun } from '../kit';
import { isAdmin } from '../nav';
import { Table, Td, Tr } from './table';

export const CHOOSERS = ['move', 'list', 'direct'] as const;
export const HOME_TYPES = ['one_two_room', 'apartment', 'villa_house'] as const;
const TITLE_MAX = 40;
const ORDER_MAX = 99;

export interface GroupDraft {
  code: string;
  titleKo: string;
  titleEn: string;
  order: string;
  active: boolean;
  icon: string;
  chooser: string;
  members: string[];
  newService: string | null;
  oldService: string | null;
  homeTypes: string[];
}

export function groupDraft(g: ServiceGroup): GroupDraft {
  const config = (g.config ?? {}) as { build_age?: { new?: string; old?: string }; home_types?: string[] };
  return {
    code: g.code,
    titleKo: g.title?.ko ?? '',
    titleEn: g.title?.en ?? '',
    order: String(g.sort_order ?? 0),
    active: g.active ?? true,
    icon: g.icon || 'svc_move',
    chooser: g.chooser || 'list',
    members: [...(g.services ?? [])],
    newService: config.build_age?.new ?? null,
    oldService: config.build_age?.old ?? null,
    homeTypes: [...(config.home_types ?? [])],
  };
}

const titleOk = (s: string) => s.trim() !== '' && s.trim().length <= TITLE_MAX;

/** First problem with the draft, or null when it can be saved (same rules as the server). */
export function groupProblem(d: GroupDraft): MessageKey | null {
  if (!titleOk(d.titleKo) || !titleOk(d.titleEn)) return 'cgGroupErrTitle';
  const order = toInt(d.order);
  if (order === null || order < 0 || order > ORDER_MAX) return 'cgGroupErrOrder';
  if (d.members.length === 0) return 'cgGroupErrMembers';
  if (d.chooser === 'direct' && d.members.length !== 1) return 'cgGroupErrDirect';
  if (d.chooser === 'move') {
    const ready =
      !!d.newService &&
      !!d.oldService &&
      d.members.includes(d.newService) &&
      d.members.includes(d.oldService) &&
      d.homeTypes.length > 0;
    if (!ready) return 'cgGroupErrMove';
  }
  return null;
}

/** PUT body; only the move chooser carries a config. */
export const groupBody = (d: GroupDraft): Json => ({
  title: { ko: d.titleKo.trim(), en: d.titleEn.trim() },
  sort_order: toInt(d.order) ?? 0,
  active: d.active,
  icon: d.icon,
  chooser: d.chooser,
  services: d.members,
  config:
    d.chooser === 'move'
      ? {
          build_age: { new: d.newService, old: d.oldService },
          home_types: HOME_TYPES.filter((h) => d.homeTypes.includes(h)),
        }
      : {},
});

/** Server refusal codes with their own copy. */
export const GROUP_ERRORS: Record<string, MessageKey> = {
  invalid_group_title: 'cgGroupErrTitle',
  invalid_group_order: 'cgGroupErrOrder',
  invalid_group_icon: 'cgGroupErrIcon',
  service_in_other_group: 'cgGroupErrOtherGroup',
  invalid_group_config: 'cgGroupErrMove',
  invalid_group_services: 'cgGroupErrMembers',
  unknown_service: 'cgGroupErrMembers',
};

const CHOOSER_LABEL: Record<string, MessageKey> = {
  move: 'cgChooserMove',
  list: 'cgChooserList',
  direct: 'cgChooserDirect',
};
const HOME_LABEL: Record<string, MessageKey> = {
  one_two_room: 'cgHomeOneTwo',
  apartment: 'cgHomeApartment',
  villa_house: 'cgHomeVilla',
};

/** Adds a code at the end, or removes it. */
export const toggleIn = (list: readonly string[], code: string) =>
  list.includes(code) ? list.filter((c) => c !== code) : [...list, code];

/**
 * 상품 묶음 (k08b): the home groups as a table, each with its services in the order the app shows them. A row opens
 * the group's settings for an admin.
 */
export function GroupsTab() {
  const { t, service } = useT();
  const { role } = useSession();
  const groups = useAdmin(['service-groups'], adminServiceGroups);
  const [editing, setEditing] = useState<ServiceGroup | null>(null);
  const held = useHeld(editing);
  return (
    <>
      <Muted>{t('cgGroupsHelp')}</Muted>
      <Loaded query={groups}>
        {(rows) => (
          <Table>
            <Tr head>
              <Td head flex={2}>
                {t('v9ColGroup')}
              </Td>
              <Td head flex={3}>
                {t('v9ColGroupServices')}
              </Td>
              <Td head width={48} end>
                {t('v9ColOrder')}
              </Td>
            </Tr>
            {[...rows]
              .sort((a, b) => (a.sort_order ?? 0) - (b.sort_order ?? 0))
              .map((g, i) => (
                <Tr
                  key={g.code}
                  faded={g.active === false}
                  label={g.title?.ko ?? g.code}
                  onPress={isAdmin(role) ? () => setEditing(g) : undefined}
                >
                  <Td flex={2}>
                    <View style={s.name}>
                      <Icon id={g.icon} size={28} />
                      <Txt style={s.cell}>{g.title?.ko ?? g.code}</Txt>
                      {g.badge === 'HOT' ? (
                        <Txt variant="small" color={light.inkMuted}>
                          {t('v9HotMark')}
                        </Txt>
                      ) : null}
                    </View>
                  </Td>
                  <Td flex={3}>{g.services.map((c) => service(c)).join(' · ')}</Td>
                  <Td width={48} end muted>
                    {String(i + 1)}
                  </Td>
                </Tr>
              ))}
          </Table>
        )}
      </Loaded>
      {held ? (
        <GroupDialog key={held.code} visible={editing !== null} group={held} onClose={() => setEditing(null)} />
      ) : null}
    </>
  );
}

function GroupDialog({ visible, group, onClose }: { visible: boolean; group: ServiceGroup; onClose: () => void }) {
  const { t, service } = useT();
  const api = useApi();
  const toast = useToast();
  const { run, busy } = useRun();
  const services = useAdmin(['services'], adminServices);
  const [d, setD] = useState(() => groupDraft(group));
  const set = (patch: Partial<GroupDraft>) => setD({ ...d, ...patch });
  const save = async () => {
    const problem = groupProblem(d);
    if (problem) return toast(t(problem));
    const ok = await run(() => updateServiceGroup(api, d.code, groupBody(d)), {
      done: 'cgGroupSaved',
      failure: (e) => {
        const key = isApiError(e) ? GROUP_ERRORS[e.code] : undefined;
        return key ? t(key) : null;
      },
    });
    if (ok !== undefined) onClose();
  };
  const all = (services.data ?? []).map((sv) => sv.code);
  const memberChips = (value: string | null, onPick: (c: string) => void) => (
    <FilterChips
      inset={0}
      options={d.members.map((c) => ({ key: c, label: service(c) }))}
      value={value ?? ''}
      onChange={onPick}
    />
  );
  return (
    <GlassDialog
      visible={visible}
      title={d.titleKo || d.code}
      confirmLabel={t('save')}
      cancelLabel={t('cancel')}
      onConfirm={() => void save()}
      onCancel={onClose}
      busy={busy}
    >
      <DialogScroll>
        <LabeledField
          label={t('cgGroupTitleKo')}
          value={d.titleKo}
          onChangeText={(titleKo) => set({ titleKo })}
          maxLength={TITLE_MAX}
        />
        <LabeledField
          label={t('cgGroupTitleEn')}
          value={d.titleEn}
          onChangeText={(titleEn) => set({ titleEn })}
          maxLength={TITLE_MAX}
        />
        <LabeledField
          label={t('cgGroupOrder')}
          value={d.order}
          onChangeText={(order) => set({ order })}
          keyboardType="number-pad"
        />
        <ToggleRow label={t('cgGroupShown')} value={d.active} onChange={(active) => set({ active })} />
        <IconPicker value={d.icon} name={d.titleKo || d.code} onChange={(icon) => set({ icon })} />
        <Txt variant="label" color={light.inkSoft}>
          {t('cgGroupChooser')}
        </Txt>
        <FilterChips
          inset={0}
          options={CHOOSERS.map((c) => ({ key: c, label: t(CHOOSER_LABEL[c] as MessageKey) }))}
          value={d.chooser}
          onChange={(chooser) => set({ chooser })}
        />
        <Txt variant="label" color={light.inkSoft}>
          {t('cgGroupMembers')}
        </Txt>
        <Muted>{t('cgGroupMembersHelp')}</Muted>
        <View style={s.wrap}>
          {all.map((c) => (
            <ToggleRow
              key={c}
              label={service(c)}
              value={d.members.includes(c)}
              onChange={() => set({ members: toggleIn(d.members, c) })}
            />
          ))}
        </View>
        {d.chooser === 'move' ? (
          <>
            <Txt variant="label" color={light.inkSoft}>
              {t('cgMoveNewService')}
            </Txt>
            {memberChips(d.newService, (newService) => set({ newService }))}
            <Txt variant="label" color={light.inkSoft}>
              {t('cgMoveOldService')}
            </Txt>
            {memberChips(d.oldService, (oldService) => set({ oldService }))}
            <Txt variant="label" color={light.inkSoft}>
              {t('cgMoveHomeTypes')}
            </Txt>
            {HOME_TYPES.map((h) => (
              <ToggleRow
                key={h}
                label={t(HOME_LABEL[h] as MessageKey)}
                value={d.homeTypes.includes(h)}
                onChange={() => set({ homeTypes: toggleIn(d.homeTypes, h) })}
              />
            ))}
          </>
        ) : null}
      </DialogScroll>
    </GlassDialog>
  );
}

const s = StyleSheet.create({
  wrap: { gap: space.xs },
  name: { flexDirection: 'row', alignItems: 'center', gap: 10 },
  cell: { fontSize: 14, lineHeight: 20, flexShrink: 1 },
});
