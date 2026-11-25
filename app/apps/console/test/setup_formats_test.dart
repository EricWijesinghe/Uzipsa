// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

import 'package:console/screens/setup_formats.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  final cases = <(String, String, String, String?)>[
    ('payout', 'secret_key', 'test_sk_fakefakefakefake', null),
    ('payout', 'secret_key', 'live_sk_fakefakefakefake', null),
    ('payout', 'secret_key', 'sk_fakefakefakefake', 'invalid_secret_key'),
    ('payout', 'security_key', '0123456789abcdef' * 4, null),
    ('payout', 'security_key', '0123456789abcdef', 'invalid_security_key'),
    ('payout', 'security_key', 'g' * 64, 'invalid_security_key'),
    ('payout', 'mode', 'toss', null),
    ('tosspayments', 'client_key', '', null),
    ('portone', 'store_id', 'shop-1', null),
    ('tosspayments', 'client_key', 'test_ck_fakefakefakefake', null),
    ('tosspayments', 'client_key', 'live_ck_fakefakefakefake', null),
    (
      'tosspayments',
      'client_key',
      'test_gck_fakefakefake',
      'invalid_client_key',
    ),
    (
      'tosspayments',
      'client_key',
      'test_sk_fakefakefake',
      'invalid_client_key',
    ),
    ('tosspayments', 'billing_client_key', 'ck_fake', 'invalid_client_key'),
    ('tosspayments', 'billing_client_key', 'test_ck_fake', null),
    ('tosspayments', 'secret_key', 'test_sk_fakefakefakefake', null),
    ('tosspayments', 'secret_key', 'test_gsk_fakefake', 'invalid_secret_key'),
    ('tosspayments', 'billing_secret_key', 'live_sk_fake', null),
    (
      'tosspayments',
      'billing_secret_key',
      'test_ck_fake',
      'invalid_secret_key',
    ),
    ('tosspayments', 'security_key', 'abcdef0123456789' * 4, null),
    ('tosspayments', 'security_key', 'not-hex', 'invalid_security_key'),
    ('tosspayments', 'active', 'true', null),
    ('payout', 'mode', 'manual', null),
  ];

  for (final (card, field, value, expected) in cases) {
    test('$card.$field "$value" -> ${expected ?? 'ok'}', () {
      expect(formatError(card, field, value), expected);
    });
  }
}
