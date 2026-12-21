import 'package:material_ui/material_ui.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:mornye/theme/app_theme.dart';
import 'package:mornye/theme/mornye_theme.dart';

void main() {
  for (final (style, theme) in [
    ('Material', AppTheme.light()),
    ('Mornye', MornyeTheme.build(Brightness.light)),
  ]) {
    test('$style phones keep the platform tooltip timing', () {
      expect(theme.tooltipTheme.waitDuration, isNull);
    });
  }
}
