import 'dart:convert';

import 'package:shared_preferences/shared_preferences.dart';

/// The pairing store the removed Link feature wrote in shared preferences.
const legacyLinkServersKey = 'link_client_servers';

/// `network://` host of a phone the removed Link feature paired:
/// `link-phone-` and the first 16 lowercase hex characters of the SHA-256 of
/// its device id, as b757dc3 wrote them.
final _legacyLinkPhoneHost = RegExp(r'^link-phone-[0-9a-f]{16}$');

/// Whether [host] is a paired phone's source id from the removed Link
/// feature.
bool isLegacyLinkPhoneHost(String host) => _legacyLinkPhoneHost.hasMatch(host);

/// The result of reading the removed Link feature's pairing store.
///
/// [known] is false when the store could not be read, which is different
/// from [connectionIds] being empty: callers must not cache a list derived
/// from an unknown result, and must not delete a legacy song while it is
/// unknown.
class LegacyLinkCompat {
  const LegacyLinkCompat.known(this.connectionIds) : known = true;
  const LegacyLinkCompat.unknown() : connectionIds = const {}, known = false;

  final Set<String> connectionIds;
  final bool known;
}

/// Connection ids of desktops paired through the removed Link feature.
///
/// The records stay where they are; Network Storage treats their connections
/// as inactive so they are not offered or edited again, while their songs are
/// never mistaken for orphans and deleted.
Future<LegacyLinkCompat> readLegacyLinkCompat() async {
  try {
    final preferences = await SharedPreferences.getInstance();
    final raw = preferences.getString(legacyLinkServersKey);
    if (raw == null) return const LegacyLinkCompat.known({});
    final decoded = jsonDecode(raw);
    if (decoded is! List) return const LegacyLinkCompat.unknown();
    return LegacyLinkCompat.known({
      for (final row in decoded)
        if (row is Map && row['connectionId'] is String)
          row['connectionId'] as String,
    });
  } on Object {
    return const LegacyLinkCompat.unknown();
  }
}
