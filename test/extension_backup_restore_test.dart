import 'dart:convert';
import 'dart:io';

import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:sistrum/models/settings.dart';
import 'package:sistrum/providers/extension_provider.dart';
import 'package:sistrum/providers/settings_provider.dart';
import 'package:shared_preferences/shared_preferences.dart';

const _registry = 'https://example.test/extensions/registry.json';

Map<String, dynamic> _manifest(String id, {bool enabled = true}) => {
  'id': id,
  'name': id,
  'display_name': 'Example extension',
  'version': '1.0.0',
  'enabled': enabled,
  'has_download_provider': true,
  'has_metadata_provider': true,
  'settings': [
    {'key': 'api_key', 'type': 'string', 'secret': true},
  ],
};

class _Settings extends SettingsNotifier {
  @override
  AppSettings build() => const AppSettings(defaultService: 'example-one');
}

class _ReadyExtensions extends ExtensionNotifier {
  @override
  ExtensionState build() => const ExtensionState(isInitialized: true);
}

class _RepositoryBackend {
  bool initialized = false;
  String cacheDir = '';
  List<String> registryUrls = const [];
  final installed = <String, Map<String, dynamic>>{};
  final settings = <String, Map<String, dynamic>>{};
  final downloads = <String>[];

  /// The registry URL each download asked for, by extension id.
  final downloadSources = <String, String>{};
  final unavailable = <String>{};

  Future<Object?> handle(MethodCall call) async {
    final args = ((call.arguments as Map?) ?? const {}).cast<String, dynamic>();
    final result = _invoke(call.method, args);
    if (call.method == 'downloadRepoExtension') return result;
    return jsonEncode(result);
  }

  Object? _invoke(String method, Map<String, dynamic> args) {
    final id = args['extension_id'] as String? ?? '';
    switch (method) {
      case 'initExtensionRepo':
        initialized = true;
        cacheDir = args['cache_dir'] as String;
      case 'setRepoRegistryUrls':
        if (!initialized) throw StateError('Repository is not initialized');
        registryUrls = (args['registry_urls'] as List).cast<String>();
      case 'getRepoCatalog':
        if (!initialized) throw StateError('Repository is not initialized');
        return {
          'sources': [
            for (final url in registryUrls)
              {'registry_url': url, 'name': url, 'error': ''},
          ],
          'extensions': const <Map<String, dynamic>>[],
        };
      case 'getInstalledExtensions':
        return installed.values.toList();
      case 'getExtensionSettings':
        return settings[id] ?? const <String, dynamic>{};
      case 'setExtensionSettings':
        settings[id] = (jsonDecode(args['settings'] as String) as Map)
            .cast<String, dynamic>();
      case 'setExtensionEnabled':
        installed[id]!['enabled'] = args['enabled'];
      case 'downloadRepoExtension':
        if (registryUrls.isEmpty) throw StateError('No registry configured');
        final source = args['registry_url'] as String? ?? '';
        if (source.isNotEmpty && !registryUrls.contains(source)) {
          throw StateError('Registry not configured');
        }
        if (unavailable.contains(id)) throw StateError('Extension not in repo');
        downloads.add(id);
        downloadSources[id] = source;
        return '${args['dest_dir']}/$id.sflx';
      case 'loadExtensionFromPath':
        final path = args['file_path'] as String;
        final id = path.split('/').last.replaceFirst('.sflx', '');
        return installed[id] = _manifest(id);
    }
    return null;
  }
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const paths = MethodChannel('plugins.flutter.io/path_provider');
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  late Directory temporary;
  late _RepositoryBackend repository;
  late ProviderContainer container;

  setUp(() async {
    SharedPreferences.setMockInitialValues({
      'store_registry_urls': jsonEncode([_registry]),
    });
    temporary = await Directory.systemTemp.createTemp('extension-backup-');
    messenger.setMockMethodCallHandler(paths, (_) async => temporary.path);
    repository = _RepositoryBackend();
    messenger.setMockMethodCallHandler(
      const MethodChannel('com.amwolfstein.sistrum/backend'),
      repository.handle,
    );
    container = ProviderContainer(
      overrides: [
        extensionProvider.overrideWith(_ReadyExtensions.new),
        settingsProvider.overrideWith(_Settings.new),
      ],
    );
  });
  tearDown(() async {
    container.dispose();
    messenger.setMockMethodCallHandler(
      const MethodChannel('com.amwolfstein.sistrum/backend'),
      null,
    );
    messenger.setMockMethodCallHandler(paths, null);
    await temporary.delete(recursive: true);
  });

  ExtensionNotifier notifier() => container.read(extensionProvider.notifier);

  for (final includeSecrets in [false, true]) {
    test(
      'repository fallback preserves secret filtering ($includeSecrets)',
      () async {
        repository.installed['example-one'] = _manifest('example-one');
        repository.settings['example-one'] = {
          'region': 'gb',
          'api_key': 'example-secret',
        };
        final data = await notifier().exportBackup(
          includeSecrets: includeSecrets,
        );
        final item = (data['items'] as List).single as Map;
        expect(item['settings'], {
          'region': 'gb',
          if (includeSecrets) 'api_key': 'example-secret',
        });
        expect(item['secrets_omitted'], includeSecrets ? null : true);
      },
    );
  }
}
