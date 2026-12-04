// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

import 'package:core/core.dart';
import 'package:customer/screens/auth.dart';
import 'package:customer/screens/more.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:test_support/test_support.dart';
import 'package:ui/ui.dart';

import 'support/customer_host.dart';

void main() {
  for (final (device, expected) in [
    (const Locale('en', 'US'), 'ko'),
    (const Locale('vi', 'VN'), 'ko'),
  ]) {
    testWidgets(
      'fresh install on a ${device.languageCode} device reads $expected, no picker',
      (tester) async {
        setViewport(tester, phoneSize);
        tester.platformDispatcher.localesTestValue = [device];
        tester.platformDispatcher.localeTestValue = device;
        addTearDown(tester.platformDispatcher.clearAllTestValues);
        final env = await TestEnv.create(signedIn: false, localeCode: null);

        expect(
          env.locale.locale,
          const Locale('ko'),
          reason: 'no choice yet: Korean whatever the device',
        );
        expect(env.storage.data['app.locale'], isNull);

        await pumpCustomerScreen(tester, env, const IntroScreen());
        await settle(tester);
        expect(find.text(lookupT(Locale(expected)).introStart), findsOneWidget);
        await unmount(tester);
      },
    );
  }

  test('a stored archived language reads English and is rewritten', () async {
    final env = await TestEnv.create(signedIn: false, localeCode: 'vi');
    expect(env.locale.locale, const Locale('en'));
    expect(env.storage.data['app.locale'], 'en');
  });

  test('a stored English choice reads English on a Korean device', () async {
    final env = await TestEnv.create(signedIn: false, localeCode: 'en');
    expect(env.locale.locale, const Locale('en'));
  });

  testWidgets(
    'the old "follow the device" value reads Korean on an English browser',
    (tester) async {
      tester.platformDispatcher.localesTestValue = [const Locale('en', 'US')];
      tester.platformDispatcher.localeTestValue = const Locale('en', 'US');
      addTearDown(tester.platformDispatcher.clearAllTestValues);
      final env = await TestEnv.create(signedIn: false, localeCode: 'system');
      expect(env.locale.locale, const Locale('ko'));

      await env.locale.set(const Locale('en'));
      expect(env.storage.data['app.locale'], 'en');
      final again = LocaleController(storage: env.storage);
      await again.restore();
      expect(again.locale, const Locale('en'), reason: 'the picked language');
    },
  );

  testWidgets('the language screen offers only Korean and English', (
    tester,
  ) async {
    setViewport(tester, phoneSize);
    final env = await TestEnv.create(signedIn: false);
    await pumpCustomerScreen(tester, env, const LanguageScreen());
    await settle(tester);
    expect(find.byType(OptionCard), findsNWidgets(2));
    expect(find.text(koT.langSystem), findsNothing);
    await unmount(tester);
  });
}
