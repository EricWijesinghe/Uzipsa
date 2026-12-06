import { describe, expect, it } from '@jest/globals';

import { ApiError, memoryKeyStore } from '@uzipsa/api';
import type { Service } from '@uzipsa/domain';
import { initI18n, labels, i18next, type T } from '@uzipsa/i18n';

import { retryQuery } from '../src/api';
import { districtOf, isDistrict, parsePyeong } from '../src/districts';
import { consultDraft, getDraft, setDraft, updateDraft } from '../src/draft';
import { appendNote, notesPreview, notesText } from '../src/notes';
import {
  addressLine,
  addressStep,
  bookingPath,
  firstWishDay,
  fitsService,
  hourWindow,
  lastWishDay,
  methodLabel,
  paidDays,
  requestStep,
  serviceRoute,
  threadPreview,
  threadTime,
  threadTitle,
  whenLabel,
} from '../src/flow';
import { appLinkTargets, isDoneUrl, isWebUrl, openFirst, outcomeFromRedirect, PAY_APP_SCHEME } from '../src/paylinks';
import { clearPending, isPendingBooking, loadPending, savePending, setPendingStore } from '../src/pending';
import {
  answersBody,
  buildAgeService,
  cleaningTypes,
  estimateTotal,
  homesFor,
  initialAnswers,
  isHome,
  layoutsFor,
  luggageKey,
  stepDone,
  QUOTE_STEPS,
  luggageFor,
} from '../src/quote';

initI18n('ko');
const t: T = (k, p) => i18next.t(k, p ?? {});
const { service, system } = labels(t, 'ko');

const address = (over: Record<string, unknown> = {}) => ({
  id: 'a1',
  kind: 'home',
  label: '우리집',
  road_address: '서울 마포구 월드컵북로 400',
  detail: '101호',
  district_code: '11440',
  size_pyeong: 8,
  ...over,
});
const svc = (over: Partial<Service> = {}): Service => ({ code: 'studio', pricing: { type: 'fixed' }, ...over });

describe('payment WebView links (the Dart cases)', () => {
  it('reads the done redirect: approved names the checkout, cancel is null, failure is payment_failed', () => {
    expect(outcomeFromRedirect('https://x/pay/done.html?paymentId=ck-1', 'ck-1')).toEqual({
      kind: 'approved',
      paymentId: 'ck-1',
    });
    expect(outcomeFromRedirect('https://x/pay/done.html?paymentId=someone-elses', 'ck-1')).toEqual({
      kind: 'approved',
      paymentId: 'ck-1',
    });
    expect(outcomeFromRedirect('https://x/pay/done.html?paymentId=ck-1&code=PAY_PROCESS_CANCELED', 'ck-1')).toBeNull();
    expect(outcomeFromRedirect('https://x/pay/done.html?code=USER_CANCEL', 'ck-1')).toBeNull();
    expect(outcomeFromRedirect('https://x/pay/done.html?code=FAILURE_TYPE_PG&message=limit', 'ck-1')).toEqual({
      kind: 'failed',
      code: 'payment_failed',
    });
  });

  it('turns intent links into the app link, the https fallback, then the store page', () => {
    expect(appLinkTargets('intent://pay?srCode=123#Intent;scheme=kakaotalk;package=com.kakao.talk;end')).toEqual([
      'kakaotalk://pay?srCode=123',
      'market://details?id=com.kakao.talk',
    ]);
    expect(appLinkTargets('intent:supertoss://pay?x=1#Intent;package=viva.republica.toss;end')).toEqual([
      'supertoss://pay?x=1',
      'market://details?id=viva.republica.toss',
    ]);
    expect(
      appLinkTargets(
        'intent://p#Intent;scheme=ispmobile;package=kvp.jjy.MispAndroid320;S.browser_fallback_url=https%3A%2F%2Fpg.example%2Fisp%3Fa%3D1;end',
      ),
    ).toEqual(['ispmobile://p', 'https://pg.example/isp?a=1', 'market://details?id=kvp.jjy.MispAndroid320']);
    expect(appLinkTargets('intent://p#Intent;scheme=x;S.browser_fallback_url=javascript%3Aalert(1);end')).toEqual([
      'x://p',
    ]);
    expect(appLinkTargets('intent://p#Intent;scheme=x;S.browser_fallback_url=%E0%A4%A;end')).toEqual(['x://p']);
    expect(appLinkTargets('intent://p#Intent;package=a&id=evil;end')).toEqual([]);
    expect(appLinkTargets('ispmobile://TID=1')).toEqual(['ispmobile://TID=1']);
    expect(appLinkTargets('kftc-bankpay://eftpay?x=1')).toEqual(['kftc-bankpay://eftpay?x=1']);
    expect(appLinkTargets('not a url')).toEqual([]);
    expect(appLinkTargets('intent:#Intent;end')).toEqual([]);
  });

  it('never hands the app its own links, files, calls or messages from a payment page', () => {
    for (const url of [
      'uzipsa://pay/confirm?checkout=x&payment=y',
      'UZIPSA://booking/b1',
      'uzipsapay://card',
      'file:///data/data/kr.co.uzipsa.customer/x',
      'content://media/1',
      'tel:01012345678',
      'sms:01012345678?body=x',
      'smsto:010',
      'mailto:a@b.c',
      'intent://x#Intent;scheme=uzipsa;end',
      'intent://pay/confirm#Intent;scheme=uzipsa;package=kr.co.uzipsa.customer;end',
      'intent://1#Intent;scheme=tel;end',
    ]) {
      expect(appLinkTargets(url).filter((t) => !t.startsWith('market:'))).toEqual([]);
    }
    expect(appLinkTargets('market://details?id=com.kakao.talk')).toEqual(['market://details?id=com.kakao.talk']);
  });

  it('keeps web pages in the WebView and spots the last stop on our server', () => {
    expect(isWebUrl('https://pay.toss.im/x')).toBe(true);
    expect(isWebUrl('about:blank')).toBe(true);
    expect(isWebUrl('ispmobile://TID=1')).toBe(false);
    expect(isWebUrl('intent://p#Intent;end')).toBe(false);
    expect(isDoneUrl('https://api.test/pay/done.html?paymentId=c', 'https://api.test')).toBe(true);
    expect(isDoneUrl('https://evil.test/pay/done.html', 'https://api.test')).toBe(false);
    expect(PAY_APP_SCHEME).toBe('uzipsapay://');
  });

  it('opens the first target that works', async () => {
    const tried: string[] = [];
    const open = async (u: string) => {
      tried.push(u);
      if (!u.startsWith('market')) throw new Error('not installed');
    };
    expect(await openFirst(['ispmobile://p', 'market://details?id=x'], open)).toBe(true);
    expect(tried).toEqual(['ispmobile://p', 'market://details?id=x']);
    expect(await openFirst(['ispmobile://p'], open)).toBe(false);
  });
});

describe('booking flow rules', () => {
  it('lets a studio take homes up to its size and asks the consultation otherwise', () => {
    expect(fitsService(address(), svc({ max_pyeong: 10 }))).toBe(true);
    expect(fitsService(address({ size_pyeong: 12 }), svc({ max_pyeong: 10 }))).toBe(false);
    expect(fitsService(address({ size_pyeong: null }), svc({ max_pyeong: 10 }))).toBe(false);
    expect(fitsService(address({ size_pyeong: null }), svc())).toBe(true);
  });

  it('skips the address step for exactly one fitting address', () => {
    expect(addressStep([address()], svc({ max_pyeong: 10 }))).toEqual({ next: 'schedule', addressId: 'a1' });
    expect(addressStep([address({ size_pyeong: 30 })], svc({ max_pyeong: 10 }))).toEqual({ next: 'address' });
    expect(addressStep([address(), address({ id: 'a2' })], svc())).toEqual({ next: 'address' });
    expect(addressStep([], svc())).toEqual({ next: 'address' });
  });

  it('sends question services to their chooser', () => {
    expect(serviceRoute(svc({ code: 'move_in' }))).toBe('/quote/move_in');
    expect(serviceRoute(svc({ code: 'whole_home' }))).toBe('/quote/whole_home');
    expect(serviceRoute(svc({ code: 'window', pricing: { type: 'quote' } }))).toBe('/quote/window');
    expect(serviceRoute(svc({ code: 'kitchen' }))).toBeNull();
  });

  it('offers wished days from tomorrow for 60 days (Korea time)', () => {
    const now = new Date('2026-11-26T16:00:00Z'); // 27 Nov in Seoul
    expect(firstWishDay(now)).toBe('2026-11-28');
    expect(lastWishDay(now)).toBe('2027-01-26');
  });

  it('maps statuses to the three steps and the right screen', () => {
    expect([-1, 0, 1, 2, 3].map(requestStep)).toEqual([0, 0, 1, 1, 2]);
    expect(bookingPath({ id: 'b', status: 0 })).toBe('/request/b');
    expect(bookingPath({ id: 'b', status: 1 })).toBe('/booking/b');
  });

  it('marks the wished date until staff set the visit', () => {
    const b = { status: 0, final_price: null, visit_date: '2026-11-27', start_hour: 9 };
    expect(whenLabel(b, t, 'ko')).toMatch(/^희망 11월 27일 \(금\) 오전 9시$/);
    expect(whenLabel({ ...b, final_price: 50000 }, t, 'ko')).toMatch(/^11월 27일/);
    expect(whenLabel({ ...b, status: 1 }, t, 'ko')).not.toContain('희망');
  });

  it('puts calendar dots on paid visits only', () => {
    expect(
      paidDays([
        { status: 0, visit_date: '2030-01-01' },
        { status: 1, visit_date: '2030-01-02' },
        { status: 2, visit_date: '2030-01-02' },
        { status: 3, visit_date: '2030-01-03' },
        { status: -1, visit_date: '2030-01-04' },
      ]),
    ).toEqual({ '2030-01-02': 2 });
  });

  it('reads the address copy a booking carries', () => {
    expect(addressLine({ address: { road_address: '서울', detail: '101호' } })).toBe('서울 101호');
    expect(addressLine({ address: { road_address: '서울' } })).toBe('서울');
    expect(addressLine({})).toBe('');
  });
});

describe('chat list labels', () => {
  it('names threads by topic', () => {
    expect(threadTitle('other', t, service)).toBe('일반 문의');
    expect(threadTitle('move_in', t, service)).toBe('입주 청소 상담');
    expect(threadTitle('kitchen', t, service)).toBe('주방 청소 문의');
    expect(threadTitle('쿠폰 사용 문의', t, service)).toBe('쿠폰 사용 문의');
  });

  it('previews the last message without raw codes', () => {
    expect(threadPreview({ kind: 'text', body: { text: '안녕하세요' } }, t, system)).toBe('안녕하세요');
    expect(threadPreview({ kind: 'text', body: {} }, t, system)).toBe('');
    expect(threadPreview({ kind: 'photo', body: {} }, t, system)).toBe('사진 보내기');
    expect(threadPreview({ kind: 'quote', body: {} }, t, system)).toBe('최종 견적이 도착했어요');
    expect(
      threadPreview({ kind: 'system', body: { code: 'pay_request_expired', params: { hours: 48 } } }, t, system),
    ).toContain('48시간');
    expect(threadPreview({ kind: 'system', body: { code: 'brand_new_code' } }, t, system)).toBe(
      '새 안내가 도착했어요.',
    );
    expect(threadPreview({ kind: 'card', body: null }, t, system)).toBe('');
    expect(threadPreview(null, t, system)).toBe('');
  });

  it('dates threads: clock today, 어제, then MM.dd', () => {
    const now = new Date('2030-01-10T03:00:00Z');
    const clock = () => 'CLOCK';
    expect(threadTime('2030-01-10T01:00:00Z', t, clock, now)).toBe('CLOCK');
    expect(threadTime('2030-01-09T01:00:00Z', t, clock, now)).toBe('어제');
    expect(threadTime('2030-01-02T01:00:00Z', t, clock, now)).toBe('1월 2일');
    expect(threadTime('2030-01-02T01:00:00Z', t, clock, now, 'en')).toBe('Jan 2');
  });

  it('labels Toss methods and keeps unknown codes', () => {
    expect(methodLabel('card', t)).toBe('신용·체크카드');
    expect(methodLabel('kakaopay', t)).toBe('카카오페이');
    expect(methodLabel('naverpay', t)).toBe('네이버페이');
    expect(methodLabel('payco', t)).toBe('페이코');
    expect(methodLabel('samsungpay', t)).toBe('삼성페이');
    expect(methodLabel('mystery', t)).toBe('mystery');
  });
});

describe('quote questions', () => {
  it('starts each service with its fixed answers', () => {
    expect(initialAnswers('whole_home', null)).toMatchObject({
      cleaning_type: 'lived_in_deep_clean',
      luggage: 'fully_lived_in',
      building: 'other',
    });
    expect(initialAnswers('move_in', 'apartment')).toMatchObject({ building: 'apartment', home_type: 'apartment' });
    expect(initialAnswers('move_in', 'villa_house').building).toBe('villa');
    expect(initialAnswers('move_out', 'one_two_room').building).toBe('other');
  });

  it('offers the layouts and steps of each home and service', () => {
    expect(layoutsFor('one_two_room')).toEqual(['studio', 'one_and_half', 'two_rooms']);
    expect(layoutsFor('apartment')).toEqual(['two_rooms', 'three_rooms', 'four_plus']);
    expect(layoutsFor(null)).toHaveLength(5);
    expect(QUOTE_STEPS).toEqual(['type', 'basic', 'space', 'estimate']);
    expect(luggageFor('move_in')).toEqual(['empty', 'not_unpacked', 'partly_unpacked']);
    expect(luggageFor('move_out')).toEqual(['empty', 'partly_unpacked', 'fully_lived_in', 'unknown']);
    expect(luggageFor('whole_home')).toEqual(['fully_lived_in', 'partly_unpacked', 'unknown']);
    expect(cleaningTypes('move_in')).toEqual(['normal_move_in', 'after_interior']);
    expect(cleaningTypes('move_out')).toContain('same_day_move');
    expect(luggageKey('partly_unpacked', true)).toBe('luggage_out_partly_unpacked');
    expect(luggageKey('partly_unpacked', false)).toBe('luggage_partly_unpacked');
    expect(luggageKey('empty', true)).toBe('luggage_empty');
  });

  it('needs every required answer of a step', () => {
    const a = initialAnswers('move_in', null);
    expect(stepDone('type', a)).toBe(false);
    expect(stepDone('type', { ...a, cleaning_type: 'normal_move_in' })).toBe(true);
    expect(stepDone('basic', { ...a, layout: 'two_rooms' })).toBe(false);
    expect(stepDone('basic', { ...a, layout: 'two_rooms', duplex: false })).toBe(true);
    expect(stepDone('space', a)).toBe(false);
    expect(stepDone('space', { ...a, elevator: true })).toBe(true);
    expect(stepDone('estimate', a)).toBe(true);
    expect(answersBody(a).ac_addons).toEqual([]);
  });

  it('reads the group config and the estimate answer', () => {
    expect(buildAgeService({ build_age: { new: 'move_in_x', old: '' } }, true)).toBe('move_in_x');
    expect(buildAgeService({ build_age: { old: '' } }, false)).toBe('move_out');
    expect(buildAgeService(undefined, true)).toBe('move_in');
    expect(homesFor({ home_types: ['apartment', 'castle'] })).toEqual(['apartment']);
    expect(homesFor({ home_types: [] })).toHaveLength(3);
    expect(isHome('apartment')).toBe(true);
    expect(isHome('castle')).toBe(false);
    expect(estimateTotal({ total: 350000 })).toBe(350000);
    expect(estimateTotal({ total: 'x' })).toBeNull();
    expect(estimateTotal(null)).toBeNull();
  });
});

describe('draft, districts and the pending payment', () => {
  it('builds the request input only once address, day and hour are set', () => {
    setDraft({ service: 'sofa', quote: false, needsPrep: false, unitIndex: null, counts: [1, 0], estimate: 79000 });
    expect(consultDraft(getDraft())).toBeNull();
    updateDraft({ addressId: 'a1', visitDate: '2030-01-10', startHour: 9 });
    expect(consultDraft(getDraft())).toEqual({
      service_code: 'sofa',
      unit_index: null,
      counts: [1, 0],
      address_id: 'a1',
      visit_date: '2030-01-10',
      start_hour: 9,
    });
    setDraft(null);
    updateDraft({ addressId: 'x' });
    expect(getDraft()).toBeNull();
  });

  it('checks districts and sizes', () => {
    expect(isDistrict('11440')).toBe(true);
    expect(isDistrict('46170')).toBe(true); // 나주시: any 시군구 code, not only Seoul
    expect(isDistrict('4617')).toBe(false);
    expect(isDistrict('4617a')).toBe(false);
    expect(parsePyeong('25')).toBe(25);
    expect(parsePyeong('0')).toBeNull();
    expect(parsePyeong('2.5')).toBeNull();
    expect(parsePyeong('')).toBeNull();
  });

  it('keeps a pending payment for its own account only', async () => {
    const store = memoryKeyStore();
    setPendingStore(store);
    await savePending({ checkout: 'c1', payment: 'c1', booking: 'b1', subject: 's1' });
    expect(isPendingBooking('b1')).toBe(true);
    setPendingStore(store); // a fresh start: nothing cached
    expect(isPendingBooking('b1')).toBe(false);
    expect(await loadPending('s1')).toMatchObject({ checkout: 'c1' });
    expect(isPendingBooking('b1')).toBe(true);
    expect(await loadPending('other')).toBeNull();
    expect(store.data.size).toBe(0);
    await store.set('customer.pay.pending', '{not json');
    expect(await loadPending('s1')).toBeNull();
    await savePending({ checkout: 'c1', payment: 'c1', booking: 'b1', subject: 's1' });
    await clearPending();
    expect(isPendingBooking('b1')).toBe(false);
  });
});

describe('design v1.9 booking helpers', () => {
  it('names the wished hour as a one-hour window', () => {
    expect(hourWindow(8, 'ko')).toBe('오전 8시~9시');
    expect(hourWindow(11, 'ko')).toBe('오전 11시~오후 12시');
    expect(hourWindow(13, 'ko')).toBe('오후 1시~2시');
    expect(hourWindow(23, 'ko')).toBe('오후 11시~오전 12시');
    expect(hourWindow(8, 'en')).toBe('8 AM–9 AM');
  });

  it('reads the district from whole words of a typed address only', () => {
    expect(districtOf('서울 강남구 테헤란로 1')).toBe('11680');
    expect(districtOf('서울 테헤란로 1')).toBeNull();
    expect(districtOf('경기 성남시강남구로 1')).toBeNull();
  });

  it('joins old parking and request notes, previews the first line and appends chip sentences', () => {
    const b = { visit_notes: { entry: 'x', parking: ' 지하 2층 ', other: '벨 누르지 마세요' } };
    expect(notesText(b)).toBe('지하 2층\n벨 누르지 마세요');
    expect(notesPreview(b)).toBe('지하 2층');
    expect(notesPreview({ visit_notes: {} })).toBe('');
    expect(appendNote('', '반려동물이 있어요')).toBe('반려동물이 있어요.');
    expect(appendNote('비번 1234 ', '주차 공간이 없어요')).toBe('비번 1234 주차 공간이 없어요.');
  });
});

describe('query retries', () => {
  it('retries a dropped connection or a server error twice, never an answer like 404', () => {
    expect(retryQuery(0, new ApiError(0, 'network'))).toBe(true);
    expect(retryQuery(1, new ApiError(503, 'http_503'))).toBe(true);
    expect(retryQuery(2, new ApiError(503, 'http_503'))).toBe(false);
    expect(retryQuery(0, new ApiError(404, 'not_found'))).toBe(false);
    expect(retryQuery(0, new ApiError(403, 'forbidden'))).toBe(false);
  });
});
