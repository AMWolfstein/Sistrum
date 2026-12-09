import 'package:flutter/foundation.dart';
import 'package:flutter/widgets.dart';

enum ShellTab { home, library, radio, repository, settings, search }

/// Whether Settings is a destination. Sistrum always lists it, Material
/// phones while Radio leaves the bar room, Sistrum phones never.
bool shellSettingsIsTab({required bool sistrum, required bool showRadio}) =>
    (!sistrum && !showRadio);

/// The destinations in order: Home, Library, Radio when switched on, the
/// Store when shown, Search, then Settings where it is a destination.
List<ShellTab> shellTabOrder({
  required bool showRadio,
  required bool showStore,
  required bool settingsTab,
}) => [
  ShellTab.home,
  ShellTab.library,
  if (showRadio) ShellTab.radio,
  if (showStore) ShellTab.repository,
  ShellTab.search,
  if (settingsTab) ShellTab.settings,
];

class ShellNavigationService {
  static final searchRequests = ValueNotifier<int>(0);
  static final chromeBrightness = ValueNotifier<Brightness?>(null);
  static final chromeSurface = ValueNotifier<Color?>(null);

  /// The artwork of the visible page's hero, which the sidebar shows
  /// blurred under its tint.
  static final chromeBackdrop = ValueNotifier<String?>(null);

  static final _visiblePages = <GlobalKey<NavigatorState>, Route<dynamic>?>{};
  static final _chromeScopes =
      <
        Object,
        ({
          ModalRoute<dynamic> route,
          Brightness brightness,
          Color? surface,
          String? backdrop,
        })
      >{};
  static bool _chromeUpdateScheduled = false;
  static int _searchGeneration = 0;

  static void setChromeBrightness({
    required Object owner,
    required ModalRoute<dynamic> route,
    required Brightness brightness,
    Color? surface,
    String? backdrop,
  }) {
    final scope = (
      route: route,
      brightness: brightness,
      surface: surface,
      backdrop: backdrop,
    );
    if (_chromeScopes[owner] == scope) return;
    _chromeScopes[owner] = scope;
    _scheduleChromeUpdate();
  }

  static void clearChromeBrightness(Object owner) {
    _chromeScopes.remove(owner);
    _scheduleChromeUpdate();
  }

  static void _scheduleChromeUpdate() {
    if (_chromeUpdateScheduled) return;
    _chromeUpdateScheduled = true;
    WidgetsBinding.instance.addPostFrameCallback((_) {
      _chromeUpdateScheduled = false;
      final activePage = _visiblePages[_activeTabNavigatorKey()];
      Brightness? brightness;
      Color? surface;
      String? backdrop;
      for (final scope in _chromeScopes.values) {
        if (identical(scope.route, activePage)) {
          brightness = scope.brightness;
          surface = scope.surface;
          backdrop = scope.backdrop;
        }
      }
      chromeBrightness.value = brightness;
      chromeSurface.value = surface;
      chromeBackdrop.value = backdrop;
    });
    WidgetsBinding.instance.ensureVisualUpdate();
  }

  /// Opens Search at its field. A [query] fills the field and runs it there.
  static void requestSearch({String? query}) {
    if (!requestTab(ShellTab.search)) return;
    final generation = ++_searchGeneration;
    _pendingSearchQuery = query?.trim();
    final owner = _tabSelectionOwner;
    // PageView creates Search lazily. Deliver the request after its navigator
    // and focus listener mount, rather than losing the first tap on another tab.
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (generation != _searchGeneration ||
          !identical(owner, _tabSelectionOwner) ||
          _tabAtCurrentIndex() != ShellTab.search) {
        return;
      }
      searchTabNavigatorKey.currentState?.popUntil((route) => route.isFirst);
      searchRequests.value++;
      // Search scrolls to its field and requests focus after layout.
      // Scheduling that frame avoids waiting for another tap to wake it up.
      WidgetsBinding.instance.ensureVisualUpdate();
    });
    WidgetsBinding.instance.ensureVisualUpdate();
  }

  static String? _pendingSearchQuery;

  /// The query of the last [requestSearch], given to Search once.
  static String? takePendingSearchQuery() {
    final query = _pendingSearchQuery;
    _pendingSearchQuery = null;
    return query == null || query.isEmpty ? null : query;
  }

  static final GlobalKey<NavigatorState> homeTabNavigatorKey =
      GlobalKey<NavigatorState>();
  static final GlobalKey<NavigatorState> libraryTabNavigatorKey =
      GlobalKey<NavigatorState>();
  static final GlobalKey<NavigatorState> radioTabNavigatorKey =
      GlobalKey<NavigatorState>();
  static final GlobalKey<NavigatorState> repoTabNavigatorKey =
      GlobalKey<NavigatorState>();
  static final GlobalKey<NavigatorState> searchTabNavigatorKey =
      GlobalKey<NavigatorState>();

  static int _currentTabIndex = 0;
  static List<ShellTab> _tabs = const [
    ShellTab.home,
    ShellTab.library,
    ShellTab.search,
  ];
  static Object? _tabSelectionOwner;
  static ValueChanged<ShellTab>? _tabSelectionHandler;

  static void registerTabSelectionHandler({
    required Object owner,
    required ValueChanged<ShellTab> handler,
  }) {
    _tabSelectionOwner = owner;
    _tabSelectionHandler = handler;
  }

  static void unregisterTabSelectionHandler(Object owner) {
    if (!identical(_tabSelectionOwner, owner)) return;
    _tabSelectionOwner = null;
    _tabSelectionHandler = null;
  }

  static bool requestTab(ShellTab tab) {
    final handler = _tabSelectionHandler;
    if (handler == null) return false;
    handler(tab);
    return true;
  }

  /// Records the shell's destination: [currentTabIndex] in [tabs], the order
  /// [shellTabOrder] gave.
  static void syncState({
    required int currentTabIndex,
    required List<ShellTab> tabs,
  }) {
    if (_currentTabIndex == currentTabIndex && listEquals(_tabs, tabs)) {
      return;
    }
    _currentTabIndex = currentTabIndex;
    _tabs = List.unmodifiable(tabs);
    _scheduleChromeUpdate();
  }

  static GlobalKey<NavigatorState>? _activeTabNavigatorKey() =>
      switch (_tabAtCurrentIndex()) {
        ShellTab.home => homeTabNavigatorKey,
        ShellTab.library => libraryTabNavigatorKey,
        ShellTab.radio => radioTabNavigatorKey,
        ShellTab.repository => repoTabNavigatorKey,
        ShellTab.search => searchTabNavigatorKey,
        ShellTab.settings => null,
      };

  static NavigatorState? activeTabNavigator() =>
      _activeTabNavigatorKey()?.currentState;

  /// Settings is the one destination that may sit past the bar's tabs.
  static ShellTab _tabAtCurrentIndex() => _currentTabIndex < _tabs.length
      ? _tabs[_currentTabIndex]
      : ShellTab.settings;
}

/// Track the top page in each tab. Dialogs keep the underlying page's contrast;
/// a pushed album, another tab, or a back gesture restores its own appearance.
class ShellChromeObserver extends NavigatorObserver {
  ShellChromeObserver(this.navigatorKey);

  final GlobalKey<NavigatorState> navigatorKey;
  final _routes = <Route<dynamic>>[];

  void _update() {
    Route<dynamic>? page;
    for (final route in _routes.reversed) {
      if (route is PageRoute<dynamic>) {
        page = route;
        break;
      }
    }
    ShellNavigationService._visiblePages[navigatorKey] = page;
    ShellNavigationService._scheduleChromeUpdate();
  }

  @override
  void didPush(Route<dynamic> route, Route<dynamic>? previousRoute) {
    _routes.add(route);
    _update();
  }

  @override
  void didPop(Route<dynamic> route, Route<dynamic>? previousRoute) {
    _routes.remove(route);
    _update();
  }

  @override
  void didRemove(Route<dynamic> route, Route<dynamic>? previousRoute) {
    _routes.remove(route);
    _update();
  }

  @override
  void didReplace({Route<dynamic>? newRoute, Route<dynamic>? oldRoute}) {
    final index = oldRoute == null ? -1 : _routes.indexOf(oldRoute);
    if (index >= 0) {
      if (newRoute == null) {
        _routes.removeAt(index);
      } else {
        _routes[index] = newRoute;
      }
    }
    _update();
  }

  void detach() {
    _routes.clear();
    ShellNavigationService._visiblePages.remove(navigatorKey);
    ShellNavigationService._scheduleChromeUpdate();
  }
}
