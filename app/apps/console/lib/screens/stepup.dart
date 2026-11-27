// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

import 'package:core/core.dart';
import 'package:flutter/material.dart';
import 'package:ui/ui.dart';

import '../state.dart';
import '../widgets/inline_button.dart';

/// Runs a sensitive or owner-only action. When the server answers 403 stepup_required, asks for the password
/// again, gets a step-up token (kept in memory for its few minutes and sent with every call meanwhile), and runs
/// the action once more. Cancelling rethrows that error. A non-owner gets 403 forbidden first and is never asked.
Future<R> withStepUp<R>(
  BuildContext context,
  Future<R> Function() action,
) async {
  try {
    return await action();
  } on ApiException catch (e) {
    if (e.status != 403 || e.code != 'stepup_required') rethrow;
    if (!context.mounted) rethrow;
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (_) => const _StepUpDialog(),
    );
    if (confirmed != true) rethrow;
    if (!context.mounted) rethrow;
    return action();
  }
}

/// Runs one owner-only request through [withStepUp] and toasts [done]. Resolves to the server's answer, or
/// null when the prompt was cancelled or the request failed (the failure is shown).
Future<dynamic> runOwnerAction(
  BuildContext context,
  Future<dynamic> Function() send, {
  required String done,
}) async {
  try {
    final result = await withStepUp(context, send);
    if (context.mounted) showToast(context, done);
    return result;
  } catch (e) {
    if (context.mounted) showToast(context, context.t.error(e));
    return null;
  }
}

class _StepUpDialog extends StatefulWidget {
  const _StepUpDialog();

  @override
  State<_StepUpDialog> createState() => _StepUpDialogState();
}

class _StepUpDialogState extends State<_StepUpDialog> {
  final _password = TextEditingController();
  bool _busy = false;
  String? _error;

  @override
  void dispose() {
    _password.dispose();
    super.dispose();
  }

  Future<void> _submit() async {
    if (_busy) return;
    setState(() {
      _busy = true;
      _error = null;
    });
    try {
      await Deps.read(context).session.staffStepUp(_password.text);
      if (mounted) Navigator.of(context).pop(true);
    } on ApiException catch (e) {
      if (mounted) setState(() => _error = _message(e));
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  String _message(ApiException e) {
    final t = context.t;
    return switch (e.status) {
      429 => t.cStepUpLocked,
      _ => t.error(e),
    };
  }

  @override
  Widget build(BuildContext context) {
    final t = context.t;
    return AlertDialog(
      // The page gutter instead of the default 40px inset: at phone width "Confirm and continue" then still fits
      // beside Cancel instead of dropping below it.
      insetPadding: const EdgeInsets.symmetric(
        horizontal: Space.gutter,
        vertical: Space.xl,
      ),
      title: KeepAllText(t.cStepUpTitle),
      content: Column(
        mainAxisSize: MainAxisSize.min,
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          KeepAllText(t.cStepUpBody, style: context.text.bodyMedium),
          const SizedBox(height: Space.md),
          TextField(
            controller: _password,
            obscureText: true,
            autofocus: true,
            autofillHints: const [AutofillHints.password],
            decoration: InputDecoration(labelText: t.cPassword),
            onSubmitted: (_) => _submit(),
          ),
          if (_error != null) ...[
            const SizedBox(height: Space.sm),
            KeepAllText(
              _error!,
              style: TextStyle(color: context.colors.danger),
            ),
          ],
        ],
      ),
      actions: [
        TextButton(
          onPressed: _busy ? null : () => Navigator.of(context).pop(false),
          child: KeepAllText(t.cStepUpCancel),
        ),
        // PrimaryButton takes no style: the compact size comes from the theme, under its own gradient style.
        Theme(
          data: Theme.of(context).copyWith(
            filledButtonTheme: FilledButtonThemeData(
              style: compactFilled.merge(
                Theme.of(context).filledButtonTheme.style,
              ),
            ),
          ),
          child: PrimaryButton(
            label: t.cStepUpConfirm,
            busy: _busy,
            onPressed: _submit,
          ),
        ),
      ],
    );
  }
}
