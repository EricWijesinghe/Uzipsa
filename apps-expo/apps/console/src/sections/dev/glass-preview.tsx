// 유리 미리보기 (developer only): every liquid glass control on one coloured backdrop, laid out like the owner's
// reference board, for review on the web build (/glass-preview) and on a phone. With transparency off (the console
// switch, or the system's reduce transparency) the same page shows the solid look.

import { useState } from 'react';
import { StyleSheet, View, type ViewStyle } from 'react-native';

import { useT } from '@uzipsa/i18n';
import { Txt, light, radii, space, useToast } from '@uzipsa/ui';
import {
  GlassIconButton,
  GlassPanel,
  GlassPill,
  GlassSearch,
  GlassSelect,
  GlassSheet,
  GlassTabs,
  GlassToast,
  GlassToggle,
  useGlass,
} from '@uzipsa/ui/src/glass';

import { Screen } from '../../kit';

const TABS = ['one', 'two', 'three'] as const;
type Tab = (typeof TABS)[number];

/** Soft colour behind the board, so blur, refraction and the rim fringe have something to show. */
const BACKDROP =
  'radial-gradient(circle at 15% 12%, rgba(47,107,227,0.30), rgba(47,107,227,0) 40%), ' +
  'radial-gradient(circle at 88% 38%, rgba(255,150,80,0.30), rgba(255,150,80,0) 38%), ' +
  'radial-gradient(circle at 25% 88%, rgba(18,148,108,0.26), rgba(18,148,108,0) 42%)';

export default function GlassPreviewScreen() {
  const { t } = useT();
  const { tier, reduceMotion } = useGlass();
  const toast = useToast();
  const [query, setQuery] = useState('');
  const [picked, setPicked] = useState(true);
  const [on, setOn] = useState(true);
  const [tab, setTab] = useState<Tab>('one');
  const [sheet, setSheet] = useState(false);
  const say = () => toast(t('gpToastText'));
  return (
    <Screen max={640}>
      <Txt variant="small" color={light.inkMuted}>
        {t('gpState', { tier, motion: t(reduceMotion ? 'gpMotionOff' : 'gpMotionOn') })}
      </Txt>
      <View style={s.board}>
        <View style={s.row}>
          <GlassPill tone="primary" fit label={t('gpPrimary')} onPress={say} />
          <GlassPill fit label={t('gpSecondary')} onPress={say} />
          <GlassIconButton accessibilityLabel={t('gpPower')} onPress={say}>
            <Glyph text="⏻" />
          </GlassIconButton>
        </View>
        <GlassSearch
          value={query}
          onChangeText={setQuery}
          placeholder={t('gpSearch')}
          accessibilityLabel={t('gpSearch')}
          leading={<Lens />}
          actionLabel={t('gpAdd')}
          onAction={say}
          action={<Glyph text="+" />}
        />
        <View style={s.row}>
          <View style={s.grow}>
            <GlassSelect label={t('gpSelect')} checked={picked} onChange={setPicked} />
          </View>
          <GlassToggle tone="success" accessibilityLabel={t('gpToggle')} value={on} onValueChange={setOn} />
        </View>
        <GlassTabs tabs={TABS.map((key) => ({ key, label: t(`gpTab_${key}`) }))} value={tab} onChange={setTab} />
        <View style={s.toastBox}>
          <GlassToast message={t('gpToast')} />
        </View>
        <View style={s.row}>
          <View style={s.grow}>
            <GlassPanel style={s.card} accessibilityLabel={t('gpCard')} onPress={() => setSheet(true)}>
              <View style={s.grow} />
              <Txt variant="titleSmall" style={s.end}>
                {t('gpCard')}
              </Txt>
            </GlassPanel>
          </View>
          <View style={s.grow}>
            <GlassPanel style={s.card}>
              <View style={s.popHead}>
                <Txt variant="titleSmall" weight="700" style={s.grow}>
                  {t('gpFind')}
                </Txt>
                <GlassIconButton accessibilityLabel={t('gpClose')} onPress={say}>
                  <Glyph text="×" />
                </GlassIconButton>
              </View>
              <Txt color={light.inkSoft}>{t('gpCollab')}</Txt>
              <GlassPill tone="primary" compact label={t('gpPro')} onPress={() => setSheet(true)} />
            </GlassPanel>
          </View>
        </View>
        <GlassPill label={t('gpShowToast')} onPress={say} />
      </View>
      <GlassSheet visible={sheet} onClose={() => setSheet(false)} closeLabel={t('gpClose')} title={t('gpSheet')}>
        <Txt color={light.inkSoft}>{t('gpSheetBody')}</Txt>
      </GlassSheet>
    </Screen>
  );
}

const Glyph = ({ text }: { text: string }) => (
  <Txt variant="title" color={light.ink} accessibilityElementsHidden importantForAccessibility="no">
    {text}
  </Txt>
);

/** A magnifier drawn with two views: the icon set has no search glyph. */
const Lens = () => (
  <View style={s.lens} accessibilityElementsHidden importantForAccessibility="no">
    <View style={s.lensRing} />
    <View style={s.lensHandle} />
  </View>
);

const s = StyleSheet.create({
  board: {
    gap: space.xl,
    padding: space.xl,
    borderRadius: radii.sheet,
    backgroundColor: '#EEF2F6',
    backgroundImage: BACKDROP,
  } as ViewStyle,
  row: { flexDirection: 'row', alignItems: 'center', gap: space.lg, flexWrap: 'wrap' },
  grow: { flex: 1, minWidth: 0 },
  end: { alignSelf: 'flex-end' },
  toastBox: { height: 120 },
  card: { minHeight: 180 },
  popHead: { flexDirection: 'row', alignItems: 'center', gap: space.sm },
  lens: { width: 22, height: 22 },
  lensRing: { width: 16, height: 16, borderRadius: 8, borderWidth: 2, borderColor: light.inkSoft },
  lensHandle: {
    position: 'absolute',
    right: 1,
    bottom: 2,
    width: 8,
    height: 2,
    borderRadius: 1,
    backgroundColor: light.inkSoft,
    transform: [{ rotate: '45deg' }],
  },
});
