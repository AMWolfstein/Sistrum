import 'package:material_ui/material_ui.dart';
import 'package:sistrum/providers/radio_provider.dart';
import 'package:sistrum/utils/nav_bar_inset.dart';
import 'package:sistrum/widgets/app_sliver_header.dart';
import 'package:sistrum/widgets/radio/radio_paged_stations.dart';

/// The directory stations of one genre, country or popular list, loaded a
/// page at a time as the list scrolls.
class RadioStationListScreen extends StatelessWidget {
  const RadioStationListScreen({
    super.key,
    required this.title,
    required this.query,
  });

  final String title;
  final RadioStationQuery query;

  @override
  Widget build(BuildContext context) => Scaffold(
    body: CustomScrollView(
      slivers: [
        AppSliverHeader.page(title: title),
        RadioPagedStations(query: query),
        const NavBarSliverSpacer(),
      ],
    ),
  );
}
