import 'package:flutter/widgets.dart';

int coverCacheWidthForViewport(
  BuildContext context, {
  double widthMultiplier = 1.0,
  int min = 320,
  int max = 2048,
}) {
  final dpr = MediaQuery.devicePixelRatioOf(context);
  final logicalWidth = MediaQuery.sizeOf(context).width * widthMultiplier;
  return (logicalWidth * dpr).round().clamp(min, max);
}

/// The decode width of a detail page's header cover. Phones show it across
/// the screen; wide decodes it once at its largest header size instead of
/// again for every pane width.
int detailHeaderCoverCacheWidth(BuildContext context) =>
    coverCacheWidthForViewport(context);
