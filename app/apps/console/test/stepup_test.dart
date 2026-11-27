// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

import 'package:console/screens/stepup.dart';
import 'package:console/state.dart';
import 'package:core/core.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:test_support/test_support.dart';

import 'support/console_host.dart';

const _deletePath = '/admin/privacy/customers/c-1/delete';
const _stepUpPath = '/auth/staff/step-up';

/// A button that runs one sensitive call through [withStepUp]. Errors that escape are recorded, not thrown.
Widget _probe(List<Object> escaped) => Center(
  child: Builder(
    builder: (ctx) => TextButton(
      onPressed: () async {
        try {
          await withStepUp(
            ctx,
            () => ctx.api.post(_deletePath, {'phone': '01012345678'}),
          );
        } on ApiException catch (e) {
          escaped.add(e);
        }
      },
      child: const Text('run'),
    ),
  ),
);

/// The delete answers stepup_required until a call carries the step-up token.
FakeApi _fakeWithStepUpRequired(int Function() attempts) {
  return FakeApi()
    ..on('POST', _deletePath, (call) {
      attempts();
      return call.headers['X-Step-Up'] == 'step-1'
          ? const ApiReply(200, {'ok': true})
          : const ApiReply(403, {
              'error': {'code': 'stepup_required'},
            });
    })
    ..reply('POST', _stepUpPath, {
      'stepup_token': 'step-1',
      'valid_minutes': 5,
    });
}

void main() {
  testWidgets(
    'a stepup_required answer asks for the password, then retries with the token',
    (tester) async {
      setViewport(tester, tallPhoneSize);
      var attempts = 0;
      final fake = _fakeWithStepUpRequired(() => ++attempts);
      final env = await TestEnv.create(fake: fake, role: 'staff_admin');
      await pumpConsoleScreen(tester, env, _probe([]));

      await tester.tap(find.text('run'));
      await pumpUntilFound(tester, find.text(koT.cStepUpTitle));
      final field = tester.widget<TextField>(find.byType(TextField));
      expect(field.obscureText, isTrue, reason: 'a password field');
      await tester.enterText(find.byType(TextField), 'my-password-123');
      await tester.tap(find.text(koT.cStepUpConfirm));
      await settle(tester);

      expect(fake.callsTo('POST', _stepUpPath).single.body, {
        'password': 'my-password-123',
      });
      expect(fake.callsTo('POST', _deletePath), hasLength(2));
      expect(attempts, 2);
      expect(find.text(koT.cStepUpTitle), findsNothing);

      // The token stays in memory for its minutes: the next sensitive call goes through without a prompt.
      await tester.tap(find.text('run'));
      await settle(tester);
      expect(find.text(koT.cStepUpTitle), findsNothing);
      expect(fake.callsTo('POST', _stepUpPath), hasLength(1));
      expect(
        fake.callsTo('POST', _deletePath).last.headers['X-Step-Up'],
        'step-1',
      );
      await unmount(tester);
    },
  );

  testWidgets(
    'cancelling the prompt sends nothing and keeps the action refused',
    (tester) async {
      setViewport(tester, tallPhoneSize);
      var attempts = 0;
      final fake = _fakeWithStepUpRequired(() => ++attempts);
      final escaped = <Object>[];
      final env = await TestEnv.create(fake: fake, role: 'staff_admin');
      await pumpConsoleScreen(tester, env, _probe(escaped));

      await tester.tap(find.text('run'));
      await pumpUntilFound(tester, find.text(koT.cStepUpTitle));
      await tester.tap(find.text(koT.cStepUpCancel));
      await settle(tester);

      expect(fake.callsTo('POST', _stepUpPath), isEmpty);
      expect(fake.callsTo('POST', _deletePath), hasLength(1));
      expect(escaped.single, isA<ApiException>());
      await unmount(tester);
    },
  );

  testWidgets('a wrong password keeps the prompt open with the reason', (
    tester,
  ) async {
    setViewport(tester, tallPhoneSize);
    final fake = FakeApi()
      ..reply('POST', _deletePath, {
        'error': {'code': 'stepup_required'},
      }, status: 403)
      ..reply('POST', _stepUpPath, {
        'error': {'code': 'wrong_password'},
      }, status: 400);
    final env = await TestEnv.create(fake: fake, role: 'staff_admin');
    await pumpConsoleScreen(tester, env, _probe([]));

    await tester.tap(find.text('run'));
    await pumpUntilFound(tester, find.text(koT.cStepUpTitle));
    await tester.enterText(find.byType(TextField), 'not-it');
    await tester.tap(find.text(koT.cStepUpConfirm));
    await settle(tester);

    expect(find.text(koT.cStepUpTitle), findsOneWidget);
    expect(find.text(koT.err_wrong_password), findsOneWidget);
    expect(fake.callsTo('POST', _deletePath), hasLength(1));
    await unmount(tester);
  });
}
