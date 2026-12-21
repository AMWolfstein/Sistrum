import 'package:flutter/services.dart';
import 'package:mornye/utils/ordered_range_selection.dart';

/// How a desktop click changes a list selection.
enum DesktopClick {
  /// A plain click: the item becomes the whole selection.
  replace,

  /// Cmd-click on macOS, Ctrl-click elsewhere: adds or removes the item.
  toggle,

  /// Shift-click: selects the range from the anchor to the item.
  extend,
}

/// Applies a desktop click of [kind] on [target] to [selected] and returns
/// the new range anchor. [orderedIds] lists the visible items in display
/// order. A Shift range replaces the selection and keeps [anchor], as in
/// Finder and Explorer.
T? applyDesktopClickTo<T>(
  Set<T> selected, {
  required T target,
  required DesktopClick kind,
  required List<T> orderedIds,
  required T? anchor,
}) {
  switch (kind) {
    case DesktopClick.replace:
      selected
        ..clear()
        ..add(target);
      return target;
    case DesktopClick.toggle:
      return toggleOrderedSelection(selected: selected, target: target);
    case DesktopClick.extend:
      selected.clear();
      addOrderedSelectionRange(
        selected: selected,
        visibleItems: orderedIds,
        target: target,
        anchor: anchor,
      );
      return anchor ?? target;
  }
}

/// Control selects with the keyboard on Android.
bool get desktopPrimaryModifierPressed =>
    HardwareKeyboard.instance.isControlPressed;

/// The selection change for a click made with the modifiers held right now.
DesktopClick desktopClickKind() {
  if (HardwareKeyboard.instance.isShiftPressed) return DesktopClick.extend;
  if (desktopPrimaryModifierPressed) return DesktopClick.toggle;
  return DesktopClick.replace;
}

/// Detects double clicks on rows that rebuild between the two clicks, which
/// would reset a per-widget recognizer.
abstract final class DesktopDoubleClick {
  /// The macOS default; Windows uses 500 ms as well.
  static const timeout = Duration(milliseconds: 500);

  static Object? _lastTarget;
  static DateTime? _lastAt;

  /// Records a plain click on [target] and returns true when it completes a
  /// double click on the same target.
  static bool register(Object target) {
    final now = DateTime.now();
    final last = _lastAt;
    final isDouble =
        _lastTarget == target &&
        last != null &&
        now.difference(last) <= timeout;
    _lastTarget = isDouble ? null : target;
    _lastAt = isDouble ? null : now;
    return isDouble;
  }

  /// Forgets the last click, so the next one starts a new sequence.
  static void reset() {
    _lastTarget = null;
    _lastAt = null;
  }
}

/// Applies a desktop click on a row that is marked before it plays: a plain
/// click runs [mark], the second click of a double click runs [activate],
/// and Cmd/Ctrl-click or Shift-click runs [select] with the click kind.
void handleDesktopRowMarkClick(
  Object target, {
  required ValueChanged<DesktopClick> select,
  required VoidCallback mark,
  required VoidCallback activate,
}) {
  final kind = desktopClickKind();
  if (kind != DesktopClick.replace) {
    DesktopDoubleClick.reset();
    select(kind);
  } else if (DesktopDoubleClick.register(target)) {
    activate();
  } else {
    mark();
  }
}
