import 'package:cupertino_ui/cupertino_ui.dart' show CupertinoIcons;
import 'package:material_ui/material_ui.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:sistrum/theme/sistrum_icons.dart';

void main() {
  test('Sistrum directional icons mirror in right-to-left layouts', () {
    for (final icon in [
      sistrumIconFor(Icons.arrow_back),
      sistrumIconFor(Icons.chevron_left),
      sistrumArrowForward,
      CupertinoIcons.back,
      CupertinoIcons.forward,
      CupertinoIcons.right_chevron,
    ]) {
      expect(icon.matchTextDirection, isTrue, reason: '$icon');
    }
    // The mirrored glyphs are the same shapes as the SF-style names.
    expect(
      CupertinoIcons.back.codePoint,
      CupertinoIcons.chevron_back.codePoint,
    );
    expect(
      CupertinoIcons.forward.codePoint,
      CupertinoIcons.chevron_forward.codePoint,
    );
    expect(sistrumArrowForward.codePoint, CupertinoIcons.arrow_right.codePoint);
  });
}
