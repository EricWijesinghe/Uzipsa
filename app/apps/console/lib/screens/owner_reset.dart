// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

import 'package:core/core.dart';
import 'package:flutter/material.dart';
import 'package:ui/ui.dart';

import '../state.dart';
import '../widgets/inline_button.dart';

/// The owner forgot the password: a one-time code from `dahae owner-reset` on the server plus a new password.
/// Signs nobody in; the owner signs in with the new password afterwards.
Future<void> showOwnerReset(BuildContext context, {String email = ''}) =>
    showDialog<void>(
      context: context,
      builder: (_) => _OwnerResetDialog(email: email),
    );

class _OwnerResetDialog extends StatefulWidget {
  const _OwnerResetDialog({required this.email});
  final String email;

  @override
  State<_OwnerResetDialog> createState() => _OwnerResetDialogState();
}

class _OwnerResetDialogState extends State<_OwnerResetDialog> {
  late final _email = TextEditingController(text: widget.email);
  final _code = TextEditingController();
  final _password = TextEditingController();
  bool _busy = false;
  String? _error;

  @override
  void dispose() {
    for (final c in [_email, _code, _password]) {
      c.dispose();
    }
    super.dispose();
  }

  Future<void> _submit() async {
    if (_busy) return;
    setState(() {
      _busy = true;
      _error = null;
    });
    try {
      await Deps.read(context).session.staffOwnerReset(
        email: _email.text.trim(),
        code: _code.text.trim(),
        newPassword: _password.text,
      );
      if (!mounted) return;
      showToast(context, context.t.cOwnerResetDone);
      Navigator.of(context).pop();
    } on ApiException catch (e) {
      if (mounted) setState(() => _error = context.t.error(e));
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    final t = context.t;
    return AlertDialog(
      insetPadding: const EdgeInsets.symmetric(
        horizontal: Space.gutter,
        vertical: Space.xl,
      ),
      title: KeepAllText(t.cOwnerResetTitle),
      content: SingleChildScrollView(
        child: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            KeepAllText(t.cOwnerResetBody, style: context.text.bodyMedium),
            const SizedBox(height: Space.md),
            TextField(
              controller: _email,
              keyboardType: TextInputType.emailAddress,
              autofillHints: const [AutofillHints.username],
              decoration: InputDecoration(labelText: t.cEmail),
            ),
            const SizedBox(height: Space.sm),
            TextField(
              controller: _code,
              autocorrect: false,
              textCapitalization: TextCapitalization.characters,
              decoration: InputDecoration(
                labelText: t.cOwnerResetCode,
                hintText: 'ABCD-EFGH-JKLM-NPQR',
              ),
            ),
            const SizedBox(height: Space.sm),
            TextField(
              controller: _password,
              obscureText: true,
              autofillHints: const [AutofillHints.newPassword],
              decoration: InputDecoration(
                labelText: t.oaNewPassword,
                helperText: t.cPasswordRule,
                errorText: _error,
              ),
              onSubmitted: (_) => _submit(),
            ),
          ],
        ),
      ),
      actions: [
        TextButton(
          onPressed: _busy ? null : () => Navigator.of(context).pop(),
          child: KeepAllText(t.cancel),
        ),
        FilledButton(
          style: compactFilled,
          onPressed: _busy ? null : _submit,
          child: KeepAllText(t.cOwnerResetSubmit),
        ),
      ],
    );
  }
}
