// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:ui/ui.dart';

// M14.1: an icon the office uploaded in the console arrives as its public link and shows in place of the art.
void main() {
  testWidgets(
    'a service icon link shows the uploaded picture at the art size',
    (tester) async {
      const url =
          'https://api.test/v1/files/0123456789abcdef0123456789abcdef.webp';
      await tester.pumpWidget(
        MaterialApp(
          theme: buildTheme(BrandConfig.placeholder, Brightness.light),
          home: const Center(child: Icon3D(url, size: 44)),
        ),
      );
      final shown = tester
          .widgetList<Image>(find.byType(Image))
          .where(
            (i) =>
                i.image is NetworkImage && (i.image as NetworkImage).url == url,
          );
      expect(shown, hasLength(1));
      expect(
        tester.getSize(find.byKey(const ValueKey('icon3d:$url'))),
        const Size(44, 44),
      );
      // Network images fail in tests; the error falls back to the plate.
      await tester.pumpAndSettle();
    },
  );

  testWidgets('an art id still shows the bundled art', (tester) async {
    await tester.pumpWidget(
      MaterialApp(
        theme: buildTheme(BrandConfig.placeholder, Brightness.light),
        home: const Center(child: Icon3D('svc_move', size: 44)),
      ),
    );
    expect(
      tester
          .widgetList<Image>(find.byType(Image))
          .any((i) => i.image is NetworkImage),
      isFalse,
    );
  });
}
