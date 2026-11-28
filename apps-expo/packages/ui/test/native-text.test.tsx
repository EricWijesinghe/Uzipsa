import { describe, expect, it, jest } from '@jest/globals';
import { render, screen } from '@testing-library/react-native';

import { Txt } from '../src/text';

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
