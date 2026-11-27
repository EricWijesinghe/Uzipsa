// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

import 'package:console/screens/owner_reset.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:test_support/test_support.dart';

import 'support/console_host.dart';

const _resetPath = '/auth/staff/owner-reset';

Widget _probe() => Center(
  child: Builder(
    builder: (ctx) => TextButton(
      onPressed: () => showOwnerReset(ctx, email: 'owner@test.local'),
      child: const Text('open'),
    ),
  ),
);

void main() {
  testWidgets(
    'the owner reset form sends the email, server code and new password',
    (tester) async {
      setViewport(tester, tallPhoneSize);
      final fake = FakeApi()..reply('POST', _resetPath, {'ok': true});
      final env = await TestEnv.create(fake: fake, signedIn: false);
      await pumpConsoleScreen(tester, env, _probe());

      await tester.tap(find.text('open'));
      await pumpUntilFound(tester, find.text(koT.cOwnerResetTitle));
      final fields = find.byType(TextField);
      expect(
        tester.widget<TextField>(fields.at(2)).obscureText,
        isTrue,
        reason: 'the new password is hidden',
      );
      await tester.enterText(fields.at(1), ' abcd-efgh-jkmn-pqrs ');
      await tester.enterText(fields.at(2), 'New-owner-pass-2026');
      await tester.tap(find.text(koT.cOwnerResetSubmit));
      await settle(tester);

      expect(fake.callsTo('POST', _resetPath).single.body, {
        'email': 'owner@test.local',
        'code': 'abcd-efgh-jkmn-pqrs',
        'new_password': 'New-owner-pass-2026',
      });
      expect(
        find.text(koT.cOwnerResetTitle),
        findsNothing,
        reason: 'closes after success',
      );
    },
  );

  testWidgets('a refused code keeps the form open with the error', (
    tester,
  ) async {
    setViewport(tester, tallPhoneSize);
    final fake = FakeApi()
      ..on(
        'POST',
        _resetPath,
        (_) => const ApiReply(400, {
          'error': {'code': 'reset_code_invalid'},
        }),
      );
    final env = await TestEnv.create(fake: fake, signedIn: false);
    await pumpConsoleScreen(tester, env, _probe());

    await tester.tap(find.text('open'));
    await pumpUntilFound(tester, find.text(koT.cOwnerResetTitle));
    final fields = find.byType(TextField);
    await tester.enterText(fields.at(1), 'WRONG');
    await tester.enterText(fields.at(2), 'New-owner-pass-2026');
    await tester.tap(find.text(koT.cOwnerResetSubmit));
    await settle(tester);

    expect(find.text(koT.cOwnerResetTitle), findsOneWidget);
  });
}
