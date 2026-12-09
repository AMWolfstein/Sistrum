import 'dart:math' as math;

import 'package:flutter/foundation.dart';
import 'package:material_ui/material_ui.dart';
import 'package:sistrum/models/unified_library_item.dart';
import 'package:sistrum/widgets/library_radio_art.dart';
import 'package:sistrum/widgets/sistrum_mix_banner.dart';

/// A Top Pick that is a radio station: its artists' circles on the mix
/// banner's color field, the station's name and "Radio Station" in the
/// caption, and the Sistrum lockup in the top trailing corner.
class SistrumRadioPick extends StatelessWidget {
  const SistrumRadioPick({
    super.key,
    required this.seed,
    required this.title,
    required this.subtitle,
    required this.artists,
    required this.items,
    required this.width,
    this.drift,
  });

  /// Picks the field's palette, as [SistrumMixBanner.seed] does.
  final int seed;
  final String title;
  final String subtitle;

  /// The station's own artist first, then the similar ones.
  final List<String> artists;
  final List<UnifiedLibraryItem> items;
  final double width;

  /// The phase the field flows through; without one it is still.
  final ValueListenable<double>? drift;

  @override
  Widget build(BuildContext context) {
    final textTheme = Theme.of(context).textTheme;
    final pixelRatio = MediaQuery.devicePixelRatioOf(context);
    final logoWidth = width * 0.3;
    final ring = sistrumBannerFieldColor(seed);
    // Pointer layouts use a compact caption, as the banners do.

    return RepaintBoundary(
      child: MediaQuery.withClampedTextScaling(
        maxScaleFactor: 1.2,
        child: SizedBox(
          width: width,
          height: width / SistrumMixBanner.aspectRatio,
          child: Stack(
            children: [
              Positioned.fill(
                child: SistrumBannerField(seed: seed, drift: drift),
              ),
              Positioned.fill(
                child: Column(
                  children: [
                    // The circles take the square above the caption, or
                    // less when large text leaves less.
                    Expanded(
                      child: LayoutBuilder(
                        builder: (context, constraints) => Center(
                          child: LibraryRadioCircles(
                            artists: artists,
                            items: items,
                            size: math.min(
                              constraints.maxWidth,
                              constraints.maxHeight,
                            ),
                            ring: (_) => ring,
                          ),
                        ),
                      ),
                    ),
                    Padding(
                      padding: const EdgeInsetsDirectional.fromSTEB(
                        16,
                        4,
                        16,
                        16,
                      ),
                      child: SizedBox(
                        width: double.infinity,
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          mainAxisSize: MainAxisSize.min,
                          children: [
                            Text(
                              title,
                              maxLines: 2,
                              overflow: TextOverflow.ellipsis,
                              style: textTheme.bodyMedium?.copyWith(
                                color: Colors.white,
                                fontSize: null,
                                fontWeight: FontWeight.w600,
                              ),
                            ),
                            Text(
                              subtitle,
                              maxLines: 1,
                              overflow: TextOverflow.ellipsis,
                              style: textTheme.bodySmall?.copyWith(
                                color: Colors.white.withValues(alpha: 0.82),
                                fontSize: null,
                                fontWeight: FontWeight.w500,
                              ),
                            ),
                          ],
                        ),
                      ),
                    ),
                  ],
                ),
              ),
              PositionedDirectional(
                top: 16,
                end: 16,
                child: ExcludeSemantics(
                  child: Image.asset(
                    sistrumLockupAsset,
                    width: logoWidth,
                    cacheWidth: (logoWidth * pixelRatio).round(),
                    filterQuality: FilterQuality.medium,
                  ),
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }
}
