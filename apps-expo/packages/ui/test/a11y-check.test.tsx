import { describe, expect, it } from '@jest/globals';
import { render } from '@testing-library/react-native';
import { Pressable, ScrollView, Text, TouchableOpacity, View } from 'react-native';

import { a11yProblems, expectAccessiblePressables } from '../src/a11y-check';
import { BottomSheet, FilterChips, PrimaryButton, SecondaryButton, TextButton } from '../src';

const noop = () => undefined;

describe('a11y check', () => {
  it('passes labelled pressables with a role, by label or by their text', async () => {
    await render(
      <ScrollView>
        <Pressable accessibilityRole="button" accessibilityLabel="저장" onPress={noop} />
        <Pressable accessibilityRole="link" onPress={noop}>
          <Text>도움말</Text>
        </Pressable>
        <Text accessibilityRole="link" onPress={noop}>
          약관
        </Text>
        <View accessibilityRole="button" accessibilityLabel="장식 아님" />
      </ScrollView>,
    );
    expect(a11yProblems()).toEqual([]);
    expectAccessiblePressables();
  });

  it('names a pressable with no role, no label, a raw copy key, or a small target', async () => {
    await render(
      <View>
        <Pressable onPress={noop}>
          <Text>역할 없음</Text>
        </Pressable>
        <Pressable accessibilityRole="button" onPress={noop} testID="icon-only">
          <View />
        </Pressable>
        <Pressable accessibilityRole="button" disabled testID="off" />
        <TouchableOpacity accessibilityRole="button" accessibilityLabel="cGlassOff" onPress={noop} />
        <Pressable accessibilityRole="button" accessibilityLabel="작음" onPress={noop} style={{ height: 30 }} />
        <Pressable
          accessibilityRole="button"
          accessibilityLabel="넓힘"
          onPress={noop}
          style={{ height: 36 }}
          hitSlop={4}
        />
      </View>,
    );
    expect(a11yProblems()).toEqual([
      'pressable "역할 없음": no accessibilityRole',
      'button "icon-only": no label or text',
      'button "off": no label or text',
      'button "cGlassOff": label is a copy key, not Korean',
      'button "작음": touch target 30pt tall (< 44)',
    ]);
    expect(() => expectAccessiblePressables()).toThrow(/cannot use:\n {2}pressable "역할 없음"/);
  });

  it('skips pressables hidden from screen readers and rows with no action', async () => {
    await render(
      <View>
        <View accessibilityElementsHidden importantForAccessibility="no-hide-descendants">
          <Pressable onPress={noop} />
        </View>
        <Pressable disabled>
          <Text>읽기 전용 행</Text>
        </Pressable>
      </View>,
    );
    expect(a11yProblems()).toEqual([]);
  });

  it('holds for the shared controls the apps build on', async () => {
    await render(
      <View>
        <PrimaryButton label="예약하기" onPress={noop} />
        <SecondaryButton label="취소" onPress={noop} />
        <TextButton label="더 보기" onPress={noop} />
        <FilterChips
          options={[
            { key: 'a', label: '전체' },
            { key: 'b', label: '오늘' },
          ]}
          value="a"
          onChange={noop}
        />
        <BottomSheet visible title="상세" closeLabel="닫기" onClose={noop}>
          <Text>내용</Text>
        </BottomSheet>
      </View>,
    );
    expectAccessiblePressables();
  });
});
