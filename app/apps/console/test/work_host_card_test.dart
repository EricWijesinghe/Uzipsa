// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

import 'package:console/host_job.dart';
import 'package:console/screens/setup_domain.dart';
import 'package:core/core.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:test_support/test_support.dart';

import 'support/console_host.dart';

const _token = '0123456789abcdef0123456789abcdef';
const _stepUp = 'step-1';

/// The domains answer with [edge] (null: no work host), and owner jobs behind the password step-up that end `ok`.
FakeApi _server(Json? edge) {
  return FakeApi()
    ..reply('GET', '/admin/domains', {
      'current': 'old.example',
      'aliases': const <Json>[],
      'checklist': const <Json>[],
      'edge': ?edge,
    })
    ..on('POST', '/admin/host/jobs', (c) {
      if (c.headers['x-step-up'] != _stepUp) {
        return const ApiReply(403, {
          'error': {'code': 'stepup_required'},
        });
      }
      return const ApiReply(202, {'id': 'job', 'progress_token': _token});
    })
    ..reply('POST', '/auth/staff/step-up', {
      'stepup_token': _stepUp,
      'valid_minutes': 5,
    })
    ..reply('GET', '/admin/host/jobs/job', {'id': 'job', 'state': 'ok'});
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

Future<void> _tapAndStepUp(WidgetTester tester, String label) async {
  await tester.ensureVisible(find.text(label));
  await tester.tap(find.text(label));
  await settle(tester);
  expect(find.text(koT.cStepUpTitle), findsOneWidget);
  await tester.enterText(find.byType(TextField).last, 'owner-password-123');
  await tester.tap(find.text(koT.cStepUpConfirm));
  await settle(tester);
}

Json _job(FakeApi fake) =>
    fake.callsTo('POST', '/admin/host/jobs').last.body as Json;

void main() {
  setUp(() => hostJobPoll = const Duration(milliseconds: 100));

  testWidgets(
    'a work host that repeats the service address is refused before any job',
    (tester) async {
      final fake = await _pump(tester, _server(null));
      expect(find.text(koT.cRbWorkNone('old.example')), findsOneWidget);
      await tester.ensureVisible(find.text(koT.cRbKindWorkhostSet));
      await tester.tap(find.text(koT.cRbKindWorkhostSet));
      await settle(tester);
      for (final bad in ['www.old.example', 'old.example', 'not a host']) {
        await tester.enterText(find.byType(TextField).last, bad);
        await tester.tap(find.text(koT.save));
        await settle(tester);
        expect(find.text(koT.cRbWorkInvalid('old.example')), findsOneWidget);
      }
      expect(fake.callsTo('POST', '/admin/host/jobs'), isEmpty);
      await unmount(tester);
    },
  );

  testWidgets('the suggested work host is set through the owner step-up', (
    tester,
  ) async {
    final fake = await _pump(tester, _server(null));
    await tester.ensureVisible(find.text(koT.cRbKindWorkhostSet));
    await tester.tap(find.text(koT.cRbKindWorkhostSet));
    await settle(tester);
    await _tapAndStepUp(tester, koT.save);
    expect(_job(fake), {'kind': 'workhost-set', 'arg': 'work.old.example'});
    expect(
      fake.callsTo('POST', '/admin/host/jobs').last.headers['x-step-up'],
      _stepUp,
    );
    await unmount(tester);
  });

  testWidgets(
    'the console split is queued once and then points staff to the work host',
    (tester) async {
      final fake = await _pump(
        tester,
        _server({'work_host': 'work.old.example', 'split': 'off'}),
      );
      expect(find.text(koT.cRbWorkCurrent('work.old.example')), findsOneWidget);
      expect(find.text(koT.cRbWorkSplitWarn), findsOneWidget);
      await _tapAndStepUp(tester, koT.cRbWorkSplit);
      expect(_job(fake), {'kind': 'edge-split', 'arg': 'console'});
      expect(
        fake.callsTo('GET', '/admin/host/jobs/job'),
        isEmpty,
        reason: 'this page may lose the admin API once the split is on',
      );
      expect(find.text(koT.cRbWorkSplitQueued), findsOneWidget);
      expect(find.text(koT.cRbWorkOpen), findsOneWidget);
      await unmount(tester);
    },
  );

  testWidgets('with the split on, only turning it off is offered', (
    tester,
  ) async {
    final fake = await _pump(
      tester,
      _server({'work_host': 'work.old.example', 'split': 'console'}),
    );
    expect(find.text(koT.cRbWorkSplitOn), findsOneWidget);
    expect(find.text(koT.cRbWorkSplit), findsNothing);
    expect(find.text(koT.cRbWorkClear), findsNothing);
    await _tapAndStepUp(tester, koT.cRbWorkUnsplit);
    expect(_job(fake), {'kind': 'edge-split', 'arg': 'off'});
    await unmount(tester);
  });
}
