import 'package:material_ui/material_ui.dart';
import 'package:sistrum/widgets/app_bottom_sheet.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:sistrum/l10n/l10n.dart';
import 'package:sistrum/constants/language_choices.dart';
import 'package:sistrum/controllers/clickable_metadata.dart';
import 'package:sistrum/models/settings.dart';
import 'package:sistrum/providers/runtime_profile_provider.dart';
import 'package:sistrum/providers/settings_provider.dart';
import 'package:sistrum/providers/theme_provider.dart';
import 'package:sistrum/screens/settings/home_layout_page.dart';
import 'package:sistrum/models/theme_settings.dart';
import 'package:sistrum/theme/app_tokens.dart';
import 'package:sistrum/theme/sistrum_theme.dart';
import 'package:sistrum/widgets/app_slider.dart';
import 'package:sistrum/widgets/sistrum_chrome.dart';
import 'package:sistrum/utils/adaptive_layout.dart';
import 'package:sistrum/utils/nav_bar_inset.dart';
import 'package:sistrum/widgets/settings_group.dart';
import 'package:sistrum/widgets/settings_percent_slider.dart';
import 'package:sistrum/widgets/app_icon.dart';
import 'package:sistrum/widgets/app_sliver_header.dart';
import 'package:sistrum/widgets/beta_badge.dart';
import 'package:sistrum/widgets/custom_font_setting.dart';

part 'appearance_settings_page_widgets.dart';

class AppearanceSettingsPage extends ConsumerWidget {
  const AppearanceSettingsPage({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final themeSettings = ref.watch(themeProvider);
    final settings = ref.watch(settingsProvider);

    return PopScope(
      canPop: true,
      child: Scaffold(
        body: CustomScrollView(
          slivers: [
            AppSliverHeader.page(title: context.l10n.appearanceTitle),

            ...settingsSectionSlivers(
              title: context.l10n.appearanceStyle,
              children: [
                for (final style in AppThemeStyle.values)
                  // The standard row, so the pair lines up with every other
                  // Settings row.
                  SettingsItem(
                    title: style == AppThemeStyle.sistrum
                        ? 'Sistrum'
                        : 'Material',
                    titleTrailing: style == AppThemeStyle.sistrum
                        ? const BetaBadge()
                        : null,
                    icon: style == AppThemeStyle.sistrum
                        ? Icons.music_note_outlined
                        : Icons.palette_outlined,
                    trailing: SettingsChoiceMark(
                      selected: themeSettings.style == style,
                      icon: Icons.check_circle,
                    ),
                    selected: themeSettings.style == style,
                    onTap: () =>
                        ref.read(themeProvider.notifier).setStyle(style),
                    showDivider: style != AppThemeStyle.values.last,
                  ),
              ],
            ),

            SliverToBoxAdapter(
              child: Padding(
                padding: EdgeInsets.symmetric(
                  horizontal: 16 + wideListInset(context),
                  vertical: 8,
                ),
                child: _ThemePreviewCard(),
              ),
            ),

            if (themeSettings.style == AppThemeStyle.sistrum)
              ...settingsSectionSlivers(
                title: context.l10n.sectionColor,
                children: [
                  _SistrumAccentPicker(
                    selected: themeSettings.sistrumAccent,
                    onChanged: ref
                        .read(themeProvider.notifier)
                        .setSistrumAccent,
                  ),
                  const _SistrumGlassClaritySlider(),
                  SettingsSwitchItem(
                    key: const ValueKey('sistrum-glass-outlines'),
                    icon: Icons.rounded_corner,
                    title: context.l10n.appearanceGlassOutlines,
                    subtitle: context.l10n.appearanceGlassOutlinesSubtitle,
                    value: themeSettings.sistrumGlassOutlines,
                    onChanged: ref
                        .read(themeProvider.notifier)
                        .setSistrumGlassOutlines,
                    showDivider: false,
                  ),
                ],
              )
            else ...[
              ...settingsSectionSlivers(
                title: context.l10n.sectionColor,
                children: [
                  SettingsSwitchItem(
                    icon: Icons.wallpaper,
                    title: context.l10n.appearanceDynamicColor,
                    subtitle: context.l10n.appearanceDynamicColorSubtitle,
                    value: themeSettings.useDynamicColor,
                    onChanged: (value) => ref
                        .read(themeProvider.notifier)
                        .setUseDynamicColor(value),
                    showDivider: false,
                  ),
                ],
              ),
              if (!themeSettings.useDynamicColor)
                SliverToBoxAdapter(
                  child: Padding(
                    padding: EdgeInsets.fromLTRB(
                      16 + wideListInset(context),
                      12,
                      16 + wideListInset(context),
                      0,
                    ),
                    child: _ColorPalettePicker(
                      currentColor: themeSettings.seedColorValue,
                      onColorSelected: (color) =>
                          ref.read(themeProvider.notifier).setSeedColor(color),
                    ),
                  ),
                ),
            ],

            ...settingsSectionSlivers(
              title: context.l10n.sectionTheme,
              connected: true,
              children: [
                _ThemeModeSelector(
                  currentMode: themeSettings.themeMode,
                  onChanged: (mode) =>
                      ref.read(themeProvider.notifier).setThemeMode(mode),
                ),
                if (themeSettings.style == AppThemeStyle.material &&
                    Theme.of(context).brightness == Brightness.dark)
                  SettingsSwitchItem(
                    icon: Icons.brightness_2,
                    title: context.l10n.appearanceAmoledDark,
                    subtitle: context.l10n.appearanceAmoledDarkSubtitle,
                    value: themeSettings.useAmoled,
                    onChanged: (value) =>
                        ref.read(themeProvider.notifier).setUseAmoled(value),
                    showDivider: false,
                  ),
              ],
            ),

            SliverToBoxAdapter(
              child: SettingsGroup(
                connected: true,
                children: [
                  SettingsSwitchItem(
                    icon: Icons.font_download_outlined,
                    title: context.l10n.appearanceUseSystemFont,
                    subtitle: context.l10n.appearanceUseSystemFontSubtitle,
                    value: themeSettings.useSystemFont,
                    onChanged: ref
                        .read(themeProvider.notifier)
                        .setUseSystemFont,
                  ),
                  SettingsSwitchItem(
                    icon: Icons.animation,
                    title: context.l10n.appearanceHeroAnimations,
                    subtitle: context.l10n.appearanceHeroAnimationsSubtitle,
                    value: settings.heroAnimationsEnabled,
                    onChanged: (value) => ref
                        .read(settingsProvider.notifier)
                        .setHeroAnimationsEnabled(value),
                  ),
                  const _AnimationSpeedSlider(),
                  const CustomFontSetting(),
                  SettingsSwitchItem(
                    icon: Icons.blur_on,
                    title: context.l10n.appearanceForceBlur,
                    subtitle: context.l10n.appearanceForceBlurSubtitle,
                    value: settings.forceBackdropBlur,
                    onChanged: (value) => ref
                        .read(settingsProvider.notifier)
                        .setForceBackdropBlur(value),
                    showDivider: false,
                  ),
                ],
              ),
            ),

            ...settingsSectionSlivers(
              title: context.l10n.sectionLanguage,
              connected: true,
              children: [
                _LanguageSelector(
                  currentLocale: settings.locale,
                  onChanged: (locale) =>
                      ref.read(settingsProvider.notifier).setLocale(locale),
                ),
              ],
            ),

            ...settingsSectionSlivers(
              title: context.l10n.sectionLayout,
              connected: true,
              children: [
                const _InterfaceSizeSlider(),
                SettingsSwitchItem(
                  key: const ValueKey('hide-status-bar'),
                  icon: Icons.fullscreen,
                  title: context.l10n.appearanceHideStatusBar,
                  subtitle: context.l10n.appearanceHideStatusBarSubtitle,
                  value: settings.hideStatusBar,
                  onChanged: ref
                      .read(settingsProvider.notifier)
                      .setHideStatusBar,
                ),
                _HistoryViewSelector(
                  currentMode: settings.historyViewMode,
                  onChanged: (mode) => ref
                      .read(settingsProvider.notifier)
                      .setHistoryViewMode(mode),
                ),
                if (settings.usesBuiltInPlayer)
                  SettingsSwitchItem(
                    key: const ValueKey('home-continue-listening'),
                    icon: Icons.play_circle_outline,
                    title: context.l10n.homeContinueListening,
                    subtitle: context.l10n.appearanceContinueListeningSubtitle,
                    value: settings.homeContinueListening,
                    onChanged: ref
                        .read(settingsProvider.notifier)
                        .setHomeContinueListening,
                  ),
                SettingsSwitchItem(
                  key: const ValueKey('home-recommendations'),
                  icon: Icons.auto_awesome_outlined,
                  title: context.l10n.homeRecommendedForYou,
                  subtitle: context.l10n.appearanceRecommendationsSubtitle,
                  value: settings.homeRecommendations,
                  onChanged: ref
                      .read(settingsProvider.notifier)
                      .setHomeRecommendations,
                ),
                SettingsItem(
                  key: const ValueKey('home-edit'),
                  icon: Icons.tune,
                  title: context.l10n.homeEdit,
                  subtitle: context.l10n.homeEditSubtitle,
                  onTap: () =>
                      pushPage<void>(context, (_) => const HomeLayoutPage()),
                  showDivider: false,
                ),
              ],
            ),

            const SliverToBoxAdapter(child: SizedBox(height: 32)),
            const NavBarSliverSpacer(),
          ],
        ),
      ),
    );
  }
}
