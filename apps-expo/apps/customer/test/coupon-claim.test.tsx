import { describe, expect, it } from '@jest/globals';
import { fireEvent, screen, waitFor } from '@testing-library/react-native';

import { initI18n } from '@uzipsa/i18n';
import type { FakeCall } from '@uzipsa/api/src/testing';

import SignIn from '../app/sign-in';
import Home from '../app/(tabs)/index';
import { couponKindOf } from '../src/coupon-claim';
import { callsTo, setup, type Answer } from './harness';

initI18n('ko');

const CLAIM = '/v1/me/coupon-kinds/k1/claim';

const server =
  (claim: Answer) =>
  (call: FakeCall): Answer => {
    switch (`${call.method} ${call.path}`) {
      case 'GET /v1/content':
        return call.query.includes('kind=banner')
          ? {
              body: [
                { id: 'b1', kind: 'banner', link: 'coupon/k1', title: { ko: '첫 청소 15,000원 쿠폰' } },
                { id: 'b2', kind: 'banner', title: { ko: '우집사 소식' } },
              ],
            }
          : { body: [] };
      case 'GET /v1/me/coupons':
        return { body: [] };
      case `POST ${CLAIM}`:
        return claim;
      default:
        return undefined;
    }
  };

const routes = { index: Home, 'sign-in': SignIn };

describe('배너에서 받기', () => {
  it('reads the coupon kind from a coupon/<id> link only', () => {
    expect(couponKindOf({ id: 'b', kind: 'banner', title: 't', link: 'coupon/k1' })).toBe('k1');
    expect(couponKindOf({ id: 'b', kind: 'banner', title: 't', body: { link: 'coupon/k2' } })).toBe('k2');
    expect(couponKindOf({ id: 'b', kind: 'banner', title: 't', link: 'coupon/' })).toBeNull();
    expect(couponKindOf({ id: 'b', kind: 'banner', title: 't', link: 'service/sofa' })).toBeNull();
    expect(couponKindOf({ id: 'b', kind: 'banner', title: 't' })).toBeNull();
  });

  it('claims the banner coupon once and then shows it as taken', async () => {
    const { calls } = await setup(routes, server({ body: { claimed: true } }), '/');
    expect(await screen.findByText('첫 청소 15,000원 쿠폰')).toBeTruthy();
    expect(screen.getAllByRole('button', { name: '쿠폰 받기' })).toHaveLength(1); // the plain banner has none
    await fireEvent.press(screen.getByRole('button', { name: '쿠폰 받기' }));
    expect(await screen.findByText('쿠폰을 받았어요. 내 쿠폰함에서 볼 수 있어요.')).toBeTruthy();
    expect(callsTo(calls, 'POST', CLAIM)).toHaveLength(1);
    expect(screen.getByRole('button', { name: '받았어요', disabled: true })).toBeTruthy();
  });

  it('says so when the customer already has it, or when it is over', async () => {
    await setup(routes, server({ body: { claimed: false } }), '/');
    await fireEvent.press(await screen.findByRole('button', { name: '쿠폰 받기' }));
    expect(await screen.findByText('이미 받은 쿠폰이에요.')).toBeTruthy();
  });

  it('keeps the button when the coupon kind is over', async () => {
    await setup(routes, server({ status: 404, body: { error: 'not_found' } }), '/');
    await fireEvent.press(await screen.findByRole('button', { name: '쿠폰 받기' }));
    expect(await screen.findByText('받을 수 있는 기간이 끝난 쿠폰이에요.')).toBeTruthy();
    expect(screen.getByRole('button', { name: '쿠폰 받기' })).toBeTruthy();
  });

  it('lists the coupon in 내 쿠폰함 and asks a guest to sign in before claiming', async () => {
    const { calls } = await setup(routes, server({ body: { claimed: true } }), '/', { signedIn: false });
    await fireEvent.press(await screen.findByText('내 쿠폰함'));
    expect(await screen.findByText('받을 수 있는 쿠폰')).toBeTruthy();
    expect(screen.getByText('첫 청소 15,000원 쿠폰')).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: '쿠폰 받기' }));
    await waitFor(() => expect(screen.getByLabelText('휴대폰 번호를 알려 주세요')).toBeTruthy());
    expect(callsTo(calls, 'POST', CLAIM)).toHaveLength(0);
  });
});
