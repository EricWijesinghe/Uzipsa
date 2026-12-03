// Review pieces of DODA's design v1.9 (c22, c26, c26a): the star colour and one review line.
import { StyleSheet, View } from 'react-native';

import { Txt, light, space } from '@uzipsa/ui';

/** Design token `star` (handoff uzipsa-theme.ts); not in @uzipsa/ui's tokens yet, so it lives here. */
export const STAR = '#FFC342';

/** One public review: the customer's words largest, then "★ 5 · 윤*윤 · 주방 청소 [· 11월 28일]" (c26, c26a). */
export function ReviewLine({ body, meta, last = false }: { body: string; meta: string; last?: boolean }) {
  return (
    <View style={[s.line, last ? s.last : null]}>
      <Txt style={s.body}>{body}</Txt>
      <Txt variant="small" color={light.inkMuted}>
        {meta}
      </Txt>
    </View>
  );
}

/** Five stars for an average: full ones in the star colour, the rest in the line colour. */
export function Stars({ value }: { value: number }) {
  const full = Math.round(value);
  return (
    <View style={s.row} accessible={false}>
      <Txt color={STAR} style={s.stars}>
        {'★'.repeat(full)}
      </Txt>
      <Txt color={light.line} style={s.stars}>
        {'★'.repeat(Math.max(0, 5 - full))}
      </Txt>
    </View>
  );
}

const s = StyleSheet.create({
  line: { paddingVertical: 14, gap: space.xs, borderTopWidth: 1, borderTopColor: light.line },
  last: { borderBottomWidth: 1, borderBottomColor: light.line },
  body: { fontSize: 16, lineHeight: 24 },
  row: { flexDirection: 'row' },
  stars: { fontSize: 16, lineHeight: 22, letterSpacing: 2 },
});
