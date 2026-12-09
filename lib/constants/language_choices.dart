import 'package:material_ui/material_ui.dart';
import 'package:sistrum/l10n/supported_locales.dart';

/// Display choices shared by onboarding and appearance settings.
const appLanguageChoices = [
  ('system', 'System Default', Icons.phone_android),
  ('en', 'English', Icons.language),
  ('ar', 'العربية', Icons.language),
  ('fr', 'Français', Icons.language),
];

final supportedLanguageChoices = List<(String, String, IconData)>.unmodifiable(
  appLanguageChoices.where(
    (choice) =>
        choice.$1 == 'system' || filteredLocaleCodes.contains(choice.$1),
  ),
);
