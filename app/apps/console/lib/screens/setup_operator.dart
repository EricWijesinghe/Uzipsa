// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

import 'package:core/core.dart';
import 'package:flutter/material.dart';
import 'package:ui/ui.dart';

import '../state.dart';
import '../widgets/owner_totp_dialog.dart';

/// The Toss payouts switch (settings row `payout_toss_switch`). Each flip needs the owner's code; the
/// server also accepts the old env switch, so this can only add, never remove, an env-enabled setup.
class TossPayoutSwitchCard extends StatefulWidget {
  const TossPayoutSwitchCard({super.key, required this.on});
  final bool on;

  @override
  State<TossPayoutSwitchCard> createState() => _TossPayoutSwitchCardState();
}

class _TossPayoutSwitchCardState extends State<TossPayoutSwitchCard> {
  late bool _on = widget.on;

  Future<void> _flip(bool v) async {
    final api = context.api, t = context.t;
    final ok = await runOwnerAction(context, (h) async {
      await api.put('/admin/setup/payout/switch', {'on': v}, h);
      return true;
    }, done: v ? t.cRbPayoutOn : t.cRbPayoutOff);
    if (ok == true && mounted) setState(() => _on = v);
  }

  @override
  Widget build(BuildContext context) => AppCard(
    child: SwitchListTile(
      contentPadding: EdgeInsets.zero,
      title: KeepAllText(
        context.t.cRbPayoutSwitch,
        style: context.text.titleSmall,
      ),
      subtitle: KeepAllText(context.t.cRbPayoutSwitchHint),
      value: _on,
      onChanged: _flip,
    ),
  );
}
