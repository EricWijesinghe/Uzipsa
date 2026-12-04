import { afterEach, describe, expect, it } from '@jest/globals';
import en from '../src/locales/en.json';
import ko from '../src/locales/ko.json';
import { formatWon, initI18n, labels, pickLang, restoreLang, switchLang, type T } from '../src';

const i18n = initI18n('ko');
const t: T = (key, params) => (params ? i18n.t(key, params) : i18n.t(key));

describe('generated locales', () => {
  it('have the same keys in Korean and English', () => {
    expect(Object.keys(en).sort()).toEqual(Object.keys(ko).sort());
  });
  it('give every Korean line an English one, written in English', () => {
    const enCopy: Record<string, string> = en;
    const missing = Object.keys(ko).filter((k) => !enCopy[k]?.trim() || /[가-힣]/.test(enCopy[k]));
    expect(missing).toEqual([]);
  });
  it('carry the Version 1 copy and none of the dropped keys', () => {
    expect(ko.dfBookNow).toBe('예약하기'); // pay-now label; consult-first shows consultAskButton (상담 신청)
    expect(ko.consultAskTitle).toBeDefined();
    const all = JSON.stringify(ko) + JSON.stringify(en);
    expect(all).not.toMatch(/\bAI\b|Anthropic/);
    expect(Object.keys(ko).filter((k) => /^ai[A-Z]/.test(k))).toEqual([]);
  });
});

describe('labels', () => {
  const l = labels(t, 'ko');
  it('formats ICU placeholders', () => {
    expect(t('loginCodeSentTo', { phone: '010-1234-5678' })).toBe('010-1234-5678로 보낸 6자리 숫자예요.');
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
  it('spells chat system messages, including the V1 expiry codes, and never shows a raw code', () => {
    expect(l.system('deposit_paid', { amount: 80000 })).toBe('80,000원이 결제됐어요. 예약이 확정됐어요.');
    expect(l.system('balance_due', { amount: 270000, booking_id: 'b1' })).toBe(
      '작업이 끝났어요. 잔금 270,000원을 결제해 주세요.',
    );
    expect(l.system('balance_paid', { amount: 270000 })).toBe('잔금 270,000원이 결제됐어요. 감사합니다.');
    expect(l.system('pay_request_expired', { hours: 24 })).toBe(
      '결제 기한(24시간)이 지나 요청이 취소됐어요. 필요하시면 다시 신청해 주세요.',
    );
    expect(l.system('request_expired')).toBe(ko.sys_request_expired);
    expect(l.system('status_changed', { status: 3 })).toBe("예약 상태가 '서비스 완료'(으)로 바뀌었어요");
    expect(l.system('status_changed', { status: -1 })).toBe('예약이 취소됐어요');
    expect(l.system('status_changed', { status: 0 })).toContain('상담 중');
    expect(l.system('status_changed', { status: 2 })).toContain('결제 완료');
    expect(l.system('rescheduled', { visit_date: '2026-12-01' })).toContain('2026-12-01');
    expect(l.system('consultation_received', { x: true })).toBe(ko.sys_consultation_received);
    expect(l.system('brand_new_code')).toBe(ko.sysUnknown);
  });
  it('has copy for the V1 error codes', () => {
    for (const code of [
      'too_many_open_requests',
      'fee_changed',
      'quote_not_sent',
      'quote_not_bookable',
      'payment_pending',
      'bad_response',
      'payment_request_expired',
      'coupon_not_allowed',
      'thread_quota',
      'not_open_quote',
      'no_quote_sent',
      'quote_unavailable',
      'answers_required',
      'checkout_expired',
      'checkout_closed',
      'payment_not_found',
    ]) {
      expect(l.error({ code })).not.toBe(ko.errorGeneric);
    }
  });
  it('formats won per language', () => {
    expect(formatWon(45000, 'ko')).toBe('45,000원');
    expect(formatWon(45000, 'en')).toBe('₩45,000');
  });
});

describe('pickLang', () => {
  it('keeps a stored choice, else Korean whatever the device language', () => {
    expect(pickLang('ko')).toBe('ko');
    expect(pickLang('en')).toBe('en');
    expect(pickLang(null)).toBe('ko');
    expect(pickLang(undefined)).toBe('ko');
    expect(pickLang('fr')).toBe('ko');
  });
});

describe('restoreLang / switchLang', () => {
  const memory = (seed: Record<string, string> = {}) => {
    const data = { ...seed };
    return {
      data,
      get: async (k: string) => data[k] ?? null,
      set: async (k: string, v: string) => {
        data[k] = v;
      },
    };
  };
  afterEach(() => void i18n.changeLanguage('ko'));

  it('opens in Korean when nothing is stored or storage fails', async () => {
    await i18n.changeLanguage('en');
    expect(await restoreLang(memory(), 'k')).toBe('ko');
    expect(i18n.language).toBe('ko');
    const broken = { get: () => Promise.reject(new Error('locked')), set: () => Promise.resolve() };
    expect(await restoreLang(broken, 'k')).toBe('ko');
  });
  it('switches now, remembers the choice and restores it', async () => {
    const store = memory();
    await switchLang(store, 'k', 'en');
    expect(i18n.language).toBe('en');
    expect(store.data.k).toBe('en');
    await i18n.changeLanguage('ko');
    expect(await restoreLang(store, 'k')).toBe('en');
    expect(i18n.t('moreLanguage')).toBe('Language');
  });
  it('still switches when the write fails', async () => {
    await switchLang({ get: async () => null, set: () => Promise.reject(new Error('full')) }, 'k', 'en');
    expect(i18n.language).toBe('en');
  });
});
