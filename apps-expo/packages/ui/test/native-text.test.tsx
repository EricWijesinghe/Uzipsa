import { describe, expect, it, jest } from '@jest/globals';
import { render, screen } from '@testing-library/react-native';
import { StyleSheet } from 'react-native';

import { faceStyle, setTextFont, TEXT_FACES, Txt } from '../src/text';

// The global setup replaces keepAll so screen tests can query copy as written; this test renders the real one
// (babel-jest hoists the call above the imports).
jest.unmock('../src/keep-all');

const JOINER = '\u2060';

describe('Txt on native', () => {
  it('joins Hangul syllables so lines break between words only', async () => {
    await render(<Txt>상담 신청</Txt>);
    const text = screen.getByText(`상${JOINER}담 신${JOINER}청`);
    expect(text).toBeTruthy();
    expect(screen.queryByText('상담 신청')).toBeNull();
  });

  it('leaves Latin text and numbers alone', async () => {
    await render(<Txt>Uzipsa 45,000원</Txt>);
    expect(screen.getByText('Uzipsa 45,000원')).toBeTruthy();
  });
});

describe('text faces', () => {
  it('draws each weight with its own face once the font is set, and the platform font before', async () => {
    expect(faceStyle('700')).toBeNull();
    setTextFont(TEXT_FACES);
    try {
      expect(faceStyle('700')).toEqual({ fontFamily: 'UzipsaSans-Bold', fontWeight: 'normal' });
      expect(faceStyle('bold')).toEqual(faceStyle('700'));
      expect(faceStyle('normal')?.fontFamily).toBe('UzipsaSans-Regular');
      expect(faceStyle(300)?.fontFamily).toBe('UzipsaSans-Regular');
      expect(faceStyle('900')?.fontFamily).toBe('UzipsaSans-ExtraBold');
      await render(<Txt variant="label">상담</Txt>);
      const style = StyleSheet.flatten(screen.getByText(`상${JOINER}담`).props.style);
      expect(style).toMatchObject({ fontFamily: 'UzipsaSans-SemiBold', fontWeight: 'normal', fontSize: 13 });
    } finally {
      setTextFont(null);
    }
  });
});
