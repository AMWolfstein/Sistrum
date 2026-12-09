import 'dart:async';

import 'package:material_ui/material_ui.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:sistrum/l10n/l10n.dart';
import 'package:sistrum/providers/extension_provider.dart';
import 'package:sistrum/services/extension_storage_service.dart';
import 'package:sistrum/widgets/settings_group.dart';

final extensionStorageRecoveryNoticeProvider = FutureProvider.autoDispose<bool>(
  (ref) => ExtensionStorageService.hasRecoveryNotice(),
);

/// Says once that extension settings and sign-ins were set aside with their
/// lost key. Leaving the page counts as having read it.
class ExtensionStorageRecoveryNotice extends ConsumerStatefulWidget {
  const ExtensionStorageRecoveryNotice({super.key});

  @override
  ConsumerState<ExtensionStorageRecoveryNotice> createState() =>
      _ExtensionStorageRecoveryNoticeState();
}

class _ExtensionStorageRecoveryNoticeState
    extends ConsumerState<ExtensionStorageRecoveryNotice> {
  bool _shown = false;

  @override
  void dispose() {
    if (_shown) unawaited(ExtensionStorageService.dismissRecoveryNotice());
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    // Startup may still be setting the data aside.
    ref.listen(extensionProvider.select((state) => state.isInitialized), (
      _,
      _,
    ) {
      ref.invalidate(extensionStorageRecoveryNoticeProvider);
    });
    if (ref.watch(extensionStorageRecoveryNoticeProvider).value != true) {
      return const SizedBox.shrink();
    }
    _shown = true;
    return SettingsGroup(
      children: [
        SettingsItem(
          icon: Icons.info_outline,
          title: context.l10n.extensionsStorageRecoveredTitle,
          subtitle: context.l10n.extensionsStorageRecoveredMessage,
          showDivider: false,
        ),
      ],
    );
  }
}
