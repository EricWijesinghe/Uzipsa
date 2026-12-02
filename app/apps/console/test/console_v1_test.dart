// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

// Uzipsa Version 1 console: four front menu items with the rest folded under 더보기, the payment request dialog
// from the chat, the schedule's stage filter and paid-visit calendar, and the complete / cancel actions.

import 'package:console/nav_sections.dart';
import 'package:console/screens/bookings.dart';
import 'package:console/screens/inbox.dart';
import 'package:core/core.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:test_support/test_support.dart';

import 'support/console_host.dart';

void main() {
  test(
    'the front menu is 상담함 · 예약 일정 · 서비스 가격 · 배너, every other row sits under 더보기',
    () {
      final ids = consoleSections.map((s) => s.id).toList();
      expect(ids.take(4), ['c_chat', 'c_bookings', 'c_pricing', 'c_banner']);
      final main = consoleGroups.first;
      expect(main.ids, ids.take(4).toList());
      expect(main.collapsible, isFalse);
      final more = consoleGroups.last;
      expect(more.collapsible, isTrue, reason: 'starts folded');
      expect(
        [...main.ids, ...more.ids],
        ids,
        reason: 'each row in one group, in order',
      );
      expect(ids, isNot(contains('c_dashboard')));
    },
  );

  testWidgets('the sidebar shows the four front rows and unfolds 더보기 on tap', (
    tester,
  ) async {
    setViewport(tester, wideSize);
    final fake = FakeApi();
    stockConsoleApi(fake);
    final env = await TestEnv.create(fake: fake, role: 'staff_admin');
    await pumpConsoleApp(tester, env);
    await settle(tester, duration: const Duration(milliseconds: 500));

    for (final label in [
      koT.cInbox,
      koT.navSchedule,
      koT.navPrices,
      koT.navBanners,
    ]) {
      expect(
        find.widgetWithText(ListTile, label),
        findsOneWidget,
        reason: label,
      );
    }
    expect(find.widgetWithText(ListTile, koT.cCustomers), findsNothing);
    expect(
      find.text(koT.navHintChat),
      findsOneWidget,
      reason: 'page title line',
    );
    await tester.tap(find.text(koT.navGroupMore));
    await settle(tester);
    expect(find.widgetWithText(ListTile, koT.cCustomers), findsOneWidget);
    await unmount(tester);
  });

  testWidgets(
    'the chat sends a payment request with price, date and hour, titled 결제 요청 and without partner quotes',
    (tester) async {
      setViewport(tester, wideSize);
      final visit = DateTime.now().add(const Duration(days: 5));
      final day = DateTime(visit.year, visit.month, visit.day);
      final fake = FakeApi()
        ..reply('GET', '/admin/threads', [
          threadJson(id: 'th-1', topic: 'move_out', bookingId: 'bk-1'),
        ])
        ..reply('GET', '/admin/threads/th-1/messages', const <Json>[])
        ..reply('POST', '/admin/threads/th-1/read', null)
        ..reply('GET', '/config', {
          'booking': {
            'consult_first': true,
            'visit_hour_start': 9,
            'visit_hour_end': 18,
          },
        })
        ..onGet(
          '/admin/bookings/bk-1',
          (_) => {
            ...bookingDetail(status: 0),
            'booking': bookingJson(
              id: 'bk-1',
              serviceCode: 'move_out',
              status: 0,
              visitDate: day,
              startHour: 8,
              estimate: 330000,
              answers: const {'building': 'apartment'},
            ),
          },
        )
        ..onPost(
          '/admin/bookings/bk-1/send-quote',
          (_) => chatMessageJson(id: 'm-q', kind: 'quote', body: const {}),
        );
      stockConsoleApi(fake);
      final env = await TestEnv.create(fake: fake, role: 'staff_admin');
      final state = await pumpConsoleScreen(tester, env, const InboxScreen());
      await state.loadConfig();
      await pumpUntilFound(tester, find.text(koT.service('move_out')));
      await tester.sendKeyEvent(LogicalKeyboardKey.keyJ);
      await settle(tester);

      expect(
        find.byType(SegmentedButton<String>),
        findsNothing,
        reason: 'no partner chats',
      );
      await tester.tap(find.text(koT.cSendQuote));
      await settle(tester);

      expect(find.text(koT.cPayRequestTitle), findsOneWidget);
      expect(find.text(koT.cQuoteDesk), findsNothing);
      expect(find.text(koT.cProQuotes), findsNothing);
      expect(find.text(koT.cNoProQuotes), findsNothing);
      expect(
        find.textContaining(koT.quoteWishedVisit),
        findsOneWidget,
        reason: 'the wish, before sending',
      );
      // The customer asked for 8, before the owner's first visit hour: the form starts at 9.
      expect(find.text(hourLabel(9, 'ko')), findsOneWidget);
      await tester.tap(find.byType(DropdownButton<int>));
      await settle(tester);
      expect(find.text(hourLabel(8, 'ko')), findsNothing);
      expect(find.text(hourLabel(19, 'ko')), findsNothing);
      await tester.tap(find.text(hourLabel(14, 'ko')).last);
      await settle(tester);

      final price = find.descendant(
        of: find.byType(Dialog),
        matching: find.byType(TextField),
      );
      await tester.enterText(price.first, '360000');
      await tester.tap(
        find.descendant(
          of: find.byType(Dialog),
          matching: find.widgetWithText(FilledButton, koT.cSendQuote),
        ),
      );
      await settle(tester);

      final sent = fake
          .lastCall('POST', '/admin/bookings/bk-1/send-quote')!
          .json;
      expect(sent['final_price'], 360000);
      expect(sent['start_hour'], 14);
      expect(
        sent['visit_date'],
        '${day.year.toString().padLeft(4, '0')}-${day.month.toString().padLeft(2, '0')}-${day.day.toString().padLeft(2, '0')}',
      );
      expect(sent.containsKey('quote_id'), isFalse);
      expect(find.text(koT.cPayRequestSent), findsOneWidget);
      expect(find.text(koT.cQuoteSent), findsNothing);
      await unmount(tester);
    },
  );

  testWidgets(
    'a stage chip asks the server for that stage; the calendar counts paid visits',
    (tester) async {
      setViewport(tester, wideSize);
      final today = DateTime.now();
      final fake = FakeApi()
        ..onGet('/admin/bookings', (call) {
          if (call.query.containsKey('to')) {
            // The calendar's month load asks the server for paid and done visits only.
            expect(call.query['stage'], 'visits');
            return [
              bookingJson(id: 'p1', status: 1, visitDate: today),
              bookingJson(id: 'p2', status: 3, visitDate: today),
            ];
          }
          return [bookingJson(id: 'bk-1', status: 0, visitDate: today)];
        });
      stockConsoleApi(fake);
      final env = await TestEnv.create(fake: fake, role: 'staff_admin');
      await pumpConsoleScreen(tester, env, const BookingsScreen());
      final semantics = tester.ensureSemantics();
      await pumpUntilFound(tester, find.text(koT.cCalTitle));

      final cell = find.bySemanticsLabel(
        '${today.year.toString().padLeft(4, '0')}-${today.month.toString().padLeft(2, '0')}-${today.day.toString().padLeft(2, '0')}, 2',
      );
      await pumpUntilFound(tester, cell);
      expect(cell, findsOneWidget, reason: 'paid and done both count');
      expect(
        find.text(koT.v1StConsult),
        findsWidgets,
        reason: 'list row stage',
      );

      await tester.tap(find.widgetWithText(ChoiceChip, koT.v1StRequested));
      await settle(tester);
      final list = fake
          .callsTo('GET', '/admin/bookings')
          .where((c) => !c.query.containsKey('to'))
          .last;
      expect(list.query['stage'], 'requested');
      expect(list.query.containsKey('status'), isFalse);

      final doneChip = find.widgetWithText(ChoiceChip, koT.v1StDone);
      await tester.ensureVisible(doneChip);
      await settle(tester);
      await tester.tap(doneChip);
      await settle(tester);
      final done = fake
          .callsTo('GET', '/admin/bookings')
          .where((c) => !c.query.containsKey('to'))
          .last;
      expect(done.query['status'], '3');
      expect(done.query.containsKey('stage'), isFalse);
      expect(
        done.query['from'],
        isNull,
        reason: 'finished visits are mostly past: no from=today limit',
      );
      semantics.dispose();
      await unmount(tester);
    },
  );

  testWidgets(
    'a paid visit is completed or cancelled from its detail, with no team step',
    (tester) async {
      setViewport(tester, wideSize);
      final fake = FakeApi()
        ..reply('GET', '/admin/bookings', [bookingJson(id: 'bk-1', status: 1)])
        ..reply('GET', '/config', {
          'booking': {'consult_first': true},
        })
        ..onGet(
          '/admin/bookings/bk-1',
          (_) => bookingDetail(status: 1, finalPrice: 45000),
        )
        ..onPost(
          '/admin/bookings/bk-1/status',
          (_) => bookingJson(id: 'bk-1', status: 3),
        );
      stockConsoleApi(fake);
      final env = await TestEnv.create(fake: fake, role: 'staff_admin');
      final state = await pumpConsoleScreen(
        tester,
        env,
        const BookingsScreen(),
      );
      await state.loadConfig();
      final row = find.text(
        '${hourLabel(9, 'ko')} · ${koT.serviceShort('studio')}',
      );
      await pumpUntilFound(tester, row);
      await tester.tap(row);
      await settle(tester);

      expect(
        find.text(koT.cAssign),
        findsNothing,
        reason: 'staff assign by hand, outside the console',
      );
      expect(find.widgetWithText(OutlinedButton, koT.cConfirm), findsNothing);
      await tester.tap(find.widgetWithText(FilledButton, koT.cMarkDone));
      await settle(tester);
      expect(find.text(koT.cMarkDoneAskV1), findsOneWidget);
      await tester.tap(
        find.descendant(
          of: find.byType(AlertDialog),
          matching: find.byType(FilledButton),
        ),
      );
      await settle(tester);
      expect(
        fake.lastCall('POST', '/admin/bookings/bk-1/status')!.json['status'],
        3,
      );
      await unmount(tester);
    },
  );
}
