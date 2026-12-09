import 'dart:io' show Platform;
import 'dart:ui' as ui;

import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:liquid_glass_widgets/liquid_glass_widgets.dart'
    show LiquidGlassSettings;
import 'package:material_ui/material_ui.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:sistrum/controllers/sistrum_glass_warmup.dart';
import 'package:sistrum/providers/runtime_profile_provider.dart';
import 'package:sistrum/theme/sistrum_theme.dart';
import 'package:sistrum/utils/adaptive_layout.dart';
import 'package:sistrum/utils/glass_state.dart';

/// Kept equal to pubspec.lock by a test; the package reports no version.
const liquidGlassWidgetsVersion = '1.23.0';

const _unavailable = 'Unavailable';

/// Every surface that can appear, so two reports line up row by row.
const glassSurfaces = [
  'tabBar',
  'bottomBarSideCapsule',
  'miniPlayer',
  'searchField',
  'segmentedControl',
  'selectionPill',
  'switch',
  'slider',
  'headerActionCapsule',
  'headerCircleButton',
  'artistHeaderArtwork',
  'pageSheetButton',
  'playerDetailsSheet',
  'actionButton',
  'panel',
  'overlayPanel',
  'surface',
  'lens',
  'warmup (offscreen, never shown)',
];

const _channel = MethodChannel('com.amwolfstein.sistrum/rendering_diagnostics');

String _show(Object? value) => switch (value) {
  null => _unavailable,
  double() => value.toStringAsFixed(3),
  Color() =>
    '#${value.toARGB32().toRadixString(16).padLeft(8, '0').toUpperCase()}',
  Enum() => value.name,
  _ => '$value',
};

Map<String, Object?> _material(LiquidGlassSettings s) => {
  'visibility': s.visibility,
  'glassColor': s.glassColor,
  'bodyMode': s.bodyMode,
  'blur': s.blur,
  'frost': s.frost,
  'frostOpacity': s.frostOpacity,
  'frostClamp': s.frostClamp,
  'thickness': s.thickness,
  'refractiveIndex': s.refractiveIndex,
  'chromaticAberration': s.chromaticAberration,
  'rimLight': s.rimLight,
  'rimShade': s.rimShade,
  'bodyShade': s.bodyShade,
  'saturation': s.saturation,
  'lightIntensity': s.lightIntensity,
  'lightAngle': s.lightAngle,
  'ambientStrength': s.ambientStrength,
  'ambientRim': s.ambientRim,
  'fresnelStrength': s.fresnelStrength,
  'whitenStrength': s.whitenStrength,
  'edgeAbsorption': s.edgeAbsorption,
  'sizeAdaptive': s.sizeAdaptive,
  'lensModel': s.lensModel,
  'pinchStrength': s.pinchStrength,
};

/// The Log Export's rendering section. Screen and theme values come from
/// [context]; surface decisions are the last ones each surface made.
Future<String> collectRenderingDiagnostics(BuildContext context) async {
  final container = ProviderScope.containerOf(context, listen: false);
  final view = View.of(context);
  final media = MediaQuery.of(context);
  final scale = AdaptiveUiScale.of(context);
  final userScale = AdaptiveUiScale.userOf(context);
  final clarity = SistrumTheme.glassClarityOf(context);
  final outlines = SistrumTheme.glassOutlinesOf(context);
  final theme = Theme.of(context);
  final level = container.read(sistrumGlassLevelProvider);
  final lowEnd = container.read(lowEndDeviceProvider);
  final blurSupport = container.read(deviceSupportsBackdropBlurProvider);
  final liquidSupport = container.read(deviceSupportsLiquidGlassProvider);
  final blurEnabled = container.read(backdropBlurEnabledProvider);
  final contrastBlocked = container.read(
    sistrumGlassContrastBlockedProvider(media.highContrast),
  );

  var native = const <String, Object?>{};
  try {
    // Copy and Share wait for this, so a stuck query is given up on.
    native =
        await _channel
            .invokeMapMethod<String, Object?>('collect')
            .timeout(const Duration(seconds: 5)) ??
        native;
  } catch (_) {}
  String? cachedTier;
  try {
    cachedTier = (await SharedPreferences.getInstance()).getString(
      'runtime_profile_tier_v1',
    );
  } catch (_) {}

  final out = StringBuffer();
  void section(String title, Map<String, Object?> values) {
    out.writeln('--- $title ---');
    for (final MapEntry(:key, :value) in values.entries) {
      out.writeln('$key: ${_show(value)}');
    }
    out.writeln();
  }

  final ram = int.tryParse('${native['totalRamBytes']}');
  final shaderFilters = ui.ImageFilter.isShaderFilterSupported;
  final backendLog = native['impellerBackendLog'];
  section('Hardware & Graphics', {
    'SoC manufacturer': native['socManufacturer'],
    'SoC model': native['socModel'],
    'Board': native['board'],
    'Total physical RAM (MiB)': ram == null ? null : ram ~/ (1024 * 1024),
    'GPU vendor (OpenGL ES driver)': native['gpuVendor'],
    'GPU model (OpenGL ES driver)': native['gpuRenderer'],
    'GPU driver (OpenGL ES version string)': native['glVersion'],
    if (native['gpuQueryError'] != null)
      'GPU query problem': native['gpuQueryError'],
    'OpenGL ES version (device capability)': native['deviceGlEsVersion'],
    'Vulkan API version (device capability)': native['vulkanApiVersion'],
    'Vulkan driver version': null,
    'Flutter backend (engine startup log)': backendLog != null
        ? 'Impeller $backendLog'
        : native['impellerDisabledByApp'] == 'true'
        ? 'Skia (this app turns Impeller off on this device)'
        : null,
    'Shader image filter support (runtime)': shaderFilters,
  });

  final physical = view.physicalSize;
  final logical = physical / view.devicePixelRatio;
  section('Flutter & Display', {
    'Flutter version': FlutterVersion.version,
    'Engine revision': FlutterVersion.engineRevision,
    'Dart version': FlutterVersion.dartVersion ?? Platform.version,
    'Physical resolution': '${physical.width} x ${physical.height}',
    'Logical resolution (system)':
        '${_show(logical.width)} x ${_show(logical.height)}',
    'Logical resolution (app, after UI scale)':
        '${_show(media.size.width)} x ${_show(media.size.height)}',
    'Device pixel ratio (system)': view.devicePixelRatio,
    'Device pixel ratio (effective in app)': media.devicePixelRatio,
    'Refresh rate (Flutter display)': view.display.refreshRate,
    'Refresh rate (Android, current)': native['refreshRate'],
    'Refresh rates supported': native['supportedRefreshRates'],
    'Density dpi (current)': native['densityDpi'],
    'Density dpi (device default)': native['stableDensityDpi'],
    'Adaptive UI scale (total)': scale,
    'Interface size setting': userScale,
    'GlassWindowSpace': scale == 1
        ? 'scale 1, no transform'
        : 'scale ${_show(scale)}: glass laid out at size x ${_show(scale)} and '
              'pixel ratio / ${_show(scale)}, drawn at 1/${_show(scale)}, '
              'content scaled back by ${_show(scale)}',
  });

  section('Runtime Profile', {
    'Runtime profile source (this launch)': GlassState.profileSource,
    'Cached device tier': cachedTier,
    'Detected device tier (this launch)':
        GlassState.profileSource == 'detected this launch' ? cachedTier : null,
    'Android Low RAM flag': native['lowRamDevice'],
    'Treated as low-end device': lowEnd,
    'Backdrop blur support (device profile)': blurSupport,
    'Liquid Glass support (device profile)': liquidSupport,
    'Backdrop blur enabled (profile or forced setting)': blurEnabled,
    'High contrast (system)': media.highContrast,
    'Disable animations (system)': media.disableAnimations,
    // Flutter reads this from iOS only.
    'Reduce motion (system)': null,
    'Reduce transparency (system)': null,
    'Glass blocked for contrast (app)': contrastBlocked,
  });

  section('Liquid Glass Configuration', {
    'liquid_glass_widgets version': liquidGlassWidgetsVersion,
    'App theme': theme.extension<SistrumTheme>() != null
        ? 'Sistrum, ${theme.brightness.name}'
        : 'Not Sistrum, ${theme.brightness.name}',
    'Glass level': level,
    'Glass clarity (setting)': clarity,
    'Glass outlines (setting)': outlines,
    'Requested glass quality': 'premium',
    'Effective glass quality (reported by the library)': null,
    'Library initialized by warmup': SistrumGlassWarmup.libraryInitialized,
    'Shader warmup': SistrumGlassWarmup.status,
  });

  out.writeln('--- Rendering Paths (last decision since app start) ---');
  final entries = GlassState.latest.entries.toList();
  final names = {...glassSurfaces, for (final entry in entries) entry.key.$1};
  for (final name in names) {
    final seen = entries.where((entry) => entry.key.$1 == name).toList()
      ..sort((a, b) => a.key.$2.compareTo(b.key.$2));
    if (seen.isEmpty) {
      out.writeln('[$name] $_unavailable (not built since app start)');
      continue;
    }
    for (final MapEntry(key: (_, path), :value) in seen) {
      out.writeln('[$name] $path');
      final settings = value['settings'];
      final values = {
        ...value,
        if (settings is LiquidGlassSettings) ..._material(settings),
      }..remove('settings');
      for (final MapEntry(:key, :value) in values.entries) {
        out.writeln('  $key: ${_show(value)}');
      }
    }
  }
  return out.toString();
}
