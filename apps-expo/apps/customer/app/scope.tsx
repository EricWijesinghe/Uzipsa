import MaterialIcons from '@expo/vector-icons/MaterialIcons';
import { useLocalSearchParams } from 'expo-router';
import { useState } from 'react';
import { Pressable, ScrollView, StyleSheet, View } from 'react-native';
import { SafeAreaView } from 'react-native-safe-area-context';

import { SCOPE, SCOPE_GROUPS, isScopeGroup, type ScopeArea, type ScopeGroup } from '@uzipsa/domain';
import { useT, type MessageKey } from '@uzipsa/i18n';
import { MIN_TOUCH, Txt, light, radii, space } from '@uzipsa/ui';

import { BackHeader } from '../src/header';

const GROUP: Record<Exclude<ScopeGroup, 'studio'>, MessageKey> = {
  move: 'dfScopeMove',
  bathKitchen: 'dfScopeBathKitchen',
  wholeHome: 'dfScopeWholeHomeGroup',
  window: 'dfScopeWindowGroup',
  disinfection: 'dfScopeDisinfGroup',
};

const AREA: Record<ScopeArea, MessageKey> = {
  room: 'dfRoom',
  kitchen: 'dfKitchen',
  bath: 'dfBath',
  entrance: 'dfEntranceTrash',
};

const ITEM: Record<string, MessageKey> = {
  dusting: 'dfScopeDusting',
  vacuum: 'dfScopeVacuum',
  dishes: 'dfScopeDishes',
  bathroom: 'dfScopeBathroom',
  trash: 'dfScopeTrash',
  bedding: 'dfScopeBedding',
  tidy: 'dfScopeTidy',
  stove: 'dfScopeStove',
  fridge: 'dfScopeFridge',
  tiles: 'dfScopeTiles',
  mold: 'dfScopeMold',
  hood: 'dfScopeHood',
  cabinets: 'dfScopeCabinets',
  windows: 'dfScopeWindows',
  shoes: 'dfScopeShoes',
  pest: 'dfScopePest',
  mite: 'dfScopeMite',
  sanitize: 'dfScopeSanitize',
  sick_house: 'dfScopeSickHouse',
  entrance: 'dfScopeEntrance',
};

const firstArea = (g: ScopeGroup) => Object.keys(SCOPE[g])[0] as ScopeArea;

/**
 * 서비스 범위 (opened from c07): kind of clean, area, and what it includes.
 * shortcut: the floor plan and the "제공하지 않는 서비스" panel of design p22 come with the booking-flow port (M3).
 */
export default function ScopeScreen() {
  const { t, service } = useT();
  const { group: initial } = useLocalSearchParams<{ group?: string }>();
  const [group, setGroup] = useState<ScopeGroup>(isScopeGroup(initial) ? initial : 'studio');
  const [area, setArea] = useState<ScopeArea>(firstArea(group));
  const areas = SCOPE[group];
  const pickGroup = (g: ScopeGroup) => {
    setGroup(g);
    setArea(firstArea(g));
  };

  return (
    <SafeAreaView edges={['top']} style={s.screen}>
      <BackHeader title={t('moreScope')} />
      <ScrollView contentContainerStyle={s.body}>
        <ScrollView
          horizontal
          showsHorizontalScrollIndicator={false}
          // Runs edge to edge with the gutter inside, so a chip is never cut flush at the screen's side.
          style={s.bleed}
          contentContainerStyle={s.row}
        >
          {SCOPE_GROUPS.map((g) => (
            <Chip
              key={g}
              label={g === 'studio' ? service('studio') : t(GROUP[g])}
              selected={g === group}
              onPress={() => pickGroup(g)}
            />
          ))}
        </ScrollView>
        <View style={s.row} accessibilityRole="tablist">
          {(Object.keys(areas) as ScopeArea[]).map((a) => (
            <Chip key={a} label={t(AREA[a])} selected={a === area} onPress={() => setArea(a)} tab />
          ))}
        </View>
        <Txt variant="small" color={light.inkMuted}>
          {t('dfBasicService')}
        </Txt>
        {(areas[area] ?? []).map((item) => (
          <View key={item} style={s.item}>
            <MaterialIcons name="check" size={20} color={light.brand} />
            <Txt>{t(ITEM[item] ?? 'dfScopeEntrance')}</Txt>
          </View>
        ))}
      </ScrollView>
    </SafeAreaView>
  );
}

function Chip({
  label,
  selected,
  onPress,
  tab = false,
}: {
  label: string;
  selected: boolean;
  onPress: () => void;
  tab?: boolean;
}) {
  return (
    <Pressable
      accessibilityRole={tab ? 'tab' : 'button'}
      accessibilityState={{ selected }}
      onPress={onPress}
      style={[s.chip, selected ? s.chipOn : null]}
    >
      <Txt variant="label" color={selected ? light.brand : light.inkSoft}>
        {label}
      </Txt>
    </Pressable>
  );
}

const s = StyleSheet.create({
  screen: { flex: 1, backgroundColor: light.surface },
  body: { padding: space.gutter, gap: space.md },
  bleed: { marginHorizontal: -space.gutter, flexGrow: 0 },
  row: { flexDirection: 'row', gap: space.xs, paddingHorizontal: space.gutter },
  chip: {
    minHeight: MIN_TOUCH - 8,
    justifyContent: 'center',
    paddingHorizontal: space.md,
    borderRadius: radii.pill,
    borderWidth: 1,
    borderColor: light.line,
  },
  // m09: the picked chip takes the light tint of every filter row, not black.
  chipOn: { backgroundColor: light.primaryTint, borderColor: light.primaryTint },
  item: { flexDirection: 'row', alignItems: 'center', gap: space.sm },
});
