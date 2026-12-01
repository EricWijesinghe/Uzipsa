// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

import 'package:console/screens/owner_account.dart';
import 'package:console/widgets/owner_forms.dart';
import 'package:core/core.dart';
import 'package:flutter/material.dart';
import 'package:flutter_localizations/flutter_localizations.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:test_support/test_support.dart';

import 'support/console_host.dart';

Widget _app(Widget child) => MaterialApp(
  locale: const Locale('ko'),
  supportedLocales: const [Locale('ko'), Locale('en')],
  localizationsDelegates: const [
    T.delegate,
    GlobalMaterialLocalizations.delegate,
    GlobalWidgetsLocalizations.delegate,
    GlobalCupertinoLocalizations.delegate,
  ],
  home: Scaffold(body: child),
);

/// Opens [open] from a button and stores whatever the dialog resolves to in [result].
Future<void> _openFrom(
  WidgetTester tester,
  Future<Object?> Function(BuildContext) open,
  List<Object?> result,
) async {
  await tester.pumpWidget(
    _app(
      Builder(
        builder: (context) => TextButton(
          onPressed: () async => result.add(await open(context)),
          child: const Text('open'),
        ),
      ),
    ),
  );
  await tester.tap(find.text('open'));
  await tester.pumpAndSettle();
}

void main() {
  testWidgets(
    'an admin finds no way to claim the owner role, even with none set',
    (tester) async {
      setViewport(tester, tallPhoneSize);
      final fake = FakeApi()
        ..reply('GET', '/admin/me/account', {
          'id': 's-1',
          'is_owner': false,
          'owner_exists': false,
          'active_sessions': 1,
        });
      final env = await TestEnv.create(fake: fake, role: 'staff_admin');
      await pumpConsoleScreen(tester, env, const OwnerAccountScreen());
      await pumpUntilFound(tester, find.text(koT.oaNotOwner));
      expect(find.text(koT.oaClaim), findsNothing);
      expect(fake.callsTo('POST', '/admin/owner/claim'), isEmpty);
      await unmount(tester);
    },
  );

  testWidgets(
    'the owner screen has no recovery codes and the handover sends the new owner and the typed email',
    (tester) async {
      setViewport(tester, tallPhoneSize);
      final fake = FakeApi()
        ..reply('GET', '/admin/me/account', {
          'id': 'o-1',
          'is_owner': true,
          'owner_exists': true,
          'alert_phone_masked': null,
          'active_sessions': 1,
        })
        ..reply('GET', '/admin/staff', [
          {
            'id': 'a-2',
            'name': '김관리',
            'email': 'a2@test.local',
            'role': 'admin',
            'active': true,
          },
        ])
        ..reply('POST', '/admin/owner/transfer', {'ok': true});
      final env = await TestEnv.create(fake: fake, role: 'staff_admin');
      await pumpConsoleScreen(tester, env, const OwnerAccountScreen());
      await pumpUntilFound(tester, find.text(koT.oaTransfer));
      expect(find.textContaining('복구 코드'), findsNothing);

      await tester.ensureVisible(
        find.widgetWithText(FilledButton, koT.oaTransfer),
      );
      await tester.tap(find.widgetWithText(FilledButton, koT.oaTransfer));
      await pumpUntilFound(tester, find.text('김관리'));
      await tester.tap(find.text('김관리'));
      await settle(tester);
      await tester.enterText(find.byType(TextField).last, ' a2@test.local ');
      await tester.pump();
      await tester.tap(find.widgetWithText(FilledButton, koT.oaTransfer).last);
      await settle(tester);

      expect(fake.callsTo('POST', '/admin/owner/transfer').single.body, {
        'to': 'a-2',
        'confirm': 'a2@test.local',
      });
      await unmount(tester);
    },
  );

  testWidgets(
    'a form with two fields stays disabled until both are filled and trims values',
    (tester) async {
      final result = <Object?>[];
      await _openFrom(
        tester,
        (c) => askFields(
          c,
          title: 'T',
          body: 'B',
          confirm: 'OK',
          fields: const [FieldSpec('a'), FieldSpec('b', obscure: true)],
        ),
        result,
      );

      FilledButton confirm() =>
          tester.widget<FilledButton>(find.byType(FilledButton));
      expect(confirm().onPressed, isNull);

      await tester.enterText(find.byType(TextField).at(0), '  one  ');
      await tester.pump();
      expect(confirm().onPressed, isNull);

      await tester.enterText(find.byType(TextField).at(1), 'two');
      await tester.pump();
      expect(confirm().onPressed, isNotNull);

      await tester.tap(find.byType(FilledButton));
      await tester.pumpAndSettle();
      expect(result, [
        ['one', 'two'],
      ]);
    },
  );
}
