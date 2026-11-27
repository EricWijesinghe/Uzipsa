// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

import 'package:core/core.dart';
import 'package:flutter/material.dart';
import 'package:ui/ui.dart';

import '../host_job.dart';
import '../state.dart';
import 'confirm_action.dart';
import 'stepup.dart';

const _days = ['mon', 'tue', 'wed', 'thu', 'fri', 'sat', 'sun'];
final _hhmm = RegExp(r'^([01]\d|2[0-3]):[0-5]\d$');

/// Queues one owner job behind the owner's password step-up; resolves true when it was queued.
Future<bool> sendOwnerJob(BuildContext context, String kind, String arg) async {
  final api = context.api;
  final sent = await runOwnerAction(
    context,
    () => queueHostJob(api, kind, arg),
    done: context.t.cRbJobQueued,
  );
  return sent != null;
}

/// Owner-only server settings that used to need a terminal: update channel, update schedule, backup,
/// restart and skip. Each sends one server job (owner step-up); [onQueued] refreshes the job list.
class HostControls extends StatefulWidget {
  const HostControls({super.key, required this.onQueued});
  final Future<void> Function() onQueued;

  @override
  State<HostControls> createState() => _HostControlsState();
}

class _HostControlsState extends State<HostControls> {
  String _channel = 'stable';
  String _day = 'mon';
  final _time = TextEditingController(text: '04:00');
  bool _badTime = false;

  @override
  void dispose() {
    _time.dispose();
    super.dispose();
  }

  Future<void> _send(String kind, String arg) async {
    if (await sendOwnerJob(context, kind, arg)) await widget.onQueued();
  }

  void _schedule() {
    final time = _time.text.trim();
    if (_day != 'off' && !_hhmm.hasMatch(time)) {
      setState(() => _badTime = true);
      return;
    }
    setState(() => _badTime = false);
    _send('schedule', _day == 'off' ? 'off' : '$_day@$time');
  }

  Future<void> _restart() async {
    final t = context.t;
    if (await confirmAction(
      context,
      t.cRbRestart,
      message: t.cRbRestartConfirm,
    )) {
      if (mounted) await _send('restart', 'all');
    }
  }

  @override
  Widget build(BuildContext context) {
    final t = context.t;
    final dayNames = t.cRbDays.split(',');
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        KeepAllText(t.cRbHostTitle, style: context.text.labelLarge),
        const SizedBox(height: Space.sm),
        KeepAllText(t.cRbChannel, style: context.text.bodyMedium),
        Wrap(
          spacing: Space.sm,
          crossAxisAlignment: WrapCrossAlignment.center,
          children: [
            SegmentedButton<String>(
              segments: [
                ButtonSegment(
                  value: 'stable',
                  label: KeepAllText(t.cRbChannelStable),
                ),
                ButtonSegment(
                  value: 'beta',
                  label: KeepAllText(t.cRbChannelBeta),
                ),
              ],
              selected: {_channel},
              onSelectionChanged: (s) => setState(() => _channel = s.first),
            ),
            OutlinedButton(
              onPressed: () => _send('channel', _channel),
              child: KeepAllText(t.cRbApply),
            ),
          ],
        ),
        const SizedBox(height: Space.md),
        KeepAllText(t.cRbSchedule, style: context.text.bodyMedium),
        Wrap(
          spacing: Space.sm,
          crossAxisAlignment: WrapCrossAlignment.center,
          children: [
            DropdownButton<String>(
              value: _day,
              items: [
                for (var i = 0; i < _days.length; i++)
                  DropdownMenuItem(
                    value: _days[i],
                    child: KeepAllText(dayNames[i]),
                  ),
                DropdownMenuItem(value: 'off', child: KeepAllText(t.cRbOff)),
              ],
              onChanged: (v) => setState(() => _day = v ?? _day),
            ),
            if (_day != 'off')
              SizedBox(
                width: 140,
                child: TextField(
                  controller: _time,
                  decoration: InputDecoration(
                    labelText: t.cRbTime,
                    isDense: true,
                    errorText: _badTime ? t.cRbInvalidTime : null,
                  ),
                ),
              ),
            OutlinedButton(
              onPressed: _schedule,
              child: KeepAllText(t.cRbApply),
            ),
          ],
        ),
        const SizedBox(height: Space.md),
        Wrap(
          spacing: Space.sm,
          runSpacing: Space.sm,
          children: [
            OutlinedButton(
              onPressed: () => _send('backup-now', ''),
              child: KeepAllText(t.cRbBackupNow),
            ),
            OutlinedButton(
              onPressed: () => _send('update-skip', ''),
              child: KeepAllText(t.cRbSkipUpdate),
            ),
            OutlinedButton(
              onPressed: _restart,
              child: KeepAllText(t.cRbRestart),
            ),
          ],
        ),
      ],
    );
  }
}

/// The uptime heartbeat: shows whether a ping URL is set and lets the owner set or clear it
/// (`heartbeat` job, owner step-up). The server agent checks the URL again before writing it.
class HeartbeatCard extends StatefulWidget {
  const HeartbeatCard({super.key, required this.configured});
  final bool configured;

  @override
  State<HeartbeatCard> createState() => _HeartbeatCardState();
}

class _HeartbeatCardState extends State<HeartbeatCard> {
  final _url = TextEditingController();
  bool _invalid = false;

  @override
  void dispose() {
    _url.dispose();
    super.dispose();
  }

  Future<void> _save(String arg) async {
    final u = Uri.tryParse(arg);
    // The root agent reads jobs as key=value lines and refuses any '=' in a value.
    if (arg != 'off' &&
        (u == null ||
            u.scheme != 'https' ||
            u.host.isEmpty ||
            arg.contains('='))) {
      setState(() => _invalid = true);
      return;
    }
    setState(() => _invalid = false);
    if (await sendOwnerJob(context, 'heartbeat', arg)) _url.clear();
  }

  @override
  Widget build(BuildContext context) {
    final t = context.t;
    final on = widget.configured;
    return AppCard(
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Icon(
                on ? Icons.favorite_rounded : Icons.heart_broken_rounded,
                color: on ? context.colors.fresh : context.colors.sun,
              ),
              const SizedBox(width: Space.md),
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    KeepAllText(t.oHeartbeat, style: context.text.titleSmall),
                    KeepAllText(
                      on ? t.oHeartbeatOn : t.cRbHeartbeatOff,
                      style: context.text.bodySmall,
                    ),
                  ],
                ),
              ),
            ],
          ),
          const SizedBox(height: Space.sm),
          TextField(
            controller: _url,
            keyboardType: TextInputType.url,
            decoration: InputDecoration(
              labelText: t.cRbHeartbeatUrl,
              errorText: _invalid ? t.cRbHeartbeatInvalid : null,
            ),
          ),
          const SizedBox(height: Space.sm),
          Wrap(
            spacing: Space.sm,
            children: [
              OutlinedButton(
                onPressed: () => _save(_url.text.trim()),
                child: KeepAllText(t.save),
              ),
              if (on)
                TextButton(
                  onPressed: () => _save('off'),
                  child: KeepAllText(t.cRbOff),
                ),
            ],
          ),
        ],
      ),
    );
  }
}
