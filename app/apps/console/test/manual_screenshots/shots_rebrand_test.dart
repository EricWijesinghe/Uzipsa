// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

// Manual book images for the 2nd edition: rebranding, the domain move, store build, server settings,
// business hours and the Toss payouts switch (chapters 13, 17, 28).
// Excluded from normal runs (tag `manual_screenshots`); see scripts/manual/shots.sh.
@Tags(['manual_screenshots'])
library;

import 'package:console/brand_assets.dart';
import 'package:console/host_job.dart';
import 'package:console/main.dart';
import 'package:console/screens/brand_preview.dart';
import 'package:console/screens/setup_business.dart';
import 'package:console/screens/setup_domain.dart';
import 'package:console/screens/setup_operator.dart';
import 'package:console/screens/setup_store_build.dart';
import 'package:console/state.dart';
import 'package:core/core.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:test_support/test_support.dart';

import 'manual_fixtures.dart';
import 'manual_support.dart';

// Sample addresses only; 203.0.113.0/24 and 198.51.100.0/24 are documentation ranges (the IP is masked).
const _old = 'old-example.co.kr';
const _new = 'example.co.kr';
const _ip = '203.0.113.10';
const _token = '0123456789abcdef0123456789abcdef';
const _color = Color(0xFF1E6FD9);

/// A short page for the brand dialogs, so the print is not mostly grey backdrop.
const _dialogView = ShotDevice('dialog', 1600, 1300, 2);

Json _named() => {
  ...sampleBusiness(),
  'name_en': 'Malkkeum Cleaning',
  'short_name': '우리집사',
  'tagline': '집안일, 말끔하게 해드려요',
  'tagline_en': 'Home cleaning, done right',
};

Json _checklist() => {
  'current': _new,
  'aliases': [
    {'host': _old, 'since': '2026-11-20T00:00:00Z'},
  ],
  'checklist': [
    {
      'id': 'toss_payments_webhook',
      'value': 'https://$_new/v1/webhooks/tosspayments',
      'done': true,
    },
    {
      'id': 'naver_callback',
      'value': 'https://$_new/auth/naver/callback',
      'done': false,
    },
    {'id': 'search_console', 'value': 'https://$_new', 'done': false},
    {
      'id': 'play_urls',
      'value': 'https://$_new/privacy.html\nhttps://$_new/delete-account.html',
      'done': false,
    },
    {
      'id': 'github_store_vars',
      'value': 'API_BASE=https://$_new\nAPP_LINK_DOMAIN=$_new,$_old',
      'done': false,
    },
  ],
};

/// The server side of a domain move (see test/domain_card_test.dart): DNS check, `domain-set` behind the
/// owner's password step-up, then the move ends ok and `/admin/domains` answers from the new address.
void _domainApi(FakeApi f, {bool match = true}) {
  var polls = 0, moved = false;
  f
    ..on(
      'GET',
      '/admin/domains',
      (_) => moved
          ? _checklist()
          : {'current': _old, 'aliases': <Json>[], 'checklist': <Json>[]},
    )
    ..on(
      'POST',
      '/admin/host/jobs',
      (c) =>
          (c.body as Json)['kind'] == 'domain-set' &&
              c.headers['x-step-up'] != 'step-1'
          ? const ApiReply(403, {
              'error': {'code': 'stepup_required'},
            })
          : ApiReply(202, {
              'id': (c.body as Json)['kind'] == 'domain-check' ? 'chk' : 'set',
              'progress_token': _token,
            }),
    )
    ..reply('POST', '/auth/staff/step-up', {
      'stepup_token': 'step-1',
      'valid_minutes': 5,
    })
    ..reply('GET', '/admin/host/jobs/chk', {'id': 'chk', 'state': 'ok'})
    ..reply('GET', '/admin/host/jobs/chk/output', {
      'text':
          '{"domain":"$_new","server_ip":"$_ip","a":["${match ? _ip : '198.51.100.7'}"],"aaaa":[],"match":$match,"aaaa_ok":true}',
    })
    ..on('GET', '/admin/host/jobs/set', (_) {
      if (++polls == 1) return {'id': 'set', 'state': 'running'};
      moved = true;
      return {'id': 'set', 'state': 'ok', 'step': '완료'};
    })
    ..reply('PUT', '/admin/domains/checklist/naver_callback', null);
}

Widget _domainCard(TestEnv env) =>
    cardHost(env, DomainCard(business: sampleBusiness()));

Future<void> _password(WidgetTester tester, T t) async {
  await tester.enterText(find.byType(TextField).last, 'sample-password-1');
  await tester.tap(find.text(t.cStepUpConfirm));
  await shotSettle(tester);
}

Future<void> _checkDns(WidgetTester tester, T t) async {
  await tapText(tester, t.cRbDomainChange);
  await tester.enterText(find.byType(TextField), _new);
  await tapText(tester, t.cRbDomainCheck);
  await shotSettle(tester);
}

/// DNS checked and the move applied: the password prompt is open.
Future<void> _toStepUp(WidgetTester tester, T t) async {
  await _checkDns(tester, t);
  await tapText(tester, t.cRbDomainApply);
  await shotSettle(tester);
}

ManualShot _domainShot(
  String id,
  Future<void> Function(WidgetTester tester, T t) act, {
  bool match = true,
  Json? data,
}) => ManualShot(
  id,
  device: cardView,
  build: _domainCard,
  api: data != null
      ? (f) => f.reply('GET', '/admin/domains', data)
      : (f) => _domainApi(f, match: match),
  act: act,
);

/// Lets the engine finish image work a tap started (letter mark), then shows it.
Future<void> _realWait(WidgetTester tester) async {
  for (var i = 0; i < 6; i++) {
    await tester.runAsync(
      () => Future<void>.delayed(const Duration(milliseconds: 300)),
    );
    await tester.pump();
  }
  await shotSettle(tester);
}

Widget _business(TestEnv env, Json initial) =>
    cardHost(env, BusinessCard(initial: initial, onSaved: () {}));

BuildContext _ctx(WidgetTester tester) =>
    tester.element(find.byType(BusinessCard));

final _shots = <ManualShot>[
  // 13 Partner payouts: the owner switch at the bottom of Setup
  ManualShot(
    'console-setup-payout-switch',
    device: cardView,
    build: (env) => cardHost(env, const TossPayoutSwitchCard(on: false)),
  ),
  // 28 Rebranding
  ManualShot(
    'console-setup-business-names',
    device: cardView,
    build: (env) => _business(env, _named()),
    act: (tester, t) async {
      await tester.tap(find.byType(ExpansionTile).first);
      await shotSettle(tester);
      await tester.tap(find.text(t.cRbLetterMark));
      await _realWait(tester);
    },
  ),
  ManualShot(
    'console-setup-business-letter-logo',
    device: cardView,
    build: (env) => _business(env, _named()),
    act: (tester, t) async {
      await tester.tap(find.byType(ExpansionTile).first);
      await shotSettle(tester);
    },
  ),
  ManualShot(
    'console-brand-preview',
    device: _dialogView,
    build: (env) => _business(env, _named()),
    act: (tester, t) async {
      final files = await tester.runAsync(
        () async => deriveBrandAssets(
          logo: await decodeLogo(await letterMark('우리집사 청소', _color)),
          color: _color,
          name: '우리집사 청소',
          tagline: '집안일, 말끔하게 해드려요',
        ),
      );
      confirmBrandPreview(_ctx(tester), files!).ignore();
      await shotSettle(tester);
    },
  ),
  ManualShot(
    'console-brand-applied',
    device: _dialogView,
    build: (env) => _business(env, _named()),
    act: (tester, t) async {
      showBrandApplied(_ctx(tester)).ignore();
      await shotSettle(tester);
    },
  ),
  ManualShot(
    'console-setup-store-build',
    device: cardView,
    build: (env) => cardHost(
      env,
      StoreBuildCard(
        data: const {
          'changed': ['name', 'icon'],
          'acked_at': null,
          'build_url': 'https://github.com/<owner>/<repo>/actions',
        },
        onAcked: () {},
      ),
    ),
  ),
  _domainShot('console-setup-domain-dns-ok', _checkDns),
  _domainShot('console-setup-domain-dns-bad', _checkDns, match: false),
  _domainShot('console-domain-stepup', _toStepUp),
  _domainShot('console-setup-domain-done', (tester, t) async {
    await _toStepUp(tester, t);
    await _password(tester, t);
    await shotSettle(tester, duration: const Duration(seconds: 8));
  }),
  _domainShot(
    'console-setup-domain-checklist',
    (tester, t) =>
        scrollTo(tester, find.text(t.cRbChecklistTitle), alignment: 0.02),
    data: _checklist(),
  ),
  _domainShot('console-domain-retire-dialog', (tester, t) async {
    await tapText(tester, t.cRbDomainRetire);
    await tester.tap(find.byType(CheckboxListTile));
    await shotSettle(tester);
  }, data: _checklist()),
  ManualShot(
    'console-server-moved-banner',
    api: (f) => f.reply('GET', '/config', {'api_base': 'https://$_new'}),
    build: (env) => ConsoleApp(
      session: env.session,
      state: ConsoleState(env.api, FakeRealtime(env.api), env.session),
      locale: env.locale,
      theme: env.theme,
      onChangeServer: () {},
    ),
  ),
];

void main() {
  setUp(() => hostJobPoll = const Duration(milliseconds: 100));
  runManualShots('rebrand', _shots, addBase);
}
