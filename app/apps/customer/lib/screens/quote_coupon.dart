// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

import 'dart:math' as math;

import 'package:core/core.dart';
import 'package:flutter/material.dart';
import 'package:ui/ui.dart';

import '../state.dart';
import 'flow_widgets.dart';

/// Before paying a sent price: lets the customer put one of their coupons on it, then shows what
/// will be charged. The choice is stored on the booking (`POST /bookings/{id}/coupon`), so both pay
/// paths charge the same amount. Returns the amount now due, or null when the customer backed out.
Future<int?> pickQuoteCoupon(
  BuildContext context, {
  required String bookingId,
  required String serviceCode,
  required int finalPrice,
}) async {
  final app = context.appRead;
  final t = context.t;
  try {
    await app.loadCoupons();
  } on Exception {
    // The list loaded at sign-in still works.
  }
  if (!context.mounted) return null;
  // A coupon already put on this booking stays in the list, so it can be kept or swapped.
  final usable =
      app.coupons
          .where(
            (c) => c.appliesTo(serviceCode) || c.usedBookingId == bookingId,
          )
          .toList()
        ..sort((a, b) => b.amount.compareTo(a.amount));
  // Empty string = pay without a coupon.
  var picked = '';
  if (usable.isNotEmpty) {
    final choice = await showAppSheet<String>(
      context,
      title: t.coupon,
      builder: (ctx) => SingleChildScrollView(
        padding: const EdgeInsets.fromLTRB(
          Space.gutter,
          0,
          Space.gutter,
          Space.gutter,
        ),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            for (final c in usable)
              ListTile(
                contentPadding: EdgeInsets.zero,
                leading: const Icon3D('ui_coupon', size: 32),
                title: KeepAllText(
                  '−${ctx.won(math.min(c.amount, finalPrice))}',
                  style: ctx.text.titleSmall,
                ),
                subtitle: KeepAllText(c.name),
                onTap: () => Navigator.of(ctx).pop(c.id),
              ),
            ListTile(
              contentPadding: EdgeInsets.zero,
              leading: const Icon(Icons.block_rounded),
              title: KeepAllText(t.couponNone),
              onTap: () => Navigator.of(ctx).pop(''),
            ),
          ],
        ),
      ),
    );
    if (choice == null || !context.mounted) return null;
    picked = choice;
  }
  final Json booking;
  try {
    booking =
        await app.api.post('/bookings/$bookingId/coupon', {
              'coupon_id': picked.isEmpty ? null : picked,
            })
            as Json;
  } on Object catch (e) {
    if (context.mounted) showToast(context, t.error(e));
    return null;
  }
  if (!context.mounted) return null;
  final due = (booking['deposit'] as num).toInt();
  final discount = (booking['discount'] as num? ?? 0).toInt();
  final ok = await showDialog<bool>(
    context: context,
    builder: (ctx) => AlertDialog(
      title: KeepAllText(t.payConfirmTitle),
      content: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          InfoRow(t.payQuoteAmount, ctx.won(finalPrice)),
          if (discount > 0)
            InfoRow(t.payCouponDiscount, '−${ctx.won(discount)}'),
          const Divider(),
          InfoRow(t.payDueAmount, ctx.won(due)),
          const SizedBox(height: Space.sm),
          PayNote(t.payNoExtraCharge),
        ],
      ),
      actions: [
        TextButton(
          onPressed: () => Navigator.of(ctx).pop(false),
          child: KeepAllText(t.cancel),
        ),
        FilledButton(
          style: FilledButton.styleFrom(
            backgroundColor: payFill(ctx),
            foregroundColor: payFill(ctx) == null ? null : Colors.white,
          ),
          onPressed: () => Navigator.of(ctx).pop(true),
          child: KeepAllText(t.quotePayFull),
        ),
      ],
    ),
  );
  // The coupon list changed (one is now held by this booking).
  _reloadCoupons(app);
  return ok == true ? due : null;
}

void _reloadCoupons(AppState app) {
  app.loadCoupons().catchError((Object _) {});
}
