// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

import 'package:core/auth_pay.dart';
import 'package:core/core.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  final toss = BillingSetup.fromJson({
    'enabled': true,
    'gateway': 'tosspayments',
    'channels': {'card': 'test_ck_billing'},
    'issue_id': '0b8e6c1e-3f7a-4d2b-9c1d-2a6f0e9b7c45',
    'customer_id': 'user-1',
  });

  test('setup reads the gateway; only Toss saves cards in this app', () {
    expect(toss.isToss, isTrue);
    expect(BillingSetup.fromJson({'enabled': true}).isToss, isFalse);
    final portone = BillingSetup.fromJson({
      'enabled': true,
      'gateway': 'portone',
      'store_id': 'store-1',
      'channels': {'card': 'ch-card', 'identity': null},
    });
    expect(portone.isToss, isFalse);
    expect(
      portone.supports('card'),
      isFalse,
      reason: 'an older server PortOne setup opens no page',
    );
    expect(BillingSetup.fromJson({'enabled': false}).enabled, isFalse);
  });

  test(
    'Toss cards register on toss-billing.html; the issue id is the customerKey',
    () {
      final u = billingPageUri('https://x', toss, 'card');
      expect(u.path, '/pay/toss-billing.html');
      expect(u.queryParameters, {
        'channel': 'test_ck_billing',
        'issue': '0b8e6c1e-3f7a-4d2b-9c1d-2a6f0e9b7c45',
        'method': 'card',
        'app': payAppScheme,
      });
    },
  );

  test('the redirect gives the Toss authKey only', () {
    expect(
      billingKeyFromRedirect(
        Uri.parse('https://x/pay/billing-done.html?customerKey=c&authKey=ak_1'),
      ),
      'ak_1',
    );
    expect(
      billingKeyFromRedirect(
        Uri.parse('https://x/pay/billing-done.html?billingKey=bk_1'),
      ),
      isNull,
      reason: 'a PortOne billingKey is not accepted',
    );
    expect(
      billingKeyFromRedirect(
        Uri.parse('https://x/pay/billing-done.html?authKey=&code=USER_CANCEL'),
      ),
      isNull,
    );
  });
}
