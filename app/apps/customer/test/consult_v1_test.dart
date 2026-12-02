// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

// Uzipsa Version 1 (consult-first): the payment card in chat, coupon choice and full payment, closed requests,
// the four booking stages and the consultation request at the end of the booking flow.

import 'dart:async';

import 'package:core/core.dart';
import 'package:customer/screens/booking_flow.dart';
import 'package:customer/screens/bookings.dart';
import 'package:customer/screens/chat.dart';
import 'package:customer/screens/quote_review.dart';
import 'package:customer/state.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:test_support/test_support.dart';
import 'package:ui/ui.dart';

import 'support/customer_host.dart';
import 'support/customer_routes.dart';

/// A full-payment card for bk-9: 45,000 for 2026-12-03 at 10, payable until the given UTC instant.
Json _fullCard({String id = 'q1', String payDueAt = '2026-12-01T05:30:00Z'}) =>
    chatMessageJson(
      id: id,
      sender: 'staff',
      kind: 'quote',
      body: {
        'booking_id': 'bk-9',
        'final_price': 45000,
        'deposit': 45000,
        'balance': 0,
        'note': null,
        'service_code': 'studio',
        'visit_date': '2026-12-03',
        'start_hour': 10,
        'pay_due_at': payDueAt,
        'full': true,
      },
    );

FakeApi _api(List<Json> history, {List<Json> coupons = const []}) {
  final fake = FakeApi()
    ..reply('GET', '/chat/threads/th-1/messages', history)
    ..reply('POST', '/chat/threads/th-1/read', null);
  stockCustomerApi(fake, coupons: coupons);
  return fake;
}

Future<AppState> _openRoom(WidgetTester tester, FakeApi fake) async {
  final env = await TestEnv.create(fake: fake);
  final app = await pumpCustomerScreen(
    tester,
    env,
    const ChatRoomScreen(threadId: 'th-1', topic: 'studio', bookingId: 'bk-9'),
  );
  unawaited(app.loadMethods());
  await pumpUntilFound(tester, find.text(koT.quoteConfirmedTitle));
  return app;
}

void main() {
  testWidgets(
    'the payment card shows the visit slot, the deadline and a full-payment button',
    (tester) async {
      setViewport(tester, phoneSize);
      await _openRoom(tester, _api([_fullCard()]));

      expect(find.text(formatWon(45000, 'ko')), findsOneWidget);
      expect(
        find.text(
          '${koT.quoteVisit} · ${dateLabel(DateTime(2026, 12, 3), 'ko')} ${hourLabel(10, 'ko')}',
        ),
        findsOneWidget,
        reason: 'the slot staff set',
      );
      final due = DateTime.parse('2026-12-01T05:30:00Z').toLocal();
      expect(
        find.text(
          '${koT.quotePayFullLine} ${koT.quotePayBy('${dateLabel(due, 'ko')} ${timeLabel(due, 'ko')}')}',
        ),
        findsOneWidget,
        reason: 'the real deadline, not a fixed 48 hours',
      );
      expect(find.text(koT.quotePayFull), findsOneWidget);
      expect(find.textContaining('예약금'), findsNothing);
      expect(
        find.textContaining('10%'),
        findsNothing,
        reason: 'full payment, no deposit rate',
      );
      await unmount(tester);
    },
  );

  testWidgets(
    'paying picks a coupon first, confirms the amount, and charges the price less the coupon',
    (tester) async {
      setViewport(tester, phoneSize);
      final fake = _api(
        [_fullCard()],
        coupons: [
          couponJson(id: 'cp-1', name: '첫 청소 5천원', amount: 5000),
          couponJson(
            id: 'cp-2',
            name: '이사 전용',
            amount: 9000,
            serviceCode: 'move_in',
          ),
        ],
      );
      fake
        ..onPost(
          '/bookings/bk-9/coupon',
          (_) => bookingJson(
            id: 'bk-9',
            finalPrice: 45000,
            deposit: 40000,
            discount: 5000,
          ),
        )
        ..onPost(
          '/bookings/bk-9/deposit',
          (_) => bookingJson(id: 'bk-9', status: 1),
        );
      await _openRoom(tester, fake);

      await tester.tap(find.text(koT.quotePayFull));
      await settle(tester);
      expect(find.text('첫 청소 5천원'), findsOneWidget);
      expect(find.text('이사 전용'), findsNothing, reason: 'another service');
      expect(find.text(koT.couponNone), findsOneWidget);
      await tester.tap(find.text('첫 청소 5천원'));
      await settle(tester);

      expect(fake.lastCall('POST', '/bookings/bk-9/coupon')!.json, {
        'coupon_id': 'cp-1',
      });
      expect(find.text(koT.payConfirmTitle), findsOneWidget);
      expect(find.text('−${formatWon(5000, 'ko')}'), findsOneWidget);
      expect(find.text(formatWon(40000, 'ko')), findsOneWidget);
      await tester.tap(
        find.descendant(
          of: find.byType(AlertDialog),
          matching: find.text(koT.quotePayFull),
        ),
      );
      await settle(tester);
      await tester.tap(find.text('신한 1234'));
      await settle(tester);

      final calls = fake.callsTo('POST', '/bookings/bk-9/deposit');
      expect(calls, hasLength(1));
      expect(calls.single.json, {
        'payment_method_id': 'pm-1',
        'expected_deposit': 40000,
        'expected_final_price': 45000,
        'expected_quote_message_id': 'q1',
      }, reason: 'the amount after the coupon is what is charged');
      expect(find.text(koT.quotePaid), findsOneWidget);
      await unmount(tester);
    },
  );

  testWidgets('backing out of the amount check charges nothing', (
    tester,
  ) async {
    setViewport(tester, phoneSize);
    final fake = _api([_fullCard()])
      ..onPost(
        '/bookings/bk-9/coupon',
        (_) => bookingJson(id: 'bk-9', finalPrice: 45000, deposit: 45000),
      );
    await _openRoom(tester, fake);

    await tester.tap(find.text(koT.quotePayFull));
    await settle(tester);
    expect(fake.lastCall('POST', '/bookings/bk-9/coupon')!.json, {
      'coupon_id': null,
    }, reason: 'no coupons: straight to the amount');
    await tester.tap(find.text(koT.cancel));
    await settle(tester);

    expect(fake.callsTo('POST', '/bookings/bk-9/deposit'), isEmpty);
    expect(find.text('신한 1234'), findsNothing, reason: 'no method sheet');
    await unmount(tester);
  });

  testWidgets(
    'a coupon covering the whole price confirms without a payment method',
    (tester) async {
      setViewport(tester, phoneSize);
      final fake = _api(
        [_fullCard()],
        coupons: [couponJson(id: 'cp-9', name: '전액 쿠폰', amount: 50000)],
      );
      fake
        ..onPost(
          '/bookings/bk-9/coupon',
          (_) => bookingJson(
            id: 'bk-9',
            finalPrice: 45000,
            deposit: 0,
            discount: 45000,
          ),
        )
        ..onPost(
          '/bookings/bk-9/deposit',
          (_) => bookingJson(id: 'bk-9', status: 1),
        );
      await _openRoom(tester, fake);

      await tester.tap(find.text(koT.quotePayFull));
      await settle(tester);
      await tester.tap(find.text('전액 쿠폰'));
      await settle(tester);
      await tester.tap(
        find.descendant(
          of: find.byType(AlertDialog),
          matching: find.text(koT.quotePayFull),
        ),
      );
      await settle(tester);

      final calls = fake.callsTo('POST', '/bookings/bk-9/deposit');
      expect(calls, hasLength(1));
      expect(calls.single.json, {
        'expected_deposit': 0,
        'expected_final_price': 45000,
        'expected_quote_message_id': 'q1',
      });
      expect(find.text('신한 1234'), findsNothing);
      await unmount(tester);
    },
  );

  testWidgets('an expired request leaves its card readable but not payable', (
    tester,
  ) async {
    setViewport(tester, phoneSize);
    final fake = _api([
      _fullCard(),
      chatMessageJson(
        id: 's1',
        sender: 'system',
        kind: 'system',
        body: {
          'code': 'pay_request_expired',
          'params': {'hours': 48},
        },
      ),
    ]);
    await _openRoom(tester, fake);

    expect(find.text(koT.quoteClosed), findsOneWidget);
    expect(find.text(koT.sys_pay_request_expired), findsOneWidget);
    await tester.tap(find.text(koT.quoteClosed));
    await settle(tester);
    expect(fake.callsTo('POST', '/bookings/bk-9/coupon'), isEmpty);
    await unmount(tester);
  });

  testWidgets(
    'booking rows read 상담 중 with 희망 before a price, then 결제 요청 and 결제 완료',
    (tester) async {
      setViewport(tester, phoneSize);
      final day = DateTime(2026, 12, 3);
      final env = await TestEnv.create(fake: FakeApi());
      await pumpCustomerScreen(
        tester,
        env,
        Scaffold(
          body: ListView(
            children: [
              BookingCard(
                booking: Booking.fromJson(bookingJson(id: 'a', visitDate: day)),
              ),
              BookingCard(
                booking: Booking.fromJson(
                  bookingJson(
                    id: 'b',
                    visitDate: day,
                    finalPrice: 45000,
                    deposit: 45000,
                  ),
                ),
              ),
              BookingCard(
                booking: Booking.fromJson(
                  bookingJson(id: 'c', status: 1, visitDate: day),
                ),
              ),
              BookingCard(
                booking: Booking.fromJson(
                  bookingJson(id: 'd', status: 2, visitDate: day),
                ),
              ),
            ],
          ),
        ),
        config: CustomerTestHost.consultFlow,
      );
      await settle(tester);

      expect(find.text(koT.v1StConsult), findsOneWidget);
      expect(find.text(koT.v1StRequested), findsOneWidget);
      expect(
        find.text(koT.v1StPaid),
        findsNWidgets(2),
        reason: 'a team on it is still paid',
      );
      expect(find.text(koT.bkStepMatched), findsNothing);
      expect(
        find.text(koT.bkWished),
        findsOneWidget,
        reason: 'only the unpriced request',
      );
      await unmount(tester);
    },
  );

  testWidgets(
    'the booking flow ends in a consultation request, not a checkout',
    (tester) async {
      setViewport(tester, phoneSize);
      final fake = FakeApi();
      stockCustomerApi(fake);
      fake.onPost(
        '/bookings',
        (_) => bookingJson(id: 'bk-new', visitDate: DateTime(2026, 12, 3)),
      );
      final env = await TestEnv.create(fake: fake);
      final draft = BookingDraft(Service.fromJson(serviceJson('studio')))
        ..address = Address.fromJson(addressJson())
        ..date = DateTime(2026, 12, 3)
        ..hour = 9
        ..methodId = 'pm-1'
        ..couponId = 'cp-1';
      final app = await pumpCustomerScreen(
        tester,
        env,
        Builder(
          builder: (context) => Scaffold(
            body: TextButton(
              onPressed: () => bookOrRequest(context, draft),
              child: const Text('go'),
            ),
          ),
        ),
        config: CustomerTestHost.consultFlow,
      );
      await app.loadAll();
      await settle(tester);

      await tester.tap(find.text('go'));
      await settle(tester);
      expect(find.text(koT.consultAskTitle), findsOneWidget);
      expect(find.text(koT.consultAskBody), findsOneWidget);
      await tester.tap(find.text(koT.consultAskButton));
      await settle(tester);

      final sent = fake.lastCall('POST', '/bookings')!.json;
      expect(
        sent.containsKey('payment_method_id'),
        isFalse,
        reason: 'nothing is charged',
      );
      expect(
        sent['coupon_id'],
        isNull,
        reason: 'the coupon is picked at payment',
      );
      expect(sent['service_code'], 'studio');
      expect(sent['visit_date'], '2026-12-03');
      expect(
        find.text(koT.doneQuoteTitle),
        findsOneWidget,
        reason: 'request received',
      );
      await unmount(tester);
    },
  );

  testWidgets(
    'the request review states one full payment and never a balance (잔금)',
    (tester) async {
      setViewport(tester, const Size(390, 4000));
      final env = await TestEnv.create(fake: FakeApi());
      final draft = BookingDraft(Service.fromJson(serviceJson('move_out')))
        ..address = Address.fromJson(addressJson())
        ..date = DateTime(2026, 12, 3)
        ..hour = 9;
      await pumpCustomerScreen(
        tester,
        env,
        Scaffold(
          body: QuoteReviewPage(
            chip: '6/6',
            draft: draft,
            estimate: Future.value(<String, dynamic>{
              'total': 300000,
              'deposit': 30000,
              'deposit_bps': 1000,
            }),
            onEdit: (_) {},
          ),
        ),
        config: CustomerTestHost.consultFlow,
      );
      await settle(tester);

      // NoteBox draws each item after a '·  ' bullet.
      expect(find.text('·  ${koT.dfNote2Full}'), findsOneWidget);
      expect(find.text('·  ${koT.dfNote2}'), findsNothing);
      expect(
        find.textContaining('잔금'),
        findsNothing,
        reason: 'the balance rule is gone with full payment',
      );
      await unmount(tester);
    },
  );

  testWidgets('a request in consultation is drawn in the 상담 중 hue', (
    tester,
  ) async {
    final env = await TestEnv.create(
      fake: FakeApi(),
      themeMode: ThemeMode.light,
    );
    await pumpCustomerScreen(
      tester,
      env,
      const Scaffold(body: BookingStatusChip(status: 0)),
      config: CustomerTestHost.consultFlow,
    );
    await tester.pump();
    final box = tester.widget<Container>(
      find.descendant(
        of: find.byType(BookingStatusChip),
        matching: find.byType(Container),
      ),
    );
    expect(
      (box.decoration! as BoxDecoration).color,
      StatusHues.consultation.tint,
    );
    final label = tester.widget<Text>(find.text(koT.v1StConsult));
    expect(label.style!.color, StatusHues.consultation.tone);
    await unmount(tester);
  });

  testWidgets(
    'pay-now is the default: the last step opens checkout with the final price, no consultation',
    (tester) async {
      setViewport(tester, phoneSize);
      final fake = FakeApi();
      stockCustomerApi(fake);
      final env = await TestEnv.create(fake: fake);
      final draft = BookingDraft(Service.fromJson(serviceJson('studio')))
        ..address = Address.fromJson(addressJson())
        ..date = DateTime(2026, 12, 3)
        ..hour = 9;
      final app = AppState(env.api, FakeRealtime(env.api));
      await tester.pumpWidget(
        CustomerTestHost(
          env: env,
          app: app,
          // No booking.consult_first from the server: the Uzipsa default pays at booking.
          config: RemoteConfig.fromJson(const {}),
          home: Builder(
            builder: (context) => Scaffold(
              body: TextButton(
                onPressed: () => bookOrRequest(context, draft),
                child: const Text('go'),
              ),
            ),
          ),
        ),
      );
      await app.loadAll();
      await settle(tester);

      await tester.tap(find.text('go'));
      await settle(tester);
      expect(find.text(koT.consultAskTitle), findsNothing);
      expect(find.text(koT.consultAskBody), findsNothing);
      expect(find.byType(CheckoutScreen), findsOneWidget);
      expect(find.text(koT.payNoExtraCharge), findsOneWidget);
      expect(fake.callsTo('POST', '/bookings'), isEmpty);
      await unmount(tester);
    },
  );
}
