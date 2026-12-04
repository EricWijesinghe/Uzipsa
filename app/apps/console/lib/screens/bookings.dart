// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

import 'package:core/core.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:ui/ui.dart';

import '../booking_labels.dart';
import '../state.dart';
import 'confirm_action.dart';
import 'inbox.dart';
import '../widgets/inline_button.dart';

/// Detail payload: the booking JSON and the counts line (null when none).
typedef _PanelData = (Json, String?);

/// List + detail. Desktop shows both side by side; phones push the detail.
class BookingsScreen extends StatefulWidget {
  const BookingsScreen({super.key, this.quoteDesk = false});
  final bool quoteDesk;
  @override
  State<BookingsScreen> createState() => _BookingsScreenState();
}

class _BookingsScreenState extends State<BookingsScreen> with LiveReload {
  final _list = GlobalKey<AsyncViewState<List<Booking>>>();
  final _search = TextEditingController();

  /// Stage filter: null (all), `consult`, `requested`, `paid`, `done` or `cancelled`. See [v1Stage].
  String? _stage;
  String? _service;
  String? _selected;

  /// A day picked on the calendar: the list shows that day only.
  DateTime? _dayOnly;

  /// The schedule starts at today; past visits are one tap away.
  bool _past = false;

  static String _day(DateTime d) =>
      '${d.year.toString().padLeft(4, '0')}-${d.month.toString().padLeft(2, '0')}-${d.day.toString().padLeft(2, '0')}';

  @override
  void onLive() => _list.currentState?.reload();

  late final _pager = Pager<Booking>(
    context.api,
    '/admin/bookings',
    Booking.fromJson,
    query: () => {
      // Consultation and payment-requested are both status 0 on the server; the list splits them.
      'status': widget.quoteDesk
          ? '0'
          : switch (_stage) {
              'done' => '3',
              'cancelled' => '-1',
              _ => null,
            },
      'stage': switch (_stage) {
        'consult' || 'requested' || 'paid' => _stage,
        _ => null,
      },
      'service': _service,
      // A search, and the done/cancelled stages, look through every date: those visits are mostly past.
      'from': _dayOnly != null
          ? _day(_dayOnly!)
          : widget.quoteDesk ||
                _past ||
                _stage == 'done' ||
                _stage == 'cancelled' ||
                _search.text.trim().isNotEmpty
          ? null
          : _day(DateTime.now()),
      'to': _dayOnly == null ? null : _day(_dayOnly!),
      'q': _search.text.trim().isEmpty ? null : _search.text.trim(),
    },
  );

  void _open(Booking b) {
    if (context.isWide) {
      setState(() => _selected = b.id);
    } else {
      Navigator.of(context).push(
        MaterialPageRoute<void>(builder: (_) => BookingDetailPage(id: b.id)),
      );
    }
  }

  @override
  void dispose() {
    _search.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final t = context.t;
    final list = Column(
      children: [
        Padding(
          padding: const EdgeInsets.fromLTRB(
            Space.md,
            Space.md,
            Space.md,
            Space.xs,
          ),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Row(
                children: [
                  Expanded(
                    child: TextField(
                      controller: _search,
                      decoration: InputDecoration(
                        prefixIcon: const Icon(Icons.search_rounded),
                        hintText: t.cSearch,
                        isDense: true,
                      ),
                      onSubmitted: (_) => _list.currentState?.reload(),
                    ),
                  ),
                  const SizedBox(width: Space.xs),
                  // One compact button instead of a full-width dropdown; tinted while a service is picked.
                  PopupMenuButton<String>(
                    tooltip: t.cAllServices,
                    initialValue: _service ?? '',
                    onSelected: (v) {
                      setState(() => _service = v.isEmpty ? null : v);
                      _list.currentState?.reload();
                    },
                    itemBuilder: (_) => [
                      PopupMenuItem(
                        value: '',
                        child: KeepAllText(t.cAllServices),
                      ),
                      for (final c
                          in widget.quoteDesk
                              ? const ['move_out', 'move_in']
                              : const [
                                  'studio',
                                  'kitchen',
                                  'bathroom',
                                  'mattress',
                                  'aircon',
                                  'sofa',
                                  'move_out',
                                  'move_in',
                                ])
                        PopupMenuItem(
                          value: c,
                          child: KeepAllText(t.service(c)),
                        ),
                    ],
                    child: Container(
                      // 48 dp tall: a full tap target.
                      constraints: const BoxConstraints(minHeight: 48),
                      padding: const EdgeInsets.symmetric(
                        horizontal: Space.sm,
                        vertical: 10,
                      ),
                      decoration: BoxDecoration(
                        color: _service == null
                            ? null
                            : context.colors.primaryTint,
                        border: Border.all(color: context.colors.line),
                        borderRadius: BorderRadius.circular(10),
                      ),
                      child: Row(
                        mainAxisSize: MainAxisSize.min,
                        children: [
                          const Icon(Icons.tune_rounded, size: 18),
                          const SizedBox(width: 6),
                          KeepAllText(
                            _service == null
                                ? t.cAllServices
                                : t.serviceShort(_service!),
                            style: context.text.labelLarge,
                          ),
                        ],
                      ),
                    ),
                  ),
                ],
              ),
              if (!widget.quoteDesk) ...[
                const SizedBox(height: Space.xs),
                // Every status one tap away, in a single line that scrolls sideways when narrow.
                SingleChildScrollView(
                  scrollDirection: Axis.horizontal,
                  child: Row(
                    children: [
                      Padding(
                        padding: const EdgeInsets.only(right: 6),
                        child: FilterChip(
                          visualDensity: VisualDensity.compact,
                          label: KeepAllText(t.cSchedPast),
                          selected: _past,
                          onSelected: (v) {
                            setState(() => _past = v);
                            _list.currentState?.reload();
                          },
                        ),
                      ),
                      if (_dayOnly != null)
                        Padding(
                          padding: const EdgeInsets.only(right: 6),
                          child: InputChip(
                            visualDensity: VisualDensity.compact,
                            label: KeepAllText(
                              dateLabel(_dayOnly!, context.lang),
                            ),
                            onDeleted: () {
                              setState(() => _dayOnly = null);
                              _list.currentState?.reload();
                            },
                          ),
                        ),
                      // Consult-first stages: in consultation, asked to pay, paid, done, cancelled.
                      for (final (s, label) in <(String?, String)>[
                        (null, t.cAllStatus),
                        ('consult', t.v1StConsult),
                        ('requested', t.v1StRequested),
                        ('paid', t.v1StPaid),
                        ('done', t.v1StDone),
                        ('cancelled', t.v1StCancelled),
                      ])
                        Padding(
                          padding: const EdgeInsets.only(right: 6),
                          child: ChoiceChip(
                            showCheckmark: false,
                            visualDensity: VisualDensity.compact,
                            label: KeepAllText(label),
                            selected: _stage == s,
                            onSelected: (_) {
                              setState(() => _stage = s);
                              _list.currentState?.reload();
                            },
                          ),
                        ),
                    ],
                  ),
                ),
              ],
            ],
          ),
        ),
        Expanded(
          child: AsyncView<List<Booking>>(
            key: _list,
            load: _pager.first,
            builder: (context, _, reload) => LoadMore<Booking>(
              pager: _pager,
              builder: (context, all) {
                final rows = all;
                return rows.isEmpty && !_pager.hasMore
                    ? EmptyState(icon: Icons.inbox_rounded, title: t.cNoResults)
                    : RefreshIndicator(
                        onRefresh: reload,
                        child: ListView.separated(
                          itemCount: rows.length,
                          separatorBuilder: (_, _) => const Divider(height: 1),
                          // A date line opens each day, so the list reads as a schedule.
                          itemBuilder: (_, i) {
                            final row = _Row(
                              booking: rows[i],
                              selected: rows[i].id == _selected,
                              onTap: () => _open(rows[i]),
                            );
                            final newDay =
                                i == 0 ||
                                _day(rows[i].visitDate) !=
                                    _day(rows[i - 1].visitDate);
                            if (!newDay) return row;
                            return Column(
                              crossAxisAlignment: CrossAxisAlignment.stretch,
                              children: [
                                _DayHeader(
                                  date: rows[i].visitDate,
                                  today:
                                      _day(rows[i].visitDate) ==
                                      _day(DateTime.now()),
                                ),
                                row,
                              ],
                            );
                          },
                        ),
                      );
              },
            ),
          ),
        ),
      ],
    );
    // The month of paid visits. Picking a day narrows the list to that day's paid bookings.
    Widget calendar() => _PaidCalendar(
      selected: _dayOnly,
      onPick: (day) {
        setState(() {
          _dayOnly = day;
          _stage = 'paid';
        });
        _list.currentState?.reload();
      },
    );
    if (widget.quoteDesk) {
      if (!context.isWide) return list;
      return Row(
        children: [
          SizedBox(width: 440, child: list),
          const VerticalDivider(width: 1),
          Expanded(
            child: _selected == null
                ? EmptyState(
                    icon: Icons.touch_app_rounded,
                    title: t.cSelectBooking,
                  )
                : BookingPanel(
                    key: ValueKey(_selected),
                    id: _selected!,
                    onChanged: () => _list.currentState?.reload(),
                  ),
          ),
        ],
      );
    }
    if (!context.isWide) {
      // Phone width: the calendar folds away above the list.
      return Column(
        children: [
          ExpansionTile(
            title: KeepAllText(t.cCalTitle, style: context.text.titleSmall),
            children: [calendar()],
          ),
          Expanded(child: list),
        ],
      );
    }
    return Row(
      children: [
        SizedBox(width: 440, child: list),
        const VerticalDivider(width: 1),
        Expanded(
          // Nothing picked: the calendar. A picked booking shows its detail, with a way back.
          child: _selected == null
              ? Align(
                  alignment: Alignment.topCenter,
                  child: SingleChildScrollView(
                    padding: const EdgeInsets.all(Space.xl),
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.stretch,
                      children: [
                        KeepAllText(
                          t.cCalTitle,
                          style: context.text.titleMedium,
                        ),
                        const SizedBox(height: Space.sm),
                        calendar(),
                      ],
                    ),
                  ),
                )
              : Column(
                  children: [
                    Align(
                      alignment: Alignment.centerRight,
                      child: Padding(
                        padding: const EdgeInsets.only(
                          top: Space.xs,
                          right: Space.md,
                        ),
                        child: TextButton.icon(
                          onPressed: () => setState(() => _selected = null),
                          icon: const Icon(
                            Icons.calendar_month_rounded,
                            size: 18,
                          ),
                          label: KeepAllText(t.cCalBack),
                        ),
                      ),
                    ),
                    Expanded(
                      child: BookingPanel(
                        key: ValueKey(_selected),
                        id: _selected!,
                        onChanged: () => _list.currentState?.reload(),
                      ),
                    ),
                  ],
                ),
        ),
      ],
    );
  }
}

/// The consult-first stage of a booking with its tag colour: in consultation, payment requested (a price was
/// sent, not paid yet), paid, done or cancelled.
(String, ServiceHue) v1Stage(T t, Booking b) => (
  t.stage(b.status, priced: b.finalPrice != null),
  StatusHues.stage(b.status, priced: b.finalPrice != null),
);

/// A month grid counting the paid visits on each day. Loads the month's bookings and keeps the paid ones.
class _PaidCalendar extends StatefulWidget {
  const _PaidCalendar({required this.selected, required this.onPick});
  final DateTime? selected;
  final ValueChanged<DateTime> onPick;
  @override
  State<_PaidCalendar> createState() => _PaidCalendarState();
}

class _PaidCalendarState extends State<_PaidCalendar> with LiveReload {
  late DateTime _month = DateTime(DateTime.now().year, DateTime.now().month);
  Map<int, int> _counts = const {};
  int _gen = 0;

  static String _iso(DateTime d) =>
      '${d.year.toString().padLeft(4, '0')}-${d.month.toString().padLeft(2, '0')}-${d.day.toString().padLeft(2, '0')}';

  @override
  void initState() {
    super.initState();
    _load();
  }

  @override
  void onLive() => _load();

  Future<void> _load() async {
    final gen = ++_gen;
    final month = _month;
    final last = DateTime(month.year, month.month + 1, 0);
    final pager = Pager<Booking>(
      context.api,
      '/admin/bookings',
      Booking.fromJson,
      // Paid, assigned and done visits, filtered on the server.
      query: () => {
        'from': _iso(month),
        'to': _iso(last),
        'stage': 'visits',
        'limit': '100',
      },
    );
    try {
      await pager.first();
      // A busy month is more than one page; a few pages cover it.
      for (var i = 0; i < 20 && pager.hasMore; i++) {
        await pager.more();
      }
    } on Object {
      // The grid still shows the month; the counts stay as they were.
      return;
    }
    if (!mounted || gen != _gen) return;
    final counts = <int, int>{};
    for (final b in pager.rows) {
      counts[b.visitDate.day] = (counts[b.visitDate.day] ?? 0) + 1;
    }
    setState(() => _counts = counts);
  }

  void _shift(int by) {
    setState(() {
      _month = DateTime(_month.year, _month.month + by);
      _counts = const {};
    });
    _load();
  }

  @override
  Widget build(BuildContext context) {
    final c = context.colors;
    final ko = context.lang == 'ko';
    final now = DateTime.now();
    final daysInMonth = DateTime(_month.year, _month.month + 1, 0).day;
    // Sunday-first grid: weekday is 1 (Mon) to 7 (Sun).
    final lead = _month.weekday % 7;
    final cells = lead + daysInMonth;
    final weeks = (cells / 7).ceil();
    final names = ko
        ? const ['일', '월', '화', '수', '목', '금', '토']
        : const ['S', 'M', 'T', 'W', 'T', 'F', 'S'];
    return Padding(
      padding: const EdgeInsets.symmetric(horizontal: Space.xs),
      child: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          Row(
            children: [
              IconButton(
                tooltip: MaterialLocalizations.of(context).previousMonthTooltip,
                onPressed: () => _shift(-1),
                icon: const Icon(Icons.chevron_left_rounded),
              ),
              Expanded(
                child: KeepAllText(
                  ko
                      ? '${_month.year}년 ${_month.month}월'
                      : '${_month.year}-${_month.month.toString().padLeft(2, '0')}',
                  textAlign: TextAlign.center,
                  style: context.text.titleSmall,
                ),
              ),
              IconButton(
                tooltip: MaterialLocalizations.of(context).nextMonthTooltip,
                onPressed: () => _shift(1),
                icon: const Icon(Icons.chevron_right_rounded),
              ),
            ],
          ),
          Row(
            children: [
              for (final n in names)
                Expanded(
                  child: Center(
                    child: KeepAllText(
                      n,
                      style: context.text.labelSmall?.copyWith(
                        color: c.inkMuted,
                      ),
                    ),
                  ),
                ),
            ],
          ),
          const SizedBox(height: 4),
          for (var w = 0; w < weeks; w++)
            Row(
              children: [
                for (var d = 0; d < 7; d++)
                  Expanded(
                    child: () {
                      final day = w * 7 + d - lead + 1;
                      if (day < 1 || day > daysInMonth) {
                        return const SizedBox(height: 56);
                      }
                      final date = DateTime(_month.year, _month.month, day);
                      final count = _counts[day] ?? 0;
                      final isToday = _iso(date) == _iso(now);
                      final picked =
                          widget.selected != null &&
                          _iso(widget.selected!) == _iso(date);
                      return Padding(
                        padding: const EdgeInsets.all(2),
                        child: Semantics(
                          button: true,
                          label: '${_iso(date)}, $count',
                          excludeSemantics: true,
                          child: InkWell(
                            borderRadius: BorderRadius.circular(8),
                            onTap: () => widget.onPick(date),
                            child: Container(
                              height: 52,
                              decoration: BoxDecoration(
                                color: count > 0 ? c.primaryTint : null,
                                borderRadius: BorderRadius.circular(8),
                                border: Border.all(
                                  color: picked ? c.accent : Colors.transparent,
                                  width: 2,
                                ),
                              ),
                              child: Column(
                                mainAxisAlignment: MainAxisAlignment.center,
                                children: [
                                  KeepAllText(
                                    '$day',
                                    style: context.text.labelMedium?.copyWith(
                                      fontWeight: isToday
                                          ? FontWeight.w800
                                          : FontWeight.w500,
                                      color: isToday ? c.accent : c.ink,
                                    ),
                                  ),
                                  KeepAllText(
                                    count > 0 ? '$count' : '',
                                    style: context.text.labelSmall?.copyWith(
                                      fontWeight: FontWeight.w700,
                                      color: c.accent,
                                    ),
                                  ),
                                ],
                              ),
                            ),
                          ),
                        ),
                      );
                    }(),
                  ),
              ],
            ),
        ],
      ),
    );
  }
}

class _Row extends StatelessWidget {
  const _Row({
    required this.booking,
    required this.selected,
    required this.onTap,
  });
  final Booking booking;
  final bool selected;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    final b = booking;
    final t = context.t;
    final amount = b.finalPrice ?? b.listPrice ?? b.estimate;
    return ListTile(
      selected: selected,
      selectedTileColor: context.colors.primaryTint,
      // Selected rows keep ink text: the fill already marks the row.
      selectedColor: context.colors.ink,
      dense: true,
      leading: ServiceGlyph(b.serviceCode, size: 36),
      title: Row(
        children: [
          Expanded(
            child: KeepAllText(
              // The day is on the date line above: the row leads with the time and the service.
              '${b.isQuote ? (b.startHour < 12 ? t.morning : t.afternoon) : hourLabel(b.startHour, context.lang)} · ${t.serviceShort(b.serviceCode)}',
              style: context.text.titleSmall,
              overflow: TextOverflow.ellipsis,
            ),
          ),
          Flexible(
            child: Tag(label: v1Stage(t, b).$1, hue: v1Stage(t, b).$2),
          ),
        ],
      ),
      subtitle: KeepAllText(
        '${b.number} · ${districtLabel(b.j['district_code'] as String, b.address['road_address'] as String? ?? '', context.lang)}${amount == null ? '' : ' · ${context.won(amount)}'}${b.teamName == null ? '' : ' · ${b.teamName}'}',
        maxLines: 1,
        overflow: TextOverflow.ellipsis,
      ),
      onTap: onTap,
    );
  }
}

/// The date line over a day's bookings.
class _DayHeader extends StatelessWidget {
  const _DayHeader({required this.date, required this.today});
  final DateTime date;
  final bool today;

  @override
  Widget build(BuildContext context) => Container(
    width: double.infinity,
    color: context.colors.surfaceHigh,
    padding: const EdgeInsets.symmetric(horizontal: Space.md, vertical: 6),
    child: KeepAllText(
      today
          ? '${context.t.cToday} · ${dateLabel(date, context.lang)}'
          : dateLabel(date, context.lang),
      style: context.text.labelMedium?.copyWith(
        fontWeight: FontWeight.w700,
        color: today ? context.colors.accent : context.colors.inkSoft,
      ),
    ),
  );
}

/// Chat entry to the price-and-slot form: the card the desk fills in, in a dialog. [detail] is the
/// `/admin/bookings/{id}` answer the chat summary already holds.
Future<void> showPaymentRequest(BuildContext context, Json detail) async {
  final booking = Booking.fromJson(detail['booking'] as Json);
  // A counts booking (air conditioners and the like) is priced from its counts: name them in the form.
  String? counts;
  if (booking.unitCounts.isNotEmpty) {
    try {
      final services = (await context.api.get('/admin/services') as List)
          .cast<Json>();
      if (!context.mounted) return;
      counts = bookingCountsLine(context.t, booking, services);
    } on Exception {
      // The form still works; the chat summary names the service.
    }
  }
  if (!context.mounted) return;
  await showDialog<void>(
    context: context,
    builder: (ctx) => Dialog(
      child: ConstrainedBox(
        constraints: const BoxConstraints(maxWidth: 520),
        child: SingleChildScrollView(
          child: _QuoteDesk(
            booking: booking,
            estimate: detail['estimate_breakdown'] as Json?,
            countsLine: counts,
            onSent: () => Navigator.of(ctx).pop(),
          ),
        ),
      ),
    ),
  );
}

/// Full-page detail for phones and the command palette (by id or booking number).
class BookingDetailPage extends StatelessWidget {
  const BookingDetailPage({super.key, this.id, this.query});
  final String? id;
  final String? query;

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(title: KeepAllText(query ?? context.t.detailTitle)),
    body: id != null
        ? BookingPanel(id: id!)
        : AsyncView<List<Json>>(
            load: () async =>
                (await context.api.get('/admin/bookings', query: {'q': query})
                        as List)
                    .cast<Json>(),
            builder: (context, rows, _) => rows.isEmpty
                ? EmptyState(
                    icon: Icons.search_off_rounded,
                    title: context.t.cNoResults,
                  )
                : BookingPanel(id: rows.first['id'] as String),
          ),
  );
}

class BookingPanel extends StatefulWidget {
  const BookingPanel({super.key, required this.id, this.onChanged});
  final String id;
  final VoidCallback? onChanged;
  @override
  State<BookingPanel> createState() => _BookingPanelState();
}

class _BookingPanelState extends State<BookingPanel> with LiveReload {
  final _view = GlobalKey<AsyncViewState<_PanelData>>();

  @override
  void onLive() => _view.currentState?.reload();

  Future<_PanelData> _load() async {
    final api = context.api;
    final t = context.t;
    final d = await api.get('/admin/bookings/${widget.id}') as Json;
    final booking = Booking.fromJson(d['booking'] as Json);
    final services = booking.unitCounts.isEmpty
        ? const <Json>[]
        : (await api.get('/admin/services') as List).cast<Json>();
    return (d, bookingCountsLine(t, booking, services));
  }

  Future<void> _act(Future<void> Function() fn) async {
    try {
      await fn();
      if (!mounted) return;
      showToast(context, context.t.cDone);
      widget.onChanged?.call();
      await _view.currentState?.reload();
    } catch (e) {
      if (mounted) showToast(context, context.t.error(e));
    }
  }

  @override
  Widget build(BuildContext context) => AsyncView<_PanelData>(
    key: _view,
    load: _load,
    builder: (context, data, _) => _body(data.$1, data.$2),
  );

  Widget _body(Json d, String? countsLine) {
    final t = context.t;
    final b = Booking.fromJson(d['booking'] as Json);
    final customer = d['customer'] as Json;
    final payments = (d['payments'] as List).cast<Json>();
    return ListView(
      padding: const EdgeInsets.all(Space.xl),
      children: [
        Row(
          children: [
            ServiceGlyph(b.serviceCode, size: 48),
            const SizedBox(width: Space.md),
            Expanded(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  SelectableText(
                    '${b.number} · ${t.service(b.serviceCode)}',
                    style: context.text.titleLarge,
                  ),
                  KeepAllText(
                    '${dateLabel(b.visitDate, context.lang)} ${hourLabel(b.startHour, context.lang)}',
                    style: context.text.bodySmall,
                  ),
                  if (countsLine != null)
                    KeepAllText(countsLine, style: context.text.bodySmall),
                ],
              ),
            ),
            Tag(label: v1Stage(t, b).$1, hue: v1Stage(t, b).$2),
          ],
        ),
        const SizedBox(height: Space.lg),
        Wrap(
          spacing: Space.sm,
          runSpacing: Space.sm,
          children: [
            _InfoCard(
              title: t.cCustomer,
              lines: [
                customerNameLabel(t, customer['name'] as String?),
                formatKoreanPhone('${customer['phone']}'),
                if (customer['email'] != null) '${customer['email']}',
              ],
            ),
            _InfoCard(
              title: t.visitAddress,
              lines: [
                '${b.address['road_address']} ${b.address['detail']}',
                t.pyeong('${b.address['size_pyeong']}'),
              ],
            ),
            _InfoCard(
              title: t.cPayments,
              lines: [
                for (final p in payments)
                  '${_payKind(t, p['kind'] as String)} · ${context.won((p['amount'] as num).toInt())} · ${_payStatus(t, p['status'] as String)}${(p['refunded'] as num) > 0 ? ' (−${context.won((p['refunded'] as num).toInt())})' : ''}',
                if (payments.isEmpty) '-',
              ],
            ),
            if (b.visitNotes.values.any((v) => v is String && v.isNotEmpty))
              _InfoCard(
                title: t.visitNotes,
                lines: [
                  for (final v in b.visitNotes.values)
                    if (v is String && v.isNotEmpty) v,
                ],
              ),
          ],
        ),
        const SizedBox(height: Space.lg),
        // Done and cancelled bookings have no status left to change: no empty card.
        if (b.status >= 0 && b.status < 3)
          _StatusActions(booking: b, act: _act, onCancel: () => _cancel(b)),
        // The price and the payment request are sent from the chat only (one place to sell from).
        if (b.status == 0) ...[
          const SizedBox(height: Space.md),
          KeepAllText(
            t.cPayInChatHint,
            style: context.text.bodySmall?.copyWith(
              color: context.colors.inkSoft,
            ),
          ),
        ],
        const SizedBox(height: Space.lg),
        if (b.threadId != null)
          OutlinedButton.icon(
            icon: const Icon(Icons.forum_rounded),
            label: KeepAllText(t.cInbox),
            onPressed: () => Navigator.of(context).push(
              MaterialPageRoute<void>(
                builder: (_) => Scaffold(
                  appBar: AppBar(title: KeepAllText(b.number)),
                  body: ThreadView(threadId: b.threadId!),
                ),
              ),
            ),
          ),
      ],
    );
  }

  Future<void> _cancel(Booking b) async {
    final t = context.t;
    final amount = TextEditingController();
    final ok = await showDialog<bool>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: KeepAllText(t.cCancelRefund),
        content: TextField(
          controller: amount,
          keyboardType: TextInputType.number,
          inputFormatters: [FilteringTextInputFormatter.digitsOnly],
          decoration: InputDecoration(labelText: t.cRefundAmount),
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.of(ctx).pop(false),
            child: KeepAllText(t.cancel),
          ),
          FilledButton(
            style: FilledButton.styleFrom(
              backgroundColor: ctx.colors.danger,
              // The theme's label suits the owner's fill colour, not red.
              foregroundColor: labelOnFill(ctx.colors.danger),
            ).merge(compactFilled),
            onPressed: () => Navigator.of(ctx).pop(true),
            child: KeepAllText(t.cCancelRefund),
          ),
        ],
      ),
    );
    if (ok == true && mounted) {
      final api = context.api;
      await _act(
        () => api.post('/admin/bookings/${b.id}/cancel', {
          'refund_amount': amount.text.isEmpty ? null : int.parse(amount.text),
        }, ApiClient.newIdempotencyKey()),
      );
    }
    disposeAfterClose([amount]);
  }
}

String _payKind(T t, String k) => switch (k) {
  'deposit' => t.deposit,
  'balance' => t.balance,
  _ => t.total,
};
String _payStatus(T t, String s) => switch (s) {
  'paid' => t.quotePaid,
  'refunded' => t.cRefunded,
  'partially_refunded' => t.cPartRefunded,
  _ => t.cFailed,
};

/// Status buttons + team field. Own state so live refreshes don't wipe typing,
/// and a busy flag so a double tap can't send the same change twice.
class _StatusActions extends StatefulWidget {
  const _StatusActions({
    required this.booking,
    required this.act,
    required this.onCancel,
  });
  final Booking booking;
  final Future<void> Function(Future<void> Function()) act;
  final Future<void> Function() onCancel;
  @override
  State<_StatusActions> createState() => _StatusActionsState();
}

class _StatusActionsState extends State<_StatusActions> {
  late final _team = TextEditingController(text: widget.booking.teamName ?? '');
  bool _busy = false;

  Future<void> _run(Future<void> Function() fn) async {
    if (_busy) return;
    setState(() => _busy = true);
    try {
      await widget.act(fn);
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _status(int status, [String? team]) {
    final api = context.api;
    return _run(
      () => api.post('/admin/bookings/${widget.booking.id}/status', {
        'status': status,
        'team_name': ?team,
      }),
    );
  }

  @override
  void dispose() {
    _team.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final t = context.t;
    final b = widget.booking;
    // Consult-first: no team step; staff complete a paid visit directly.
    final consult = context.console.config.consultFirst;
    return AppCard(
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          KeepAllText(t.cChangeStatus, style: context.text.titleSmall),
          const SizedBox(height: Space.sm),
          if (!consult && b.status == 1 && b.proId == null)
            Row(
              children: [
                Expanded(
                  child: TextField(
                    controller: _team,
                    decoration: InputDecoration(
                      labelText: t.cTeamName,
                      isDense: true,
                    ),
                  ),
                ),
                const SizedBox(width: Space.xs),
                FilledButton(
                  style: FilledButton.styleFrom(minimumSize: const Size(0, 56)),
                  onPressed: _busy ? null : () => _status(2, _team.text),
                  child: KeepAllText(t.cAssign),
                ),
              ],
            ),
          const SizedBox(height: Space.xs),
          Wrap(
            spacing: Space.xs,
            runSpacing: Space.xs,
            children: [
              if (!consult && b.status == 2 && b.proId == null)
                FilledButton.tonal(
                  style: inlineFilled,
                  // Completion has no undo: ask first.
                  onPressed: _busy
                      ? null
                      : () async {
                          if (await confirmAction(
                            context,
                            t.cMarkDone,
                            message: t.cMarkDoneAsk,
                          )) {
                            await _status(3);
                          }
                        },
                  child: KeepAllText(t.cMarkDone),
                ),
              if (!consult && b.status == 2)
                OutlinedButton(
                  onPressed: _busy ? null : () => _status(1),
                  child: KeepAllText(t.cConfirm),
                ),
              // Consult-first: staff close a paid visit themselves. It asks for the customer's review and has no undo.
              if (consult &&
                  (b.status == 1 || b.status == 2) &&
                  b.proId == null)
                FilledButton.tonal(
                  style: inlineFilled,
                  onPressed: _busy
                      ? null
                      : () async {
                          if (await confirmAction(
                            context,
                            t.cMarkDone,
                            message: t.cMarkDoneAskV1,
                          )) {
                            await _status(3);
                          }
                        },
                  child: KeepAllText(t.cMarkDone),
                ),
              if (b.status >= 0 && b.status < 3)
                OutlinedButton(
                  style: OutlinedButton.styleFrom(
                    foregroundColor: context.colors.danger,
                  ),
                  onPressed: _busy ? null : () => _run(widget.onCancel),
                  child: KeepAllText(t.cCancelRefund),
                ),
            ],
          ),
        ],
      ),
    );
  }
}

class _InfoCard extends StatelessWidget {
  const _InfoCard({required this.title, required this.lines});
  final String title;
  final List<String> lines;
  @override
  Widget build(BuildContext context) => ConstrainedBox(
    constraints: const BoxConstraints(minWidth: 220, maxWidth: 360),
    child: AppCard(
      padding: const EdgeInsets.all(Space.md),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          KeepAllText(title, style: context.text.labelSmall),
          const SizedBox(height: 4),
          for (final l in lines)
            SelectableText(l, style: context.text.bodyMedium),
        ],
      ),
    ),
  );
}

/// Answers, calculated estimate, partner quotes side by side, then send the final price.
class _QuoteDesk extends StatefulWidget {
  const _QuoteDesk({
    required this.booking,
    required this.estimate,
    required this.onSent,
    this.countsLine,
  });
  final Booking booking;
  final Json? estimate;
  final VoidCallback onSent;
  final String? countsLine;
  @override
  State<_QuoteDesk> createState() => _QuoteDeskState();
}

class _QuoteDeskState extends State<_QuoteDesk> {
  late final _price = TextEditingController(
    text: '${widget.booking.finalPrice ?? widget.booking.estimate ?? ''}',
  );
  final _note = TextEditingController();
  bool _busy = false;

  /// The slot agreed in the consultation; starts at what the customer asked for.
  late DateTime _date = widget.booking.visitDate;
  int? _hourPicked;

  /// The start hour to send: the picked one, else the customer's, kept within the owner's visit hours.
  int get _hour {
    final c = context.console.config;
    return (_hourPicked ?? widget.booking.startHour).clamp(
      c.visitHourStart,
      c.visitHourEnd,
    );
  }

  Future<void> _pickDate() async {
    final today = DateTime.now();
    final first = DateTime(today.year, today.month, today.day);
    final picked = await showDatePicker(
      context: context,
      initialDate: _date.isBefore(first) ? first : _date,
      firstDate: first,
      lastDate: first.add(const Duration(days: 180)),
    );
    if (picked != null && mounted) setState(() => _date = picked);
  }

  String get _dateParam =>
      '${_date.year.toString().padLeft(4, '0')}-${_date.month.toString().padLeft(2, '0')}-${_date.day.toString().padLeft(2, '0')}';

  Future<void> _send({bool override = false}) async {
    setState(() => _busy = true);
    try {
      await context.api
          .post('/admin/bookings/${widget.booking.id}/send-quote', {
            'final_price': int.parse(_price.text),
            'note': _note.text.isEmpty ? null : _note.text,
            'visit_date': _dateParam,
            'start_hour': _hour,
            if (override) 'override': true,
          });
      if (!mounted) return;
      showToast(
        context,
        context.console.config.consultFirst
            ? context.t.cPayRequestSent
            : context.t.cQuoteSent,
      );
      widget.onSent();
    } on ApiException catch (e) {
      if (!mounted) return;
      // Far from the estimate: admins confirm and resend with the override; others need an admin.
      if (e.code == 'quote_override_required') {
        if (!context.console.isAdmin) {
          showToast(context, context.t.cQuoteNeedsAdmin);
        } else if (await _confirmOverride() && mounted) {
          setState(() => _busy = false);
          await _send(override: true);
        }
        return;
      }
      showToast(context, context.t.error(e));
    } catch (e) {
      if (mounted) showToast(context, context.t.error(e));
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  /// Puts the sent price back in the price field so staff can change it and send again.
  void _reviseSent() => setState(() {
    _price.text = '${widget.booking.finalPrice}';
  });

  /// Shows the typed price against the estimate before an admin overrides the ratio guard.
  Future<bool> _confirmOverride() async {
    final t = context.t;
    final price = int.parse(_price.text);
    final estimate = widget.booking.estimate ?? 0;
    final ratio = estimate > 0 ? (price / estimate).toStringAsFixed(1) : '–';
    final ok = await showDialog<bool>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: KeepAllText(t.cQuoteOverride),
        content: KeepAllText(
          t.cQuoteOverrideBody(
            context.won(price),
            context.won(estimate),
            ratio,
          ),
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.of(ctx).pop(false),
            child: KeepAllText(t.cancel),
          ),
          FilledButton(
            style: compactFilled,
            onPressed: () => Navigator.of(ctx).pop(true),
            child: KeepAllText(t.cQuoteOverride),
          ),
        ],
      ),
    );
    return ok ?? false;
  }

  @override
  void dispose() {
    _price.dispose();
    _note.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final t = context.t;
    final a = widget.booking.answers ?? const {};
    final e = widget.estimate;
    return AppCard(
      border: context.colors.sun,
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          Row(
            children: [
              Expanded(
                child: KeepAllText(
                  t.cPayRequestTitle,
                  style: context.text.titleMedium,
                ),
              ),
              if (widget.booking.finalPrice != null)
                Chip(
                  label: KeepAllText(t.quoteSentChip),
                  visualDensity: VisualDensity.compact,
                ),
            ],
          ),
          if (widget.booking.finalPrice != null) ...[
            _SentQuote(booking: widget.booking, onRevise: _reviseSent),
            const SizedBox(height: Space.sm),
          ],
          // What the customer asked for; the slot sent with the price is picked below.
          KeepAllText(
            '${widget.booking.finalPrice == null ? t.quoteWishedVisit : t.quoteVisit} ${dateLabel(widget.booking.visitDate, context.lang)} ${widget.booking.isQuote ? (widget.booking.startHour < 12 ? t.morning : t.afternoon) : hourLabel(widget.booking.startHour, context.lang)} · ${t.service(widget.booking.serviceCode)}',
            style: context.text.bodySmall,
          ),
          if (widget.countsLine != null)
            KeepAllText(widget.countsLine!, style: context.text.bodySmall),
          if (widget.booking.isQuote) ...[
            const SizedBox(height: Space.sm),
            KeepAllText(t.cAnswers, style: context.text.labelSmall),
            Wrap(
              spacing: 6,
              runSpacing: 6,
              children: [
                for (final (label, value) in quoteAnswerRows(t, a))
                  Chip(
                    label: KeepAllText('$label: $value'),
                    visualDensity: VisualDensity.compact,
                  ),
              ],
            ),
          ],
          if (e != null) ...[
            const SizedBox(height: Space.md),
            KeepAllText(t.cEstimateCalc, style: context.text.labelSmall),
            for (final (label, value) in estimateRows(t, e, context.won))
              KeepAllText('$label  $value', style: context.text.bodyMedium),
          ],
          const SizedBox(height: Space.md),
          // The visit slot the customer will see on the payment card.
          Row(
            children: [
              Expanded(
                child: OutlinedButton.icon(
                  onPressed: _busy ? null : _pickDate,
                  icon: const Icon(Icons.event_rounded, size: 18),
                  label: KeepAllText(
                    '${t.cVisitDatePick} · ${dateLabel(_date, context.lang)}',
                  ),
                ),
              ),
              const SizedBox(width: Space.sm),
              DropdownButton<int>(
                value: _hour,
                items: [
                  for (
                    var h = context.console.config.visitHourStart;
                    h <= context.console.config.visitHourEnd;
                    h++
                  )
                    DropdownMenuItem(
                      value: h,
                      child: KeepAllText(hourLabel(h, context.lang)),
                    ),
                ],
                onChanged: _busy
                    ? null
                    : (h) => setState(() => _hourPicked = h),
              ),
            ],
          ),
          const SizedBox(height: Space.sm),
          TextField(
            controller: _price,
            keyboardType: TextInputType.number,
            inputFormatters: [FilteringTextInputFormatter.digitsOnly],
            decoration: InputDecoration(
              labelText: t.cFinalPrice,
              isDense: true,
            ),
          ),
          const SizedBox(height: Space.xs),
          TextField(
            controller: _note,
            maxLength: 300,
            decoration: InputDecoration(labelText: t.cQuoteNote, isDense: true),
          ),
          PrimaryButton(
            label: t.cSendQuote,
            busy: _busy,
            onPressed: () => int.tryParse(_price.text) == null ? null : _send(),
          ),
        ],
      ),
    );
  }
}

/// The quote already sent for this booking: amount, sent time, resend and revise (K-04).
class _SentQuote extends StatelessWidget {
  const _SentQuote({required this.booking, required this.onRevise});
  final Booking booking;
  final VoidCallback onRevise;

  @override
  Widget build(BuildContext context) {
    final t = context.t;
    final amount = context.won(booking.finalPrice!);
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        KeepAllText(
          t.quoteSentEntry(amount, timeLabel(booking.updatedAt, context.lang)),
          style: context.text.labelMedium,
        ),
        Row(
          children: [
            ResendQuoteButton(bookingId: booking.id, label: t.quoteResend),
            TextButton(onPressed: onRevise, child: KeepAllText(t.quoteRevise)),
          ],
        ),
      ],
    );
  }
}
