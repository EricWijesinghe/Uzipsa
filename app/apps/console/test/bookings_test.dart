// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

import 'package:core/core.dart';

import 'dart:async';

import 'package:console/screens/bookings.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:test_support/test_support.dart';
import 'package:ui/ui.dart';

import 'support/console_host.dart';

const _row = 'B-20260101-0001';

/// A schedule row leads with the visit hour and the service (the day is on the date line above).
String _rowAt(String service) =>
    '${hourLabel(9, 'ko')} · ${koT.serviceShort(service)}';

/// The payment request form as the chat opens it, for the booking [detail].
Future<void> _openPaymentRequest(
  WidgetTester tester,
  TestEnv env,
  Json detail,
) async {
  await pumpConsoleScreen(
    tester,
    env,
    Builder(
      builder: (context) => TextButton(
        onPressed: () => showPaymentRequest(context, detail),
        child: const Text('open'),
      ),
    ),
  );
  await tester.tap(find.text('open'));
  await settle(tester);
}

void main() {
  testWidgets(
    'wide layout: picking a booking opens its panel beside the list',
    (tester) async {
      setViewport(tester, wideSize);
      final fake = FakeApi()
        ..reply('GET', '/admin/bookings', [
          bookingJson(id: 'bk-1', number: _row, status: 2),
        ])
        ..onGet('/admin/bookings/bk-1', (_) => bookingDetail(status: 2));
      stockConsoleApi(fake);
      final env = await TestEnv.create(fake: fake, role: 'staff_admin');
      await pumpConsoleScreen(tester, env, const BookingsScreen());
      await pumpUntilFound(tester, find.text(_rowAt('studio')));

      expect(
        find.text(koT.cCalTitle),
        findsOneWidget,
        reason: 'nothing picked yet: the paid-visit calendar',
      );
      await tester.tap(find.text(_rowAt('studio')));
      await settle(tester);

      expect(find.text(koT.cCalTitle), findsNothing);
      expect(
        find.text(koT.cCalBack),
        findsOneWidget,
        reason: 'a way back to the calendar',
      );
      expect(find.text(koT.cChangeStatus), findsOneWidget);
      expect(find.byType(VerticalDivider), findsOneWidget);
      await unmount(tester);
    },
  );

  testWidgets(
    'status change is busy-guarded: a second tap while saving sends nothing',
    (tester) async {
      setViewport(tester, wideSize);
      final gate = Completer<Object?>();
      final fake = FakeApi()
        ..reply('GET', '/admin/bookings', [
          bookingJson(id: 'bk-1', number: _row, status: 2),
        ])
        ..onGet('/admin/bookings/bk-1', (_) => bookingDetail(status: 2))
        ..reply('GET', '/config', {
          'booking': {'consult_first': true},
        })
        ..onPost('/admin/bookings/bk-1/status', (_) => gate.future);
      stockConsoleApi(fake);
      final env = await TestEnv.create(fake: fake, role: 'staff_admin');
      final state = await pumpConsoleScreen(
        tester,
        env,
        const BookingsScreen(),
      );
      await state.loadConfig();
      await pumpUntilFound(tester, find.text(_rowAt('studio')));
      await tester.tap(find.text(_rowAt('studio')));
      await settle(tester);

      final markDone = find.widgetWithText(FilledButton, koT.cMarkDone);
      await tester.tap(markDone);
      await settle(tester);
      // No undo after completion: one click must not finish a booking.
      expect(find.text(koT.cMarkDoneAskV1), findsOneWidget);
      expect(fake.callsTo('POST', '/admin/bookings/bk-1/status'), isEmpty);
      await tester.tap(
        find.descendant(
          of: find.byType(AlertDialog),
          matching: find.widgetWithText(FilledButton, koT.cMarkDone),
        ),
      );
      await tester.pump();
      await tester.pump(const Duration(milliseconds: 300));
      expect(
        tester.widget<FilledButton>(markDone).onPressed,
        isNull,
        reason: 'disabled while the request is in flight',
      );
      await tester.tap(markDone, warnIfMissed: false);
      await settle(tester);
      expect(fake.callsTo('POST', '/admin/bookings/bk-1/status'), hasLength(1));

      gate.complete({'ok': true});
      await settle(tester);
      expect(fake.lastCall('POST', '/admin/bookings/bk-1/status')!.json, {
        'status': 3,
      });
      await unmount(tester);
    },
  );

  Future<FakeApi> openFarQuote(WidgetTester tester, String role) async {
    final quoteBooking = bookingJson(
      id: 'bk-1',
      number: _row,
      serviceCode: 'move_out',
      status: 0,
      estimate: 100000,
      answers: {'cleaning_type': 'standard'},
    );
    final fake = FakeApi()
      ..reply('GET', '/admin/bookings', [quoteBooking])
      ..onGet(
        '/admin/bookings/bk-1',
        (_) => bookingDetail(
          status: 0,
          answers: {'cleaning_type': 'standard'},
          estimate: {
            'base': 90000,
            'extras': 0,
            'surcharge_bps': 0,
            'before_vat': 90000,
            'total': 100000,
          },
        ),
      )
      ..reply('GET', '/admin/bookings/bk-1/quotes', const <Json>[])
      ..onPost(
        '/admin/bookings/bk-1/send-quote',
        (c) => c.json['override'] == true
            ? {'ok': true}
            : const ApiReply(409, {
                'error': {'code': 'quote_override_required'},
              }),
      );
    stockConsoleApi(fake);
    final env = await TestEnv.create(fake: fake, role: role);
    await _openPaymentRequest(
      tester,
      env,
      bookingDetail(
        status: 0,
        answers: {'cleaning_type': 'standard'},
        estimate: {
          'base': 90000,
          'extras': 0,
          'surcharge_bps': 0,
          'before_vat': 90000,
          'total': 100000,
        },
      ),
    );
    await tester.enterText(
      find.widgetWithText(TextField, koT.cFinalPrice),
      '400000',
    );
    await tester.ensureVisible(
      find.widgetWithText(PrimaryButton, koT.cSendQuote),
    );
    await settle(tester, duration: const Duration(milliseconds: 300));
    await tester.tap(find.widgetWithText(PrimaryButton, koT.cSendQuote));
    await settle(tester);
    return fake;
  }

  testWidgets(
    'a price far from the estimate: the admin sees price, estimate and ratio, then overrides',
    (tester) async {
      setViewport(tester, wideSize);
      final fake = await openFarQuote(tester, 'staff_admin');

      expect(
        find.text(
          koT.cQuoteOverrideBody(
            formatWon(400000, 'ko'),
            formatWon(58000, 'ko'),
            '6.9',
          ),
        ),
        findsOneWidget,
      );
      await tester.tap(find.widgetWithText(FilledButton, koT.cQuoteOverride));
      await settle(tester);

      final calls = fake.callsTo('POST', '/admin/bookings/bk-1/send-quote');
      expect(calls, hasLength(2));
      expect(calls.first.json.containsKey('override'), isFalse);
      expect(calls.last.json['override'], isTrue);
      await unmount(tester);
    },
  );

  testWidgets(
    'a consultant gets no override dialog, only the admin-approval message',
    (tester) async {
      setViewport(tester, wideSize);
      final fake = await openFarQuote(tester, 'staff_consultant');

      expect(find.byType(AlertDialog), findsNothing);
      expect(find.text(koT.cQuoteNeedsAdmin), findsOneWidget);
      expect(
        fake.callsTo('POST', '/admin/bookings/bk-1/send-quote'),
        hasLength(1),
      );
      await unmount(tester);
    },
  );
  testWidgets(
    'a sent request shows in the payment request form: amount, 견적 발송 chip, resend and revise',
    (tester) async {
      setViewport(tester, wideSize);
      final sent = bookingJson(
        id: 'bk-1',
        number: _row,
        serviceCode: 'move_out',
        status: 0,
        estimate: 58000,
        finalPrice: 60000,
        answers: {'cleaning_type': 'standard'},
      );
      final fake = FakeApi()
        ..reply('GET', '/admin/bookings', [sent])
        ..onGet(
          '/admin/bookings/bk-1',
          (_) => bookingDetail(
            status: 0,
            answers: {'cleaning_type': 'standard'},
            finalPrice: 60000,
          ),
        )
        ..reply('GET', '/admin/bookings/bk-1/quotes', const <Json>[])
        ..reply('POST', '/admin/bookings/bk-1/resend-quote', {'ok': true});
      stockConsoleApi(fake);
      final env = await TestEnv.create(fake: fake, role: 'staff_admin');
      await _openPaymentRequest(
        tester,
        env,
        bookingDetail(
          status: 0,
          answers: {'cleaning_type': 'standard'},
          finalPrice: 60000,
        ),
      );

      expect(find.widgetWithText(Chip, koT.quoteSentChip), findsOneWidget);
      expect(
        find.textContaining(koT.quoteSentEntry('X', 'Y').split('X').first),
        findsOneWidget,
      );

      await tester.ensureVisible(
        find.widgetWithText(TextButton, koT.quoteResend),
      );
      await tester.tap(find.widgetWithText(TextButton, koT.quoteResend));
      await settle(tester);
      expect(
        fake.callsTo('POST', '/admin/bookings/bk-1/resend-quote'),
        hasLength(1),
      );

      await tester.enterText(
        find.widgetWithText(TextField, koT.cFinalPrice),
        '70000',
      );
      await tester.ensureVisible(
        find.widgetWithText(TextButton, koT.quoteRevise),
      );
      await tester.tap(find.widgetWithText(TextButton, koT.quoteRevise));
      await settle(tester);
      expect(
        tester
            .widget<TextField>(find.widgetWithText(TextField, koT.cFinalPrice))
            .controller!
            .text,
        '60000',
      );
      await unmount(tester);
    },
  );
}
