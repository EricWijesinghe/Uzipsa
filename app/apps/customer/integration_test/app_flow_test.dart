// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

// End-to-end golden path against a real dev API.
//
// Skipped unless E2E=true. Run from apps/customer:
//   flutter test integration_test/app_flow_test.dart \
//     --dart-define=E2E=true \
//     --dart-define=API_BASE=https://<dev-api-host> \
//     --dart-define=E2E_PHONE=01012345678
//
// The dev API must run with DEV_MODE on, so /auth/otp returns `dev_code` and the code
// screen pre-fills it. Without that, the test stops at the code step and fails loudly.
import 'package:core/core.dart';
import 'package:customer/main.dart';
import 'package:customer/state.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:integration_test/integration_test.dart';
import 'package:test_support/test_support.dart';

const _runE2e = bool.fromEnvironment('E2E');
const _phone = String.fromEnvironment('E2E_PHONE', defaultValue: '01012345678');

/// The seeded moving group's Korean title (server data from /v1/service-groups, not a message key).
const _movingGroup = '이사·입주 청소';

void main() {
  IntegrationTestWidgetsFlutterBinding.ensureInitialized();

  testWidgets(
    'golden path: guest home, sign in with the dev code from More, open a service group',
    skip: !_runE2e,
    (tester) async {
      final session = Session(namespace: 'e2e-customer');
      await session.clear(); // start signed out, whatever the device kept
      final api = ApiClient(baseUrl: defaultApiBase(), session: session);
      final locale = LocaleController();
      final theme = ThemeController();
      await locale.set(const Locale('ko'));
      await theme.set(ThemeMode.dark);
      final app = AppState(api, Realtime(api));

      await tester.pumpWidget(
        CustomerApp(session: session, app: app, locale: locale, theme: theme),
      );
      final t = lookupT(const Locale('ko'));

      // The app opens guest-first on the home tab; sign-in starts from the More tab's guest card.
      await pumpUntilFound(
        tester,
        find.text(t.tabHome),
        timeout: const Duration(seconds: 20),
      );
      await tester.tap(find.text(t.tabMore));
      await settle(tester);
      await tester.tap(find.text(t.introStart).first);
      await settle(tester, duration: const Duration(seconds: 2));
      // The sign-in sheet may open on the intro first; its button is the last match.
      if (find.byType(TextField).evaluate().isEmpty) {
        await tester.tap(find.text(t.introStart).last);
        await settle(tester, duration: const Duration(seconds: 2));
      }

      await tester.enterText(find.byType(TextField).first, _phone);
      await settle(tester, duration: const Duration(milliseconds: 300));
      // The required signup consents are ticked before the code can be sent.
      for (final box in find.byType(CheckboxListTile).evaluate().toList()) {
        await tester.ensureVisible(find.byWidget(box.widget));
        await tester.tap(find.byWidget(box.widget));
        await settle(tester, duration: const Duration(milliseconds: 200));
      }
      await tester.tap(find.text(t.loginSendCode));
      await settle(tester, duration: const Duration(seconds: 2));

      // Dev code is pre-filled on the code step.
      await pumpUntilFound(
        tester,
        find.text(t.loginVerify),
        timeout: const Duration(seconds: 15),
      );
      await tester.tap(find.text(t.loginVerify));
      await settle(tester, duration: const Duration(seconds: 3));

      if (find.text(t.profileTitle).evaluate().isNotEmpty) {
        await tester.enterText(find.byType(TextField).first, 'E2E 고객');
        await settle(tester, duration: const Duration(milliseconds: 300));
        await tester.tap(find.text(t.profileDone));
        await settle(tester, duration: const Duration(seconds: 2));
      }
      expect(session.signedIn, isTrue, reason: 'signed in through the server');

      // Home is a grid of service groups; the moving group opens its own screen (the chooser).
      await tester.tap(find.text(t.tabHome).first);
      await settle(tester, duration: const Duration(seconds: 2));
      await pumpUntilFound(
        tester,
        find.text(_movingGroup),
        timeout: const Duration(seconds: 15),
      );
      await tester.tap(find.text(_movingGroup).first);
      await settle(tester, duration: const Duration(seconds: 3));
      expect(find.byType(BackButton), findsWidgets);

      await session.logout();
    },
  );
}
