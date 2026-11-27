// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

import 'package:core/core.dart';
import 'package:flutter/material.dart';
import 'package:ui/ui.dart';

import '../state.dart';
import 'confirm_action.dart';
import 'stepup.dart';

/// Sample customers, partners and bookings for demos and training. Loading refuses over real bookings.
/// Removing it needs the owner, who enters the password again.
class DemoTab extends StatelessWidget {
  const DemoTab({super.key});

  @override
  Widget build(BuildContext context) {
    final t = context.t;
    final admin = context.console.isAdmin;
    return ListView(
      padding: const EdgeInsets.all(Space.lg),
      children: [
        KeepAllText(t.cgDemoTitle, style: context.text.titleMedium),
        const SizedBox(height: Space.xs),
        KeepAllText(t.cgDemoBody, style: context.text.bodySmall),
        const SizedBox(height: Space.md),
        FilledButton(
          onPressed: admin ? () => _load(context) : null,
          child: KeepAllText(t.cgDemoLoad),
        ),
        const SizedBox(height: Space.sm),
        OutlinedButton(
          onPressed: admin ? () => _clear(context) : null,
          child: KeepAllText(t.cgDemoClear),
        ),
        const SizedBox(height: Space.xs),
        KeepAllText(t.cgDemoClearBody, style: context.text.bodySmall),
      ],
    );
  }

  Future<void> _load(BuildContext context) async {
    final t = context.t;
    try {
      await context.api.post('/admin/demo/load');
      if (context.mounted) showToast(context, t.cgDemoLoaded);
    } on ApiException catch (e) {
      if (!context.mounted) return;
      showToast(context, switch (e.code) {
        'demo_real_data' => t.cgDemoRealData,
        'demo_already_loaded' => t.cgDemoAlready,
        _ => t.error(e),
      });
    }
  }

  Future<void> _clear(BuildContext context) async {
    final t = context.t;
    if (!await confirmAction(context, t.cgDemoClear) || !context.mounted) {
      return;
    }
    try {
      await withStepUp(context, () => context.api.post('/admin/demo/clear'));
      if (context.mounted) showToast(context, t.cgDemoCleared);
    } on ApiException catch (e) {
      if (context.mounted) showToast(context, t.error(e));
    }
  }
}
