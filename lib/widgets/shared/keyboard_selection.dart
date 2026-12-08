import 'package:flutter/foundation.dart';
import 'package:material_ui/material_ui.dart';
import 'package:flutter/services.dart';
import 'package:mornye/utils/ordered_range_selection.dart';

/// How a pointer click changes a list selection.
enum SelectionClick {
  /// A plain click: the item becomes the whole selection.
  replace,

  /// Cmd-click on macOS, Ctrl-click elsewhere: adds or removes the item.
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

/// Applies a click on a row: a plain click runs [activate], as a tap
/// does on a phone, and Cmd/Ctrl-click or Shift-click runs [select] with the
/// click kind. The second click of a double click does nothing, so it never
/// activates the row twice. Returns the click kind, or null for a plain
/// click.
SelectionClick? handleRowClick(
  Object target, {
  required ValueChanged<SelectionClick> select,
  required VoidCallback activate,
}) {
  final kind = clickKind();
  if (kind == SelectionClick.replace) {
    if (!DoubleClickTracker.register(target)) activate();
    return null;
  }
  DoubleClickTracker.reset();
  select(kind);
  return kind;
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

/// An item that can open its context menu from the keyboard.
abstract interface class ContextMenuTarget {
  bool get mounted;

  void openContextMenuFromKeyboard();
}

/// Keyboard handling for a selectable list or grid.
///
/// A click anywhere inside takes keyboard focus for the list (the scope node
/// itself, so Space still toggles playback). While it has focus:
/// Cmd/Ctrl+A runs [onSelectAll], Escape runs [onClearSelection], Delete or
/// Backspace runs [onDelete], Enter runs [onActivate], and Shift+F10 or the
/// Menu key opens the context menu of the item clicked last. Text fields keep
/// their own keys. Phones and tablets get [child] unchanged.
class KeyboardListScope extends StatefulWidget {
  const KeyboardListScope({
    super.key,
    required this.child,
    this.onSelectAll,
    this.onClearSelection,
    this.onDelete,
    this.onActivate,
  });

  final Widget child;
  final VoidCallback? onSelectAll;

  /// Null while nothing is selected, so Escape falls through and closes the
  /// page.
  final VoidCallback? onClearSelection;

  /// Removes the selection; null where the list has no removal.
  final VoidCallback? onDelete;

  /// Plays or opens the selection anchor.
  final VoidCallback? onActivate;

  /// Records [target] as the item Shift+F10 opens a menu for.
  static void markCurrent(BuildContext context, ContextMenuTarget target) {}

  /// Lets [handler] answer Enter before [onActivate], for a list that marks
  /// a row without selecting it. It returns whether it played a row.
  static void markActivation(BuildContext context, bool Function() handler) {}

  /// Whether the list around [context] has focus in an active window, with
  /// no text field being edited. Null on phones, tablets and outside a scope.
  static ValueListenable<bool>? focusOf(BuildContext context) {
    return null;
  }

  @override
  State<KeyboardListScope> createState() => _KeyboardListScopeState();
}

class _KeyboardListScopeState extends State<KeyboardListScope> {
  final _node = FocusScopeNode(debugLabel: 'KeyboardListScope');
  final _focused = ValueNotifier(false);
  late final AppLifecycleListener _lifecycle;

  @override
  void initState() {
    super.initState();
    FocusManager.instance.addListener(_updateFocused);
    _lifecycle = AppLifecycleListener(onStateChange: (_) => _updateFocused());
  }

  @override
  void dispose() {
    FocusManager.instance.removeListener(_updateFocused);
    _lifecycle.dispose();
    _focused.dispose();
    _node.dispose();
    super.dispose();
  }

  void _updateFocused() {
    final lifecycle = WidgetsBinding.instance.lifecycleState;
    if (lifecycle != null && lifecycle != AppLifecycleState.resumed) {
      _focused.value = false;
      return;
    }
    if (_editingText) {
      _focused.value = false;
      return;
    }
    if (_node.hasFocus) {
      _focused.value = true;
      return;
    }
    // Focus that went back up, as when a field lets go, leaves the list. A
    // menu or dialog holds it only until it closes and gives it back.
    final primary = FocusManager.instance.primaryFocus;
    if (primary == null || _node.ancestors.contains(primary)) {
      _focused.value = false;
    }
  }

  bool get _editingText =>
      FocusManager.instance.primaryFocus?.context
          ?.findAncestorStateOfType<EditableTextState>() !=
      null;

  @override
  Widget build(BuildContext context) {
    return widget.child;
  }
}
