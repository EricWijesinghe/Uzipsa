// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

import 'package:flutter/foundation.dart' show kIsWeb;
import 'package:flutter/material.dart';

import 'api.dart';
import 'checkout.dart' show appGateways;
import 'desktop.dart';
import 'pay_webview.dart';

/// Server's answer for saving a card on Toss Payments 자동결제: the billing client key under `card` and the
/// customerKey (`issue_id`). Disabled while Toss cannot save cards.
class BillingSetup {
  const BillingSetup({
    required this.enabled,
    this.gateway = 'tosspayments',
    this.channels = const {},
    this.issueId = '',
  });
  final bool enabled;

  /// The gateway that saves the card. Only `tosspayments` has a registration page in this app.
  final String gateway;
  final Map<String, String> channels;

  /// The Toss customerKey the card is registered under (single use, unguessable).
  final String issueId;

  static const off = BillingSetup(enabled: false);

  bool get isToss => gateway == 'tosspayments';

  factory BillingSetup.fromJson(Map<String, dynamic> j) {
    if (j['enabled'] != true) return off;
    return BillingSetup(
      enabled: true,
      gateway: j['gateway'] as String? ?? '',
      channels: {
        for (final e in (j['channels'] as Map? ?? {}).entries)
          if (e.value is String) e.key as String: e.value as String,
      },
      issueId: j['issue_id'] as String? ?? '',
    );
  }

  /// Whether [provider] can be saved for one-tap payment right now.
  /// Card registration runs in a WebView, which the web and Windows builds lack, so saved cards are phone-only.
  bool supports(String provider) =>
      !kIsWeb &&
      !isWindowsApp() &&
      enabled &&
      isToss &&
      channels.containsKey(provider);
}

/// A failed read means the option stays hidden.
Future<BillingSetup> fetchBillingSetup(ApiClient api) async {
  try {
    return BillingSetup.fromJson(
      await api.get('/me/payment-methods/setup', query: appGateways)
          as Map<String, dynamic>,
    );
  } on Object {
    return BillingSetup.off;
  }
}

/// The hosted Toss card registration page: website/pay/toss-billing.html, where the issue id is the customerKey.
Uri billingPageUri(String apiBase, BillingSetup setup, String provider) =>
    Uri.parse('$apiBase/pay/toss-billing.html').replace(
      queryParameters: {
        'channel': setup.channels[provider] ?? '',
        'issue': setup.issueId,
        'method': provider,
        'app': payAppScheme,
      },
    );

/// Opens Toss card registration (hosted page in a WebView) and returns what the server needs to save the card:
/// the Toss authKey.
/// Null when the customer backs out or registration fails; the server verifies the key on save.
Future<String?> issueBillingKey({
  required BuildContext context,
  required String apiBase,
  required BillingSetup setup,
  required String provider,
  required String pageTitle,
}) {
  final uri = billingPageUri(apiBase, setup, provider);
  return Navigator.of(context).push<String?>(
    MaterialPageRoute(
      fullscreenDialog: true,
      builder: (_) => HostedPage<String?>(
        uri: uri,
        donePath: billingDonePath,
        title: pageTitle,
        onDone: billingKeyFromRedirect,
      ),
    ),
  );
}

/// Path the hosted billing page redirects to; the WebView intercepts it.
const billingDonePath = '/pay/billing-done.html';

/// Reads Toss's `authKey` from the redirect. Missing or empty (cancel, error) reads as null.
String? billingKeyFromRedirect(Uri uri) {
  final key = uri.queryParameters['authKey'];
  return key == null || key.isEmpty ? null : key;
}
