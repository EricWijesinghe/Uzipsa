// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

import 'dart:convert';

import 'package:console/host_job.dart';
import 'package:console/screens/server_recovery.dart';
import 'package:core/core.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:test_support/test_support.dart';

import 'support/console_host.dart';

const _token = '0123456789abcdef0123456789abcdef';
const _stepUp = 'step-1';

/// A server whose owner jobs need the password step-up: `rollback` runs, then ends in [end]; `keys-backup` ends in
/// [keysEnd] with [keysOut] as its one-time output.
FakeApi _server({
  Json end = const {'id': 'rb', 'state': 'ok'},
  Json keysEnd = const {'id': 'keys', 'state': 'ok'},
  String keysOut = '',
}) {
  var polls = 0;
  return FakeApi()
    ..on(
      'POST',
      '/admin/host/jobs',
      (c) => c.headers['x-step-up'] != _stepUp
          ? const ApiReply(403, {
              'error': {'code': 'stepup_required'},
            })
          : ApiReply(202, {
              'id': (c.body as Json)['kind'] == 'rollback' ? 'rb' : 'keys',
              'progress_token': _token,
            }),
    )
    ..reply('POST', '/auth/staff/step-up', {
      'stepup_token': _stepUp,
      'valid_minutes': 5,
    })
    ..on(
      'GET',
      '/admin/host/jobs/rb',
      (_) => ++polls == 1
          ? {'id': 'rb', 'state': 'running', 'progress_token': _token}
          : end,
    )
    ..reply('GET', '/admin/host/jobs/keys', keysEnd)
    ..reply('GET', '/admin/host/jobs/keys/output', {'text': keysOut})
    ..on('POST', '/admin/host/jobs/keys/kept', (_) => null);
}

Future<FakeApi> _pump(WidgetTester tester, FakeApi fake) async {
  setViewport(tester, tallPhoneSize);
  final env = await TestEnv.create(fake: fake, role: 'staff_admin');
  await pumpConsoleScreen(
    tester,
    env,
    SingleChildScrollView(child: ServerRecoveryCard(onQueued: () async {})),
  );
  await settle(tester);
  return fake;
}

/// Enters the password in the step-up prompt.
Future<void> _password(WidgetTester tester) async {
  expect(find.text(koT.cStepUpTitle), findsOneWidget);
  await tester.enterText(find.byType(TextField).last, 'owner-password-123');
  await tester.tap(find.text(koT.cStepUpConfirm));
  await settle(tester);
}

Future<void> _startRollback(WidgetTester tester) async {
  await tester.tap(find.widgetWithText(OutlinedButton, koT.srRollbackButton));
  await settle(tester);
  expect(find.text(koT.srRollbackConfirm), findsOneWidget);
  await tester.tap(find.widgetWithText(FilledButton, koT.srRollbackButton));
  await settle(tester);
}

Future<void> _keys(WidgetTester tester, String pass, [String? again]) async {
  final fields = find.byType(TextField);
  await tester.enterText(fields.at(0), pass);
  await tester.enterText(fields.at(1), again ?? pass);
  await tester.tap(find.widgetWithText(OutlinedButton, koT.srKeysButton));
  await settle(tester);
}

void main() {
  final saved = <(List<int>, String)>[];
  setUp(() {
    hostJobPoll = const Duration(milliseconds: 100);
    saved.clear();
    saveKeyCopy = (bytes, name) async {
      saved.add((bytes, name));
      return true;
    };
  });

  testWidgets(
    'rollback asks for the password, then queues the job with the step-up',
    (tester) async {
      final fake = await _pump(tester, _server());
      await _startRollback(tester);
      await _password(tester);
      final sent = fake.lastCall('POST', '/admin/host/jobs')!;
      expect(sent.body, {'kind': 'rollback', 'arg': ''});
      expect(sent.headers['x-step-up'], _stepUp);
      expect(fake.callsTo('POST', '/admin/host/jobs'), hasLength(2));
      await tester.pump(const Duration(seconds: 1));
      await settle(tester);
      expect(find.text(koT.srRollbackDone), findsOneWidget);
    },
  );

  testWidgets('a rollback the payout check stopped shows the agent\'s reason', (
    tester,
  ) async {
    const why = '토스 결과를 기다리는 정산이 있어서 되돌리지 않았어요';
    await _pump(
      tester,
      _server(end: const {'id': 'rb', 'state': 'failed', 'step': why}),
    );
    await _startRollback(tester);
    await _password(tester);
    await tester.pump(const Duration(seconds: 1));
    await settle(tester);
    expect(find.text(koT.srFailed(why)), findsOneWidget);
  });

  testWidgets('a short or unmatched passphrase sends nothing', (tester) async {
    final fake = await _pump(tester, _server());
    await _keys(tester, 'elevenchars');
    expect(find.text(koT.srKeysPassShort), findsOneWidget);
    await _keys(tester, 'correct horse battery', 'correct horse batterY');
    expect(find.text(koT.srKeysPassMismatch), findsOneWidget);
    expect(fake.callsTo('POST', '/admin/host/jobs'), isEmpty);
    expect(find.text(koT.cStepUpTitle), findsNothing);
  });

  testWidgets(
    'the key copy goes out as hex behind the owner step-up and is saved from the one-time output',
    (tester) async {
      final sealed = utf8.encode('Salted__ sealed bytes');
      final fake = await _pump(tester, _server(keysOut: base64.encode(sealed)));
      await _keys(tester, '비밀번호 열두 자 이상');
      await _password(tester);
      final sent = fake.lastCall('POST', '/admin/host/jobs')!;
      expect(sent.body, {
        'kind': 'keys-backup',
        'arg': hex(utf8.encode('비밀번호 열두 자 이상')),
      });
      expect(sent.headers['x-step-up'], _stepUp);
      expect(saved, hasLength(1));
      expect(saved.single.$1, sealed);
      expect(
        saved.single.$2,
        matches(RegExp(r'^dahae-keys-\d{8}-\d{6}\.env\.enc$')),
      );
      expect(
        fake.callsTo('POST', '/admin/host/jobs/keys/kept'),
        isEmpty,
        reason: 'saved is not kept until the owner says so',
      );
      expect(find.text(koT.srKeysKeptConfirm), findsOneWidget);
      await tester.tap(find.widgetWithText(FilledButton, koT.srKeysKept));
      await settle(tester);
      expect(fake.callsTo('POST', '/admin/host/jobs/keys/kept'), hasLength(1));
      expect(find.text(koT.srKeysDone), findsOneWidget);
      expect(
        tester.widget<TextField>(find.byType(TextField).first).controller!.text,
        isEmpty,
        reason: 'the passphrase does not stay on screen',
      );
    },
  );

  testWidgets(
    'a saved copy the owner has not moved off the server is not recorded',
    (tester) async {
      final fake = await _pump(tester, _server(keysOut: base64.encode([1, 2])));
      await _keys(tester, 'correct horse battery');
      await _password(tester);
      expect(saved, hasLength(1));
      await tester.tap(find.widgetWithText(TextButton, koT.cancel));
      await settle(tester);
      expect(fake.callsTo('POST', '/admin/host/jobs/keys/kept'), isEmpty);
      expect(find.text(koT.srKeysNotKept), findsOneWidget);
    },
  );

  testWidgets('a copy the browser could not save is never recorded', (
    tester,
  ) async {
    saveKeyCopy = (_, _) async => false;
    final fake = await _pump(tester, _server(keysOut: base64.encode([1, 2])));
    await _keys(tester, 'correct horse battery');
    await _password(tester);
    expect(find.text(koT.srKeysKeptConfirm), findsNothing);
    expect(fake.callsTo('POST', '/admin/host/jobs/keys/kept'), isEmpty);
    expect(find.text(koT.srKeysSaveFailed), findsOneWidget);
  });

  testWidgets('cancelling the password prompt queues nothing', (tester) async {
    final fake = await _pump(tester, _server());
    await _startRollback(tester);
    await tester.tap(find.text(koT.cStepUpCancel));
    await settle(tester);
    expect(fake.callsTo('POST', '/auth/staff/step-up'), isEmpty);
    expect(fake.callsTo('POST', '/admin/host/jobs'), hasLength(1));
    expect(fake.callsTo('GET', '/admin/host/jobs/rb'), isEmpty);
  });

  testWidgets(
    'a rollback still running after the wait is not called a failure',
    (tester) async {
      hostJobPoll = const Duration(minutes: 1);
      await _pump(tester, _server(end: const {'id': 'rb', 'state': 'running'}));
      await _startRollback(tester);
      await _password(tester);
      await tester.pump(const Duration(minutes: 40));
      await settle(tester);
      expect(find.text(koT.srStillRunning), findsOneWidget);
      expect(find.textContaining(koT.srFailed('')), findsNothing);
    },
  );

  testWidgets(
    'a job old server tools refused without a reason says to re-run the install line',
    (tester) async {
      await _pump(
        tester,
        _server(end: const {'id': 'rb', 'state': 'rejected'}),
      );
      await _startRollback(tester);
      await _password(tester);
      await tester.pump(const Duration(seconds: 1));
      await settle(tester);
      expect(find.text(koT.srOldTools), findsOneWidget);
    },
  );

  testWidgets('a key copy that was not made says why and saves nothing', (
    tester,
  ) async {
    const why = '비밀 키 사본 파일을 찾지 못했어요';
    await _pump(
      tester,
      _server(keysEnd: const {'id': 'keys', 'state': 'failed', 'step': why}),
    );
    await _keys(tester, 'correct horse battery');
    await _password(tester);
    expect(saved, isEmpty);
    expect(find.text(koT.srKeysFailed(why)), findsOneWidget);
  });

  testWidgets(
    'a key copy the server agent never picks up says so within minutes, not after ten',
    (tester) async {
      hostJobPoll = const Duration(seconds: 10);
      await _pump(
        tester,
        _server(keysEnd: const {'id': 'keys', 'state': 'queued'}),
      );
      await _keys(tester, 'correct horse battery');
      await _password(tester);
      await tester.pump(const Duration(minutes: 4));
      await settle(tester);
      expect(saved, isEmpty);
      expect(find.text(koT.hjAgentSilent), findsOneWidget);
      expect(find.text(koT.srStillRunning), findsNothing);
      // The buttons are back for another try.
      final button = tester.widget<OutlinedButton>(
        find.widgetWithText(OutlinedButton, koT.srKeysButton),
      );
      expect(button.onPressed, isNotNull);
    },
  );

  test('hex is lowercase and two digits per byte', () {
    expect(hex([0, 10, 255]), '000aff');
  });
}
