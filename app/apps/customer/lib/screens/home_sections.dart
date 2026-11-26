// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

part of 'home.dart';

/// The group tiles in server order, four to a row (CR-2).
class _GroupGrid extends StatelessWidget {
  const _GroupGrid({required this.groups, required this.services});
  final List<ServiceGroup> groups;
  final List<Service> services;

  @override
  Widget build(BuildContext context) {
    if (services.isEmpty) return const Skeleton(height: 200);
    return Column(
      children: [
        for (var row = 0; row < groups.length; row += _gridColumns)
          // Rows, not a fixed-ratio grid: a label that wraps makes its row taller instead of clipping.
          Row(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              for (var i = row; i < row + _gridColumns; i++)
                Expanded(
                  child: i < groups.length
                      ? _GroupTile(
                          group: groups[i],
                          index: i,
                          services: services,
                        )
                      : const SizedBox.shrink(),
                ),
            ],
          ),
      ],
    );
  }
}

/// N / HOT of a group: the server's badge, else the strongest badge among its member services.
String? groupBadge(ServiceGroup group, List<Service> services) {
  if (group.badge != null) return group.badge;
  final badges = [
    for (final s in services)
      if (group.services.contains(s.code)) s.content['badge'],
  ];
  if (badges.contains('hot')) return 'HOT';
  if (badges.contains('new')) return 'N';
  return null;
}

class _GroupTile extends StatelessWidget {
  const _GroupTile({
    required this.group,
    required this.index,
    required this.services,
  });
  final ServiceGroup group;
  final int index;
  final List<Service> services;

  @override
  Widget build(BuildContext context) {
    final t = context.t;
    final c = context.colors;
    final name = group.titleFor(Localizations.localeOf(context).languageCode);
    final badge = groupBadge(group, services);
    final badgeLabel = switch (badge) {
      'N' => t.dhBadgeNew,
      'HOT' => t.dhBadgeHot,
      _ => null,
    };
    void open() => openServiceGroup(context, group, services);
    return StaggerIn(
      index: index,
      step: _tileStep,
      child: Semantics(
        button: true,
        label: badgeLabel == null ? name : '$name, $badgeLabel',
        onTap: open,
        excludeSemantics: true,
        child: Pressable(
          radius: BorderRadius.circular(Radii.tile),
          onTap: open,
          child: Padding(
            padding: const EdgeInsets.symmetric(
              horizontal: 2,
              vertical: Space.xs,
            ),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                Stack(
                  clipBehavior: Clip.none,
                  children: [
                    Container(
                      width: _plate,
                      height: _plate,
                      alignment: Alignment.center,
                      decoration: BoxDecoration(
                        color: c.surfaceHigh,
                        borderRadius: BorderRadius.circular(Radii.tile),
                      ),
                      child: Icon3D(
                        group.icon,
                        size: _tileArt,
                        idle: Icon3DIdle.float,
                      ),
                    ),
                    if (badgeLabel != null)
                      PositionedDirectional(
                        top: -6,
                        end: -8,
                        child: _TileBadge(
                          label: badgeLabel,
                          after: _tileStep * index,
                        ),
                      ),
                  ],
                ),
                const SizedBox(height: Space.xs),
                KeepAllText(
                  name,
                  style: context.text.labelMedium,
                  textAlign: TextAlign.center,
                  // English group names ("Move-in & move-out cleaning") need a third line on a 360dp phone.
                  maxLines: 3,
                  overflow: TextOverflow.ellipsis,
                ),
              ],
            ),
          ),
        ),
      ),
    );
  }
}

/// Red N / HOT pill on a tile's corner. Pops in once, after its tile has arrived.
class _TileBadge extends StatelessWidget {
  const _TileBadge({required this.label, required this.after});
  final String label;
  final Duration after;

  @override
  Widget build(BuildContext context) {
    final wait = after + Motion.route;
    final total = wait + Motion.iconPop;
    return TweenAnimationBuilder<double>(
      tween: Tween(begin: 0, end: 1),
      duration: motionFor(context, total),
      curve: Interval(
        wait.inMilliseconds / total.inMilliseconds,
        1,
        curve: Curves.easeOutBack,
      ),
      builder: (_, scale, child) => Transform.scale(scale: scale, child: child),
      child: DecoratedBox(
        decoration: BoxDecoration(
          color: Semantic.danger,
          borderRadius: BorderRadius.circular(Radii.pill),
          border: Border.all(color: context.colors.surface, width: 1.5),
        ),
        child: ConstrainedBox(
          constraints: const BoxConstraints(
            minWidth: _badgeSize,
            minHeight: _badgeSize,
          ),
          child: Padding(
            padding: const EdgeInsets.symmetric(horizontal: 6),
            child: Center(
              widthFactor: 1,
              heightFactor: 1,
              // The pill is a fixed-size mark on the art, like the art itself.
              child: MediaQuery.withNoTextScaling(
                child: KeepAllText(
                  label,
                  style: context.text.labelSmall?.copyWith(
                    color: Colors.white,
                    fontWeight: FontWeight.w800,
                    fontSize: 11,
                    height: 1.1,
                  ),
                ),
              ),
            ),
          ),
        ),
      ),
    );
  }
}

class _AddAddressCard extends StatelessWidget {
  @override
  Widget build(BuildContext context) => AppCard(
    color: context.colors.primaryTint,
    level: Level.flat,
    onTap: () => showAddressForm(context),
    child: Row(
      children: [
        Icon(Icons.add_location_alt_rounded, color: context.primary, size: 32),
        const SizedBox(width: Space.md),
        Expanded(
          child: KeepAllText(
            context.t.homeAddAddress,
            style: context.text.bodyMedium,
          ),
        ),
        const Icon(Icons.chevron_right_rounded),
      ],
    ),
  );
}

class _RebookCard extends StatelessWidget {
  const _RebookCard({required this.booking});
  final Booking booking;

  @override
  Widget build(BuildContext context) {
    final s = context.app.service(booking.serviceCode);
    return AppCard(
      level: Level.flat,
      border: context.colors.line,
      onTap: s == null
          ? null
          : () => Navigator.of(context).push(
              MaterialPageRoute<void>(
                builder: (_) => ServiceScreen(
                  service: s,
                  initialUnit: booking.unitIndex,
                  initialCounts: booking.countsOf(s.units.length),
                ),
              ),
            ),
      child: Row(
        children: [
          ServiceGlyph(booking.serviceCode, size: 48),
          const SizedBox(width: Space.md),
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                KeepAllText(
                  context.t.homeRebook(context.t.service(booking.serviceCode)),
                  style: context.text.titleSmall,
                ),
                KeepAllText(
                  context.t.homeRebookBody,
                  style: context.text.bodySmall,
                ),
              ],
            ),
          ),
          Icon(Icons.replay_rounded, color: context.primary),
        ],
      ),
    );
  }
}

/// Three plain reassurances as a quiet checklist: one line each, no tiles, no colour.
class _TrustRow extends StatelessWidget {
  const _TrustRow();

  @override
  Widget build(BuildContext context) {
    final t = context.t;
    final c = context.colors;
    // The strings carry a line break for the old three-tile layout; here each is one line.
    final items = [
      for (final s in [t.trustVat, t.trustCancel, t.trustCard])
        s.replaceAll('\n', ' '),
    ];
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        Divider(height: 1, color: c.line),
        const SizedBox(height: Space.sm),
        for (final item in items)
          Padding(
            padding: const EdgeInsets.symmetric(vertical: 3),
            child: Row(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Padding(
                  padding: const EdgeInsets.only(top: 2),
                  child: Icon(Icons.check_rounded, size: 16, color: c.inkMuted),
                ),
                const SizedBox(width: Space.xs),
                Expanded(
                  child: KeepAllText(
                    item,
                    style: context.text.bodySmall?.copyWith(color: c.inkSoft),
                  ),
                ),
              ],
            ),
          ),
      ],
    );
  }
}
