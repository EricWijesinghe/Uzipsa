// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

import 'package:core/core.dart';
import 'package:customer/main.dart';
import 'package:customer/state.dart';
import 'package:flutter/material.dart';
import 'package:flutter/rendering.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:test_support/test_support.dart';
import 'package:ui/ui.dart';

import 'support/customer_routes.dart';
import 'support/golden_fonts.dart';

/// home.dart's cap on the toggle width.
const _toggleMaxWidth = 220.0;

/// The live brand (DODA 2026-11): 우집사 / Uzipsa.
const _brand = BrandConfig(
  name: '우집사',
  nameEn: 'Uzipsa',
  primary: Color(0xFF00838F),
  primaryDeep: Color(0xFF006064),
  fresh: Color(0xFF1E9EBA),
  sun: Color(0xFFFFD95A),
);

Future<T> _pumpHome(
  WidgetTester tester,
  String lang,
  double width,
  double textScale,
) async {
  // Real Dahae Sans metrics: the test font draws every glyph a full em wide.
  await loadGoldenFonts(tester);
  setViewport(tester, Size(width, 780));
  tester.platformDispatcher.textScaleFactorTestValue = textScale;
  addTearDown(tester.platformDispatcher.clearTextScaleFactorTestValue);
  final fake = FakeApi();
  stockCustomerApi(fake);
  final env = await TestEnv.create(fake: fake, localeCode: lang);
  final brand = BrandController(api: env.api, fallback: _brand);
  addTearDown(brand.dispose);
  await tester.pumpWidget(
    CustomerApp(
      session: env.session,
      app: AppState(env.api, FakeRealtime(env.api)),
      locale: env.locale,
      theme: env.theme,
      brand: brand,
    ),
  );
  final t = lookupT(Locale(lang));
  await pumpUntilFound(tester, find.text(t.tabHome));
  await settle(tester, duration: const Duration(milliseconds: 600));
  return t;
}

void main() {
  // DODA 2026-11: no logo or name in the home header; the all / PICK toggle sits on the screen's centre line.
  for (final lang in ['ko', 'en']) {
    for (final width in [320.0, 360.0, 390.0, 430.0]) {
      for (final scale in [1.0, 1.3]) {
        testWidgets(
          '[$lang ${width.toInt()}dp x$scale] header: centred toggle, no logo',
          (tester) async {
            final t = await _pumpHome(tester, lang, width, scale);
            final bar = find.byType(AppBar);
            final toggle = find.byWidgetPredicate((w) => w is SegmentedControl);
            final bell = find.descendant(
              of: bar,
              matching: find.byType(IconButton),
            );

            expect(find.byType(DahaeLogo), findsNothing);
            expect(
              find.descendant(
                of: bar,
                matching: find.text(_brand.nameFor(lang)),
              ),
              findsNothing,
            );

            final box = tester.getRect(toggle);
            if (width >= 360) {
              expect(box.center.dx, closeTo(width / 2, 0.5));
            } else {
              // Too narrow to centre a full toggle beside the bell: it keeps the toolbar gap to the bell instead.
              expect(
                box.right,
                closeTo(tester.getRect(bell).left - Space.sm, 0.5),
              );
              expect(box.left, greaterThanOrEqualTo(Space.gutter));
            }
            expect(box.right, lessThan(tester.getRect(bell).left));
            expect(box.width, _toggleMaxWidth);

            for (final label in [
              t.dhHomeAll,
              t.dhHomePick(_brand.nameFor(lang)),
            ]) {
              final p = tester.renderObject<RenderParagraph>(
                find.descendant(of: toggle, matching: find.text(label)),
              );
              expect(p.didExceedMaxLines, isFalse, reason: label);
              // Still readable: the labels shrink to fit but stay at 12sp or more.
              expect(
                p.textScaler.scale(p.text.style!.fontSize!),
                greaterThanOrEqualTo(12),
                reason: label,
              );
            }
            expect(tester.takeException(), isNull);
            await unmount(tester);
          },
        );
      }
    }
  }
}
