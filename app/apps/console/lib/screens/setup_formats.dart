// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

/// Client-side format checks for payment keys. They mirror the server (`integrations::apply`), which stays
/// authoritative. An empty value returns null: the server reports missing fields.
///
/// Returns the server's error code for the first rule the value breaks, so [setupMessage] can word it.
String? formatError(String card, String field, String value) {
  final v = value.trim();
  if (v.isEmpty) return null;
  final ok = switch ((card, field)) {
    ('payout', 'secret_key') => _tossSecret.hasMatch(v),
    ('payout', 'security_key') => _hex64.hasMatch(v),
    ('tosspayments', 'client_key' || 'billing_client_key') =>
      _tossClient.hasMatch(v),
    ('tosspayments', 'secret_key' || 'billing_secret_key') =>
      _tossSecret.hasMatch(v),
    ('tosspayments', 'security_key') => _hex64.hasMatch(v),
    _ => true,
  };
  if (ok) return null;
  return switch (field) {
    'client_key' || 'billing_client_key' => 'invalid_client_key',
    'secret_key' || 'billing_secret_key' => 'invalid_secret_key',
    _ => 'invalid_security_key',
  };
}

final _tossSecret = RegExp(r'^(test|live)_sk_\S+$');
// API 개별 연동 client keys only: widget keys (`test_gck_`) do not open the payment window.
final _tossClient = RegExp(r'^(test|live)_ck_\S+$');
final _hex64 = RegExp(r'^[0-9a-fA-F]{64}$');
