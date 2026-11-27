// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

import 'package:core/core.dart';
import 'package:flutter/material.dart';
import 'package:ui/ui.dart';

import '../state.dart';
import 'confirm_action.dart';
import 'staff_code_dialogs.dart';
import 'stepup.dart';

/// Owner-initiated password reset by one-time SMS code, texted to the staff member's own phone. It works once,
/// for 24 hours. A code the admin could see would be that account's password, so a reset never shows it.
/// With `invite`, the staff member has not set a password yet, so the code activates the account instead and may
/// also be shown once for the owner to hand over.
Future<void> issueStaffPasswordReset(
  BuildContext context,
  Json staff, {
  bool invite = false,
}) async {
  final t = context.t;
  final prompt = invite ? t.cStaffInviteResend : t.cStaffReset;
  if (!await confirmAction(context, prompt) || !context.mounted) return;
  // An admin account (the owner's included) gets a code only through the owner gate (password step-up).
  final delivery = invite
      ? await pickCodeDelivery(context, needsPhone: staff['has_phone'] != true)
      : const CodeDelivery('sms', null);
  if (delivery == null || !context.mounted) return;
  try {
    final r =
        await withStepUp(
              context,
              () => context.api.post(
                '/admin/staff/${staff['id']}/password-reset',
                {'channel': delivery.channel, 'phone': delivery.phone},
              ),
            )
            as Json;
    if (!context.mounted) return;
    await showSentCode(context, r, t.cStaffResetTitle);
  } catch (e) {
    if (context.mounted) showToast(context, t.error(e));
  }
}
