// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

import 'package:console/host_job.dart';
import 'package:console/screens/setup_domain.dart';
import 'package:core/core.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:test_support/test_support.dart';

import 'support/console_host.dart';

const _dnsOk =
    '{"domain":"new.example","server_ip":"1.2.3.4","a":["1.2.3.4"],"aaaa":[],"match":true,"aaaa_ok":true}';

const _token = '0123456789abcdef0123456789abcdef';
const _stepUp = 'step-1';

/// A server that runs the DNS check, then `domain-set` behind the owner's password step-up; the move runs for
/// one poll and ends in [end].
FakeApi _server({
  required Json end,
  List<Json> checklist = const [],
  List<Json> aliases = const [],
  String dns = _dnsOk,
}) {
  var polls = 0;
  return FakeApi()
    ..reply('GET', '/admin/domains', {
      'current': 'old.example',
      'aliases': aliases,
      'checklist': checklist,
    })
    ..on('POST', '/admin/host/jobs', (c) {
      final kind = (c.body as Json)['kind'];
      if (kind == 'domain-set' && c.headers['x-step-up'] != _stepUp) {
        return const ApiReply(403, {
          'error': {'code': 'stepup_required'},
        });
      }
      return ApiReply(202, {
        'id': kind == 'domain-check' ? 'chk' : 'set',
        'progress_token': _token,
      });
    })
    ..reply('POST', '/auth/staff/step-up', {
      'stepup_token': _stepUp,
      'valid_minutes': 5,
    })
    ..reply('GET', '/admin/host/jobs/chk', {'id': 'chk', 'state': 'ok'})
    ..reply('GET', '/admin/host/jobs/chk/output', {'text': dns})
    ..on(
      'GET',
      '/admin/host/jobs/set',
      (_) => ++polls == 1
          ? {'id': 'set', 'state': 'running', 'progress_token': _token}
          : end,
    );
}

Future<FakeApi> _pump(WidgetTester tester, FakeApi fake) async {
  setViewport(tester, tallPhoneSize);
  final env = await TestEnv.create(fake: fake, role: 'staff_admin');
  await pumpConsoleScreen(
    tester,
    env,
    const SingleChildScrollView(child: DomainCard(business: {})),
  );
  await settle(tester);
  return fake;
}

/// Domain typed, DNS checked, the move applied and the password entered for the step-up.
Future<void> _move(WidgetTester tester) async {
  await tester.tap(find.text(koT.cRbDomainChange));
  await settle(tester);
  await tester.enterText(find.byType(TextField), 'New.Example');
  await tester.tap(find.text(koT.cRbDomainCheck));
  await settle(tester);
  expect(find.text(koT.cRbDomainDnsOk('1.2.3.4')), findsOneWidget);
  await tester.ensureVisible(find.text(koT.cRbDomainApply));
  await tester.tap(find.text(koT.cRbDomainApply));
  await settle(tester);
  expect(find.text(koT.cStepUpTitle), findsOneWidget);
  await tester.enterText(find.byType(TextField).last, 'owner-password-123');
  await tester.tap(find.text(koT.cStepUpConfirm));
  await settle(tester);
}

void main() {
  setUp(() => hostJobPoll = const Duration(milliseconds: 100));

  testWidgets(
    'check, then the password step-up: the move is queued once and ends on the new address',
    (tester) async {
      final fake = await _pump(
        tester,
        _server(end: {'id': 'set', 'state': 'ok', 'step': '완료'}),
      );
      await _move(tester);

      final check = fake.callsTo('POST', '/admin/host/jobs').first;
      expect(check.body, {'kind': 'domain-check', 'arg': 'new.example'});
      expect(
        check.headers['x-step-up'],
        isNull,
        reason: 'a DNS check needs no step-up',
      );
      final set = fake.callsTo('POST', '/admin/host/jobs').last;
      expect(set.body, {'kind': 'domain-set', 'arg': 'new.example'});
      expect(set.headers['x-step-up'], _stepUp);
      expect(fake.callsTo('POST', '/auth/staff/step-up'), hasLength(1));
      expect(find.text(koT.cRbDomainDone('new.example')), findsOneWidget);
      expect(find.text(koT.cRbDomainOpenNew), findsOneWidget);
      await unmount(tester);
    },
  );

  testWidgets('a failed move says it was rolled back, with the reason', (
    tester,
  ) async {
    await _pump(
      tester,
      _server(
        end: {'id': 'set', 'state': 'rolled_back', 'step': '새 주소가 응답하지 않아요'},
      ),
    );
    await _move(tester);
    expect(
      find.text(koT.cRbDomainRolledBack('새 주소가 응답하지 않아요')),
      findsOneWidget,
    );
    await unmount(tester);
  });

  testWidgets('a refusal shows the agent reason; none means an old agent', (
    tester,
  ) async {
    await _pump(
      tester,
      _server(end: {'id': 'set', 'state': 'rejected', 'step': '도메인 모양이 달라요'}),
    );
    await _move(tester);
    expect(find.text(koT.cRbDomainRejected('도메인 모양이 달라요')), findsOneWidget);
    await unmount(tester);

    await _pump(tester, _server(end: {'id': 'set', 'state': 'rejected'}));
    await _move(tester);
    expect(find.text(koT.cRbDomainOldAgent), findsOneWidget);
    await unmount(tester);
  });

  testWidgets('a DNS answer that points elsewhere offers no move', (
    tester,
  ) async {
    final fake = _server(
      end: const {},
      dns:
          '{"domain":"new.example","server_ip":"1.2.3.4","a":["9.9.9.9"],"aaaa":[],"match":false,"aaaa_ok":true}',
    );
    await _pump(tester, fake);
    await tester.tap(find.text(koT.cRbDomainChange));
    await settle(tester);
    await tester.enterText(find.byType(TextField), 'old.example');
    await tester.tap(find.text(koT.cRbDomainCheck));
    await settle(tester);
    expect(
      find.text(koT.cRbDomainInvalid),
      findsOneWidget,
      reason: 'same as now',
    );

    await tester.enterText(find.byType(TextField), 'new.example');
    await tester.tap(find.text(koT.cRbDomainCheck));
    await settle(tester);
    expect(
      find.text(koT.cRbDomainDnsBad('1.2.3.4', '9.9.9.9')),
      findsOneWidget,
    );
    expect(find.text(koT.cRbDomainApply), findsNothing);
    await unmount(tester);
  });

  testWidgets('no checklist before any move', (tester) async {
    await _pump(
      tester,
      _server(
        end: const {},
        checklist: [
          {'id': 'toss_payments_webhook', 'value': 'https://x', 'done': false},
        ],
      ),
    );
    expect(find.text(koT.cRbChecklistTitle), findsNothing);
    await unmount(tester);
  });

  testWidgets(
    'checklist copy buttons copy the exact API values, and ticks are saved',
    (tester) async {
      final copied = <String>[];
      tester.binding.defaultBinaryMessenger.setMockMethodCallHandler(
        SystemChannels.platform,
        (call) async {
          if (call.method == 'Clipboard.setData') {
            copied.add((call.arguments as Map)['text'] as String);
          }
          return null;
        },
      );
      addTearDown(
        () => tester.binding.defaultBinaryMessenger.setMockMethodCallHandler(
          SystemChannels.platform,
          null,
        ),
      );
      const url = 'https://new.example/v1/webhooks/tosspayments';
      const vars =
          'API_BASE=https://new.example\nAPP_LINK_DOMAIN=new.example,old.example';
      final fake = await _pump(
        tester,
        _server(
          end: const {},
          aliases: [
            {'host': 'old.example', 'since': '2026-11-01T00:00:00Z'},
          ],
          checklist: [
            {'id': 'toss_payments_webhook', 'value': url, 'done': false},
            {'id': 'github_store_vars', 'value': vars, 'done': true},
          ],
        )..reply('PUT', '/admin/domains/checklist/toss_payments_webhook', null),
      );
      expect(find.text(koT.cRbCheck_toss_payments_webhook), findsOneWidget);
      expect(find.text('APP_LINK_DOMAIN'), findsOneWidget);

      // One button per value: each variable's value alone, never two lines at once.
      for (final b in find.byTooltip(koT.cCopy).evaluate().toList()) {
        await tester.tap(find.byWidget(b.widget));
      }
      await settle(tester);
      expect(copied, [url, 'https://new.example', 'new.example,old.example']);

      await tester.tap(find.byType(Checkbox).first);
      await settle(tester);
      expect(
        fake
            .lastCall('PUT', '/admin/domains/checklist/toss_payments_webhook')!
            .body,
        {'done': true},
      );
      await unmount(tester);
    },
  );
}
