import { useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { StyleSheet, View } from 'react-native';

import { cancelBooking, cancelPreview, isApiError, queryKeys, useApi, type CancelPreview } from '@uzipsa/api';
import { useT, type MessageKey, type T } from '@uzipsa/i18n';
import { BottomSheet, FilterChips, PrimaryButton, TextButton, Txt, light, space, useToast } from '@uzipsa/ui';

const REASONS = ['schedule', 'price', 'provider', 'other'] as const;
type Reason = (typeof REASONS)[number];
const REASON_KEYS: Record<Reason, MessageKey> = {
  schedule: 'cancelReasonSchedule',
  price: 'cancelReasonPrice',
  provider: 'cancelReasonProvider',
  other: 'cancelReasonOther',
};

/** Button label for the preview: the fee to accept, the refund to get, or a plain cancel when nothing was paid. */
export function cancelCta(p: CancelPreview, t: T, won: (n: number) => string) {
  if (p.fee > 0) return t('cancelFeeAccept', { fee: won(p.fee) });
  if (p.refund > 0) return t('cancelRefundCta', { amount: won(p.refund) });
  return t('cancelBooking');
}

/**
 * 예약 취소 (Flutter cancel_booking_sheet): the server's preview (fee and refund per policy), an optional reason, and
 * the cancel with the accepted fee. A changed fee (`fee_changed`) shows the new preview.
 */
export function useCancel(bookingId: string, onDone: () => void) {
  const { t, won, error } = useT();
  const api = useApi();
  const toast = useToast();
  const queryClient = useQueryClient();
  const [preview, setPreview] = useState<CancelPreview | null>(null);
  const [reason, setReason] = useState<Reason | null>(null);
  const [busy, setBusy] = useState(false);

  const open = async () => {
    setBusy(true);
    try {
      setPreview(await cancelPreview(api, bookingId));
    } catch (e) {
      toast(error(e));
    } finally {
      setBusy(false);
    }
  };

  const confirm = async (p: CancelPreview) => {
    setBusy(true);
    try {
      await cancelBooking(api, bookingId, p.fee, reason ?? undefined);
      setPreview(null);
      void queryClient.invalidateQueries({ queryKey: queryKeys.bookings });
      void queryClient.invalidateQueries({ queryKey: queryKeys.booking(bookingId) });
      void queryClient.invalidateQueries({ queryKey: queryKeys.chat });
      toast(t('cancelled'));
      onDone();
    } catch (e) {
      toast(error(e));
      if (isApiError(e, 'fee_changed')) setPreview(await cancelPreview(api, bookingId).catch(() => null));
    } finally {
      setBusy(false);
    }
  };

  const ui = (
    <BottomSheet
      visible={preview !== null}
      title={t('cancelTitle')}
      onClose={() => setPreview(null)}
      closeLabel={t('close')}
    >
      {preview ? (
        <View style={s.body}>
          {!preview.can_cancel ? (
            <Txt color={light.danger}>{t('err_cancellation_window_closed')}</Txt>
          ) : preview.paid === 0 ? null : preview.fee > 0 ? (
            <>
              <Txt>{t('cancelFeeNow', { fee: won(preview.fee), refund: won(preview.refund) })}</Txt>
              {preview.percent != null ? (
                <Txt variant="small" color={light.inkMuted}>
                  {t('cancelTierLine', { days: preview.days_before, percent: preview.percent })}
                </Txt>
              ) : null}
            </>
          ) : (
            <Txt>{t('cancelFree')}</Txt>
          )}
          {preview.refund > 0 ? (
            <Txt variant="small" color={light.inkMuted}>
              {t('cancelMethodLine')}
            </Txt>
          ) : null}
          {preview.can_cancel ? (
            <>
              <Txt variant="label">{t('cancelReasonTitle')}</Txt>
              <FilterChips
                options={REASONS.map((r) => ({ key: r, label: t(REASON_KEYS[r]) }))}
                value={reason ?? ('' as Reason)}
                onChange={(r) => setReason(r === reason ? null : r)}
              />
              <PrimaryButton label={cancelCta(preview, t, won)} busy={busy} onPress={() => void confirm(preview)} />
            </>
          ) : null}
          <TextButton label={t('cancelKeep')} onPress={() => setPreview(null)} color={light.inkSoft} />
        </View>
      ) : null}
    </BottomSheet>
  );
  return { open, busy, ui };
}

const s = StyleSheet.create({ body: { gap: space.md, paddingBottom: space.lg } });
