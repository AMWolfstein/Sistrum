import 'package:material_ui/material_ui.dart';
import 'package:sistrum/widgets/app_bottom_sheet.dart';
import 'package:sistrum/widgets/settings_group.dart';

/// A setting picked from a short list: a row with the chosen value that
/// opens a choice sheet.
class SettingsChoiceItem<T> extends StatelessWidget {
  const SettingsChoiceItem({
    super.key,
    required this.icon,
    required this.title,
    this.description,
    required this.selected,
    required this.choices,
    required this.onSelected,
    this.subtitle,
    this.enabled = true,
    this.bottomSpacing = 16,
    this.showDivider = true,
  });

  final IconData icon;
  final String title;

  /// The sheet's subtitle.
  final String? description;
  final T selected;
  final List<AppChoice<T>> choices;
  final ValueChanged<T> onSelected;

  /// The row's subtitle, by default the selected choice's title.
  final String? subtitle;
  final bool enabled;
  final double bottomSpacing;
  final bool showDivider;

  @override
  Widget build(BuildContext context) {
    final index = choices.indexWhere((choice) => choice.value == selected);
    return SettingsItem(
      icon: icon,
      title: title,
      subtitle: subtitle ?? (index < 0 ? null : choices[index].title),
      showDivider: showDivider,
      onTap: enabled
          ? () => showAppChoiceSheet<T>(
              context: context,
              title: title,
              subtitle: description,
              selected: selected,
              choices: choices,
              onSelected: onSelected,
              bottomSpacing: bottomSpacing,
            )
          : null,
    );
  }
}
