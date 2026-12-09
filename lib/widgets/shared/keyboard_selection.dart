import 'package:flutter/services.dart';
import 'package:sistrum/utils/ordered_range_selection.dart';

/// How a pointer click changes a list selection.
enum SelectionClick {
  /// A plain click: the item becomes the whole selection.
  replace,

  /// Ctrl-click: adds or removes the item.
  toggle,

  /// Shift-click: selects the range from the anchor to the item.
  extend,
}

/// Applies a click of [kind] on [target] to [selected] and returns
/// the new range anchor. [orderedIds] lists the visible items in display
/// order. A Shift range replaces the selection and keeps [anchor], as in
/// Finder and Explorer.
T? applySelectionClickTo<T>(
  Set<T> selected, {
  required T target,
  required SelectionClick kind,
  required List<T> orderedIds,
  required T? anchor,
}) {
  switch (kind) {
    case SelectionClick.replace:
      selected
        ..clear()
        ..add(target);
      return target;
    case SelectionClick.toggle:
      return toggleOrderedSelection(selected: selected, target: target);
    case SelectionClick.extend:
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
bool get primaryModifierPressed => HardwareKeyboard.instance.isControlPressed;

/// The selection change for a click made with the modifiers held right now.
SelectionClick clickKind() {
  if (HardwareKeyboard.instance.isShiftPressed) return SelectionClick.extend;
  if (primaryModifierPressed) return SelectionClick.toggle;
  return SelectionClick.replace;
}

/// Detects double clicks on rows that rebuild between the two clicks, which
/// would reset a per-widget recognizer.
abstract final class DoubleClickTracker {
  /// The double-click timeout.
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

/// Applies a click on a row that is marked before it plays: a plain
/// click runs [mark], the second click of a double click runs [activate],
/// and Cmd/Ctrl-click or Shift-click runs [select] with the click kind.
void handleRowMarkClick(
  Object target, {
  required ValueChanged<SelectionClick> select,
  required VoidCallback mark,
  required VoidCallback activate,
}) {
  final kind = clickKind();
  if (kind != SelectionClick.replace) {
    DoubleClickTracker.reset();
    select(kind);
  } else if (DoubleClickTracker.register(target)) {
    activate();
  } else {
    mark();
  }
}
