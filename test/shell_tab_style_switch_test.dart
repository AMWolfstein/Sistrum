import 'package:flutter_test/flutter_test.dart';
import 'package:sistrum/services/shell_navigation_service.dart';

void main() {
  test('Radio follows Library, Search follows the Store', () {
    expect(
      shellTabOrder(showRadio: true, showStore: true, settingsTab: false),
      [
        ShellTab.home,
        ShellTab.library,
        ShellTab.radio,
        ShellTab.repository,
        ShellTab.search,
      ],
    );
    expect(
      shellTabOrder(showRadio: false, showStore: false, settingsTab: false),
      [ShellTab.home, ShellTab.library, ShellTab.search],
    );
  });

  test('a phone bar holds Settings or Radio, never more than five', () {
    for (final sistrum in [false, true]) {
      for (final showRadio in [false, true]) {
        final settingsTab = shellSettingsIsTab(
          sistrum: sistrum,
          showRadio: showRadio,
        );
        // Material lists Settings while Radio is off; Sistrum never does.
        expect(settingsTab, !sistrum && !showRadio);
        for (final showStore in [false, true]) {
          final order = shellTabOrder(
            showRadio: showRadio,
            showStore: showStore,
            settingsTab: settingsTab,
          );
          expect(order.contains(ShellTab.settings), settingsTab);
          if (settingsTab) expect(order.last, ShellTab.settings);
          expect(order.length, lessThanOrEqualTo(5));
        }
      }
    }
  });
}
