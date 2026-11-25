import { describe, expect, it } from '@jest/globals';
import en from '../src/locales/en.json';
import ko from '../src/locales/ko.json';
import { formatWon, initI18n, labels, type T } from '../src';

const i18n = initI18n('ko');
const t: T = (key, params) => (params ? i18n.t(key, params) : i18n.t(key));

describe('generated locales', () => {
  it('have the same keys in Korean and English', () => {
    expect(Object.keys(en).sort()).toEqual(Object.keys(ko).sort());
  });
  it('carry the Version 1 copy and none of the dropped keys', () => {
    expect(ko.dfBookNow).toBe('상담 신청');
    expect(ko.consultAskTitle).toBeDefined();
    const all = JSON.stringify(ko) + JSON.stringify(en);
    expect(all).not.toMatch(/\bAI\b|Anthropic/);
    expect(Object.keys(ko).filter((k) => /^ai[A-Z]/.test(k))).toEqual([]);
  });
});

describe('labels', () => {
  const l = labels(t, 'ko');
  it('formats ICU placeholders', () => {
    expect(t('loginCodeSentTo', { phone: '010-1234-5678' })).toBe('010-1234-5678(으)로 보냈어요');
    expect(t('dhHomeNews', { brand: '우집사' })).toBe('우집사 소식');
  });
  it('names services and units from codes, falling back to the code', () => {
    expect(l.service('kitchen')).toBe('주방 청소');
    expect(l.service('unknown_svc')).toBe('unknown_svc');
    expect(l.unit('count_3')).toBe('3개');
    expect(l.unit('small')).toBe(ko.unit_window_small);
    expect(l.serviceNotes('bathroom').length).toBe(3);
  });
  it('spells durations', () => {
    expect(l.duration(120)).toBe('2시간');
    expect(l.duration(90)).toBe('1시간 30분');
    expect(l.duration(40)).toBe('40분');
  });
  it('maps error codes to copy', () => {
    expect(l.error({ code: 'otp_invalid' })).toBe(ko.err_otp_invalid);
    expect(l.error({ code: 'timeout' })).toBe(ko.errorNetwork);
    expect(l.error({ code: 'no_such_code' })).toBe(ko.errorGeneric);
    expect(l.error(new Error('x'))).toBe(ko.errorGeneric);
  });
  it('formats won per language', () => {
    expect(formatWon(45000, 'ko')).toBe('45,000원');
    expect(formatWon(45000, 'en')).toBe('₩45,000');
  });
});
