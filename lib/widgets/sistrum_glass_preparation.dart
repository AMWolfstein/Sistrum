import 'dart:async';

import 'package:material_ui/material_ui.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:liquid_glass_widgets/liquid_glass_widgets.dart'
    show GlassAccessibilityScope, LiquidGlassWidgets;
import 'package:sistrum/controllers/sistrum_glass_warmup.dart';
import 'package:sistrum/providers/runtime_profile_provider.dart';
import 'package:sistrum/theme/sistrum_theme.dart';

/// Starts the one-time preparation when the full glass theme is enabled,
/// including switching to Sistrum or enabling blur after the app has started.
class SistrumGlassPreparation extends ConsumerWidget {
  const SistrumGlassPreparation({super.key, required this.child});

  final Widget child;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final contrastBlocked = ref.watch(
      sistrumGlassContrastBlockedProvider(MediaQuery.highContrastOf(context)),
    );
    if (!SistrumGlassWarmup.isReady &&
        context.isSistrum &&
        ref.watch(sistrumGlassLevelProvider) == SistrumGlassLevel.liquid &&
        SistrumTheme.glassClarityOf(context) > 0.2 &&
        !contrastBlocked) {
      final view = View.maybeOf(context);
      if (view != null) unawaited(SistrumGlassWarmup.prepare(view));
    }
    // The glass package follows the app's theme rather than the system's,
    // and the app's own rule for when contrast turns glass off.
    return LiquidGlassWidgets.wrap(
      brightnessResolver: Theme.maybeBrightnessOf,
      child: GlassAccessibilityScope(
        reduceMotion: SistrumTheme.glassReduceMotionOf(context),
        reduceTransparency: contrastBlocked,
        child: child,
      ),
    );
  }
}
