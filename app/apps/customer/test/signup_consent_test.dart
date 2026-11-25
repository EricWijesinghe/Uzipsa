// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

import 'package:customer/screens/signup_consent.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  test('nothing is agreed until every required consent is ticked', () {
    final granted = emptySignupConsents();
    expect(signupRequiredAgreed(granted), isFalse);

    granted['terms'] = true;
    expect(
      signupRequiredAgreed(granted),
      isFalse,
      reason: 'privacy is still missing',
    );

    granted['privacy'] = true;
    expect(signupRequiredAgreed(granted), isTrue);
  });

  test(
    'overseas transfer and marketing are optional and do not gate the code',
    () {
      final granted = emptySignupConsents()
        ..['terms'] = true
        ..['privacy'] = true;
      expect(granted['overseas_transfer'], isFalse);
      expect(granted['marketing'], isFalse);
      expect(signupRequiredAgreed(granted), isTrue);
      expect(signupRequiredKinds, isNot(contains('overseas_transfer')));
    },
  );

  test(
    'payload names every kind with its answer and the policy version shown',
    () {
      final granted = emptySignupConsents()..['terms'] = true;
      final payload = signupConsentPayload(granted);

      expect(payload.map((c) => c['kind']), [
        'terms',
        'privacy',
        'overseas_transfer',
        'marketing',
      ]);
      expect(payload.first, {
        'kind': 'terms',
        'granted': true,
        'version': signupConsentVersion,
      });
      expect(payload.skip(1).every((c) => c['granted'] == false), isTrue);
      expect(
        payload.every((c) => c['version'] == signupConsentVersion),
        isTrue,
      );
    },
  );
}
