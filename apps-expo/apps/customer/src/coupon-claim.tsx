// 배너에서 받기 (x07a): a banner whose link is `coupon/<kind id>` hands out that console coupon kind. The banner and the
// home 내 쿠폰함 carry a 쿠폰 받기 button; the server gives each customer one (POST /v1/me/coupon-kinds/{id}/claim).

import { useQueryClient } from '@tanstack/react-query';
import { useRouter } from 'expo-router';
import { useState } from 'react';

import { claimCouponKind, isApiError, queryKeys, useApi } from '@uzipsa/api';
import { useT } from '@uzipsa/i18n';
import { SecondaryButton, useToast } from '@uzipsa/ui';

import type { ContentItem } from './api';
import { requireSignIn } from './sign-in';

const COUPON_PREFIX = 'coupon/';

/** The coupon kind a banner hands out, or null for an ordinary banner. */
export function couponKindOf(item: ContentItem): string | null {
  const link = item.link ?? item.body?.link;
  return typeof link === 'string' && link.startsWith(COUPON_PREFIX) && link.length > COUPON_PREFIX.length
    ? link.slice(COUPON_PREFIX.length)
    : null;
}

/**
 * Signs a guest in first, then claims. shortcut: "받았어요" lasts while the button is on screen (the coupon list does
 * not name its kind); a later tap answers 이미 받은 쿠폰이에요 from the server. Upgrade if the list gains kind_id.
 */
export function ClaimButton({ kindId }: { kindId: string }) {
  const { t, error } = useT();
  const router = useRouter();
  const api = useApi();
  const toast = useToast();
  const queryClient = useQueryClient();
  const [state, setState] = useState<'idle' | 'busy' | 'done'>('idle');
  const claim = async () => {
    if (!(await requireSignIn(router, api.session, 'generic'))) return;
    setState('busy');
    try {
      const { claimed } = await claimCouponKind(api, kindId);
      setState('done');
      void queryClient.invalidateQueries({ queryKey: queryKeys.coupons });
      toast(t(claimed ? 'couponClaimDone' : 'couponClaimHad'));
    } catch (e) {
      setState('idle');
      toast(isApiError(e) && e.status === 404 ? t('couponClaimOver') : error(e));
    }
  };
  return (
    <SecondaryButton
      label={t(state === 'done' ? 'couponClaimed' : 'couponClaim')}
      disabled={state !== 'idle'}
      onPress={() => void claim()}
    />
  );
}
