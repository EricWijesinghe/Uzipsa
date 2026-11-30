// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

import 'package:core/core.dart';
import 'package:flutter/material.dart';
import 'package:ui/ui.dart';
import 'package:url_launcher/url_launcher.dart';

import '../host_job.dart';
import '../state.dart';
import 'setup_domain.dart' show domainPattern;
import 'stepup.dart';

/// The console and staff host (`dahae workhost`) and the host split (`dahae edge console`), each an owner job
/// behind the password step-up. Only the console split is offered: partner and team apps cannot follow the work
/// host yet, so the server refuses `all`.
class WorkHostSection extends StatefulWidget {
  const WorkHostSection({
    super.key,
    required this.edge,
    required this.domain,
    required this.reload,
  });

  /// The domains answer's `edge` (`work_host`, `split`); null while no work host is set.
  final Json? edge;

  /// The service address, which the work host may not repeat.
  final String domain;
  final Future<void> Function() reload;

  @override
  State<WorkHostSection> createState() => _WorkHostSectionState();
}

class _WorkHostSectionState extends State<WorkHostSection> {
  late final _host = TextEditingController(text: 'work.${widget.domain}');
  bool _editing = false;
  bool _invalid = false;
  bool _busy = false;
  bool _split = false;
  String? _status;

  @override
  void dispose() {
    _host.dispose();
    super.dispose();
  }

  Future<void> _set() async {
    final h = _host.text.trim().toLowerCase();
    // Caddy refuses two sites for one name: the service address and its www. form are taken.
    final bad =
        !domainPattern.hasMatch(h) ||
        h == widget.domain ||
        h == 'www.${widget.domain}';
    setState(() => _invalid = bad);
    if (!bad) await _run('workhost-set', h);
  }

  Future<void> _run(String kind, String arg) async {
    final api = context.api, t = context.t;
    setState(() {
      _busy = true;
      _status = null;
    });
    try {
      final job = await runOwnerAction(
        context,
        () => queueHostJob(api, kind, arg),
        done: t.cRbWorkRunning,
      );
      if (job is! Json || !mounted) return;
      if (kind == 'edge-split' && arg == 'console') {
        // This page may be on the service address, which stops answering staff calls once the split is on.
        setState(() {
          _split = true;
          _status = t.cRbWorkSplitQueued;
        });
        return;
      }
      final end = await waitHostJob(
        api,
        job['id'] as String,
        limit: const Duration(minutes: 30),
      );
      if (!mounted) return;
      final ok = end['state'] == 'ok';
      setState(() {
        _editing = false;
        _status = ok
            ? t.cRbWorkDone
            : t.cRbDomainFailed(jobReason(end, t) ?? t.cRbDomainNoReason);
      });
      if (ok) await widget.reload();
    } catch (e) {
      if (mounted) showToast(context, t.error(e));
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    final t = context.t;
    final host = widget.edge?['work_host'] as String?;
    final split = _split || {'console', 'all'}.contains(widget.edge?['split']);
    final status = _status;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        KeepAllText(t.cRbWorkTitle, style: context.text.labelLarge),
        KeepAllText(
          host == null ? t.cRbWorkNone(widget.domain) : t.cRbWorkCurrent(host),
          style: context.text.bodyMedium,
        ),
        if (host != null)
          KeepAllText(
            split ? t.cRbWorkSplitOn : t.cRbWorkSplitOff,
            style: context.text.bodySmall,
          ),
        const SizedBox(height: Space.sm),
        ..._actions(t, host, split),
        if (status != null)
          Padding(
            padding: const EdgeInsets.symmetric(vertical: Space.sm),
            child: KeepAllText(status, style: context.text.bodyMedium),
          ),
        if (host != null && split)
          TextButton(
            onPressed: () => launchUrl(Uri.parse('https://$host/admin/')),
            child: KeepAllText(t.cRbWorkOpen),
          ),
      ],
    );
  }

  List<Widget> _actions(T t, String? host, bool split) {
    if (host == null && !_editing) {
      return [
        OutlinedButton(
          onPressed: _busy ? null : () => setState(() => _editing = true),
          child: KeepAllText(t.cRbKindWorkhostSet),
        ),
      ];
    }
    if (host == null) {
      return [
        TextField(
          controller: _host,
          enabled: !_busy,
          keyboardType: TextInputType.url,
          autocorrect: false,
          decoration: InputDecoration(
            labelText: t.cRbWorkTitle,
            errorText: _invalid ? t.cRbWorkInvalid(widget.domain) : null,
          ),
        ),
        const SizedBox(height: Space.sm),
        FilledButton(
          onPressed: _busy ? null : _set,
          child: KeepAllText(t.save),
        ),
      ];
    }
    if (split) {
      return [
        OutlinedButton(
          onPressed: _busy ? null : () => _run('edge-split', 'off'),
          child: KeepAllText(t.cRbWorkUnsplit),
        ),
      ];
    }
    return [
      KeepAllText(t.cRbWorkSplitWarn, style: context.text.bodySmall),
      const SizedBox(height: Space.sm),
      FilledButton(
        onPressed: _busy ? null : () => _run('edge-split', 'console'),
        child: KeepAllText(t.cRbWorkSplit),
      ),
      TextButton(
        onPressed: _busy ? null : () => _run('workhost-set', 'off'),
        child: KeepAllText(t.cRbWorkClear),
      ),
    ];
  }
}
