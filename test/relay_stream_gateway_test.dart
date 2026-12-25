import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'package:flutter_test/flutter_test.dart';
import 'package:mornye/services/media_kind.dart';
import 'package:mornye/services/music_player_runtime.dart';
import 'package:mornye/services/playable_media.dart';
import 'package:mornye/services/playback_deck.dart';
import 'package:mornye/services/streaming/open_http.dart';
import 'package:mornye/services/streaming/relay_stream_gateway.dart';
import 'package:mornye/services/streaming/stream_playlist.dart';
import 'package:mornye/services/streaming/stream_relay.dart';
import 'package:mornye/services/streaming/stream_resolver.dart';

Future<List<int>> readAll(Stream<List<int>> body) => body
    .fold(<int>[], (bytes, chunk) => bytes..addAll(chunk))
    .timeout(const Duration(seconds: 10));

void main() {
  group('HLS through the relay', hlsRelayTests);
  group('the gateway', gatewayTests);
}

void gatewayTests() {
  late HttpServer server;
  late RelayStreamGateway gateway;
  late HttpClient client;
  final audio = [
    for (var i = 0; i < 250; i++) ...[0xFF, 0xF1, 0x50, 0x80, i, 1, 2, 3],
  ];
  final episode = List.generate(300, (i) => i % 256);
  final hosts = <String>[];

  Uri local(String path) => Uri.parse('http://127.0.0.1:${server.port}$path');

  setUp(() async {
    hosts.clear();
    server = await HttpServer.bind(InternetAddress.loopbackIPv4, 0);
    server.listen((request) async {
      final out = request.response;
      final host = request.headers.host ?? '';
      hosts.add('$host ${request.method} ${request.uri.path}');
      switch ((host, request.uri.path)) {
        case ('127.0.0.1', '/station.pls'):
          out.headers.set('content-type', 'audio/x-scpls');
          out.write(
            '[playlist]\nFile1=${local('/dead')}\n'
            'File2=${local('/stream')}\nTitle2=Test Stream\n',
          );
        case ('127.0.0.1', '/stream'):
          out.headers
            ..set('content-type', 'audio/aacp')
            ..set('icy-name', 'Test FM')
            ..set('icy-br', '128');
          out.add(audio);
        case ('127.0.0.1', '/page'):
          out.headers.set('content-type', 'text/html');
          out.write('<!DOCTYPE html><html><body>Listen</body></html>');
        case ('hls.example.com', '/hls/live.m3u8' || '/hls/unnamed'):
          out.headers.set('content-type', 'application/vnd.apple.mpegurl');
          out.write('#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\na.aac\n');
        case ('127.0.0.1', '/ep/redirect'):
          out
            ..statusCode = 302
            ..headers.set('location', 'https://cdn.example.com/ep.mp3');
        case ('cdn.example.com', '/ep.mp3'):
          out.contentLength = episode.length;
          if (request.method != 'HEAD') out.add(episode);
        case ('127.0.0.1', '/ep/plain.mp3'):
          if (request.method == 'HEAD') {
            out.statusCode = 405;
            break;
          }
          out.headers.set('content-type', 'audio/mpeg');
          if (request.headers.value('range') == 'bytes=0-0') {
            out
              ..statusCode = 206
              ..headers.set('content-range', 'bytes 0-0/${episode.length}')
              ..contentLength = 1;
            out.add(episode.sublist(0, 1));
          } else {
            out.contentLength = episode.length;
            out.add(episode);
          }
        default:
          out.statusCode = 404;
      }
      await out.close();
    });
    final http = OpenHttp(
      connector: (url, timeout) => url.host == '127.0.0.1'
          ? openHttpSocket(url, timeout)
          // Stands in for TLS: the loopback server answers for every host.
          : Socket.connect(InternetAddress.loopbackIPv4, server.port),
    );
    gateway = RelayStreamGateway(
      http: http,
      relay: StreamRelay(http: http, reconnectDelays: const []),
    );
    client = HttpClient();
  });

  tearDown(() async {
    client.close(force: true);
    await gateway.dispose();
    await server.close(force: true);
  });

  PlayableMedia media(MediaKind kind, String source) => PlayableMedia(
    id: '${kind.name}:test',
    source: source,
    title: 'Test',
    artist: 'Test',
    kind: kind,
    collectionId: '${kind.name}:collection',
  );

  Future<HttpClientResponse> fetch(String url) async =>
      (await client.getUrl(Uri.parse(url))).close();

  test('a station behind a playlist plays through the relay', () async {
    final url = await gateway.open(
      media(MediaKind.radio, local('/station.pls').toString()),
    );
    final relayed = Uri.parse(url);
    expect(relayed.host, '127.0.0.1');
    expect(relayed.port, isNot(server.port));
    expect(relayed.path, endsWith('/live.aac'));
    expect(gateway.live.value?.mediaId, 'radio:test');
    expect(gateway.live.value?.station, 'Test FM');

    final response = await fetch(url);
    expect(response.statusCode, 200);
    expect(response.headers.contentType?.mimeType, 'audio/aac');
    // No length, so this is what tells the FFaudio engine that its end is a
    // lost connection.
    expect(response.headers.value('icy-live'), '1');
    expect(await readAll(response), audio);
    expect(hosts, contains('127.0.0.1 GET /dead'));

    await gateway.close('radio:test');
    expect(gateway.live.value, isNull);
  });

  test('a station on https HLS goes to the engine as it is', () async {
    final engine = playbackFFaudioEngine.value;
    playbackFFaudioEngine.value = false;
    addTearDown(() => playbackFFaudioEngine.value = engine);
    final url = await gateway.open(
      media(MediaKind.radio, 'https://hls.example.com/hls/live.m3u8'),
    );
    expect(url, 'https://hls.example.com/hls/live.m3u8');
  });

  test('the FFaudio engine gets https addresses through the relay', () async {
    playbackFFaudioEngine.value = true;
    addTearDown(() => playbackFFaudioEngine.value = false);

    final station = Uri.parse(
      await gateway.open(
        media(MediaKind.radio, 'https://hls.example.com/hls/live.m3u8'),
      ),
    );
    expect((station.scheme, station.host), ('http', '127.0.0.1'));

    final episodeUrl = await gateway.open(
      media(MediaKind.episode, local('/ep/redirect').toString()),
    );
    expect(Uri.parse(episodeUrl).host, '127.0.0.1');
    final request = await client.getUrl(Uri.parse(episodeUrl));
    request.headers.set('range', 'bytes=100-');
    final response = await request.close();
    expect(response.statusCode, anyOf(200, 206));
    expect(await readAll(response), isNotEmpty);

    final file = await gateway.relay(
      'ffaudio:preview-player:0',
      Uri.parse('https://cdn.example.com/ep.mp3'),
    );
    expect((file.scheme, file.host), ('http', '127.0.0.1'));
    expect(await readAll(await fetch('$file')), episode);
  });

  test('the FFaudio engine gets an HLS episode or song as HLS', () async {
    playbackFFaudioEngine.value = true;
    addTearDown(() => playbackFFaudioEngine.value = false);
    const playlist = 'https://hls.example.com/hls/live.m3u8';

    for (final url in [
      await gateway.open(media(MediaKind.episode, playlist)),
      '${await gateway.relay('ffaudio:preview-player:0', Uri.parse(playlist))}',
      // Known by its answer, not by its address.
      '${await gateway.relay('unnamed', Uri.parse('https://hls.example.com/hls/unnamed'))}',
    ]) {
      final text = await utf8.decodeStream(await fetch(url));
      // The segment is named relative to the playlist: it must be rewritten.
      expect(Uri.parse(text.trim().split('\n').last).host, '127.0.0.1');
    }
  });

  test('a station link that leads to a web page fails typed', () async {
    await expectLater(
      gateway.open(media(MediaKind.radio, local('/page').toString())),
      throwsA(
        isA<StreamOpenException>().having(
          (error) => error.failure,
          'failure',
          StreamOpenFailure.notAudio,
        ),
      ),
    );
  });

  test('an http episode that redirects to https opens directly', () async {
    final url = await gateway.open(
      media(MediaKind.episode, local('/ep/redirect').toString()),
    );
    expect(url, 'https://cdn.example.com/ep.mp3');
    expect(hosts, contains('127.0.0.1 HEAD /ep/redirect'));
  });

  test('a plain http episode plays through a file session', () async {
    final url = await gateway.open(
      media(MediaKind.episode, local('/ep/plain.mp3').toString()),
    );
    final relayed = Uri.parse(url);
    expect(relayed.host, '127.0.0.1');
    expect(relayed.path, endsWith('/file.mp3'));
    // HEAD was refused, so the one-byte GET found the address.
    expect(hosts, contains('127.0.0.1 GET /ep/plain.mp3'));
    final response = await fetch(url);
    expect(response.statusCode, 200);
    expect(response.headers.contentLength, episode.length);
    expect(await readAll(response), episode);
  });

  test('songs, books and local sources pass unchanged', () async {
    expect(
      await gateway.open(media(MediaKind.song, local('/song.flac').toString())),
      local('/song.flac').toString(),
    );
    expect(
      await gateway.open(media(MediaKind.book, '/books/part1.m4b')),
      '/books/part1.m4b',
    );
    expect(
      await gateway.open(media(MediaKind.radio, '/not/a/stream')),
      '/not/a/stream',
    );
  });

  test('probes a direct stream with its icy headers', () async {
    final probe = await gateway.probe(local('/stream'));
    expect(probe, isA<AudioStreamProbe>());
    probe as AudioStreamProbe;
    expect(probe.contentType, 'audio/aac');
    expect(probe.name, 'Test FM');
    expect(probe.bitrate, 128);
  });

  test(
    'probes a playlist with its candidates and the first that answers',
    () async {
      final probe = await gateway.probe(local('/station.pls'));
      expect(probe, isA<PlaylistStreamProbe>());
      probe as PlaylistStreamProbe;
      expect(probe.format, StreamPlaylistFormat.pls);
      expect(probe.candidates.map((c) => c.url), [
        local('/dead'),
        local('/stream'),
      ]);
      expect(probe.candidates.last.title, 'Test Stream');
      final first = probe.first;
      expect(first, isA<AudioStreamProbe>());
      expect((first as AudioStreamProbe).url, local('/stream'));
    },
  );

  test('probes report failures typed', () async {
    final missing = await gateway.probe(local('/missing'));
    expect(missing, isA<FailedStreamProbe>());
    final error = (missing as FailedStreamProbe).error;
    expect(error.failure, StreamOpenFailure.unavailable);
    expect(error.statusCode, 404);

    final hls = await gateway.probe(
      Uri.parse('https://hls.example.com/hls/live.m3u8'),
    );
    expect(hls, isA<HlsStreamProbe>());

    final invalid = await gateway.probe(Uri.parse('ftp://example.com/a'));
    expect(
      (invalid as FailedStreamProbe).error.failure,
      StreamOpenFailure.invalidUrl,
    );
  });

  test('install makes one shared gateway the app one', () {
    final previous = PlaybackDependencies.appStreamGateway;
    addTearDown(() => PlaybackDependencies.appStreamGateway = previous);
    final installed = RelayStreamGateway.install();
    expect(PlaybackDependencies.appStreamGateway, same(installed));
    expect(RelayStreamGateway.install(), same(installed));
  });
}

/// HLS through the relay: long, live, unnamed, broken and hostile playlists.
void hlsRelayTests() {
  late HttpServer server;
  late StreamRelay relay;
  late HttpClient client;
  late Map<String, int> asked;
  late int window;
  final segment = List.generate(4000, (i) => i % 251);
  const hostile = [
    'file:///data/local/tmp/a.ts',
    'content://media/external/audio/1',
    'data:audio/aac;base64,AAAA',
    'concat:/a.ts|/b.ts',
    'subfile,,start,0,end,0,,:/a.ts',
    'crypto:/a.ts',
    'crypto+file:///a.ts',
    'pipe:0',
  ];

  Uri local(String path) => Uri.parse('http://127.0.0.1:${server.port}$path');

  String playlist(Iterable<String> entries, {bool ended = true}) => [
    '#EXTM3U',
    '#EXT-X-TARGETDURATION:2',
    for (final entry in entries) ...['#EXTINF:2,', entry],
    if (ended) '#EXT-X-ENDLIST',
    '',
  ].join('\n');

  setUp(() async {
    asked = {};
    window = 0;
    server = await HttpServer.bind(InternetAddress.loopbackIPv4, 0);
    server.listen((request) async {
      final path = request.uri.path;
      final count = asked[path] = (asked[path] ?? 0) + 1;
      final out = request.response;
      if (path == '/long.m3u8') {
        out.write(playlist([for (var i = 0; i < 5000; i++) 's$i.ts']));
      } else if (path == '/short.m3u8') {
        out.write(playlist([for (var i = 0; i < 20; i++) 's$i.ts']));
      } else if (path == '/master.m3u8') {
        out.write('#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\nlive.m3u8\n');
      } else if (path == '/live.m3u8') {
        final first = window++ * 3;
        out.write(
          playlist([
            for (var i = first; i < first + 3; i++) 's$i.ts',
          ], ended: false),
        );
      } else if (path == '/unnamed' || path == '/typed.mp3') {
        out.headers.set('content-type', 'application/octet-stream');
        out.write(playlist(['s0.ts']));
      } else if (path == '/moved.mp3') {
        out
          ..statusCode = 302
          ..headers.set('location', '/deep/unnamed');
      } else if (path == '/deep/unnamed') {
        out.write('\uFEFF${playlist(['s0.ts'])}');
      } else if (path == '/hostile.m3u8') {
        out.write(
          [
            playlist([...hostile, '/to-file']),
            for (final url in hostile) ...[
              '#EXT-X-KEY:METHOD=AES-128,URI="$url"',
              '#EXT-X-MAP:URI="$url"',
              '#EXT-X-STREAM-INF:BANDWIDTH=1',
              url,
            ],
          ].join('\n'),
        );
      } else if (path == '/to-file') {
        out
          ..statusCode = 302
          ..headers.set('location', 'file:///etc/hosts');
      } else if (path == '/shared.m3u8') {
        out.write(
          [
            '#EXTM3U',
            for (var i = 0; i < 10; i++) ...[
              '#EXT-X-STREAM-INF:BANDWIDTH=$i',
              'shared$i.m3u8',
            ],
          ].join('\n'),
        );
      } else if (path.startsWith('/shared')) {
        out.write(playlist([for (var i = 0; i < 10; i++) 's$i.ts']));
      } else if (path == '/refused.m3u8') {
        out.write(
          [
            '#EXTM3U',
            for (final name in ['big0', 'big1', 'big2', 'odd', 'short']) ...[
              '#EXT-X-STREAM-INF:BANDWIDTH=1',
              '$name.m3u8',
            ],
          ].join('\n'),
        );
      } else if (path.startsWith('/big')) {
        out.write(playlist([for (var i = 0; i < 40; i++) '$path$i.ts']));
      } else if (path == '/odd.m3u8') {
        // The last address cannot be decoded.
        out.write(playlist(['o0.ts', 'o1.ts', '%FF.ts']));
      } else if (path == '/drop.ts') {
        // No Accept-Ranges, and the first answer breaks off part way.
        final from = request.headers.value('range');
        final start = from == null
            ? 0
            : int.parse(from.split(RegExp('[=-]'))[1]);
        final socket = await out.detachSocket(writeHeaders: false);
        socket.write(
          'HTTP/1.1 ${start == 0 ? '200 OK' : '206 Partial Content'}\r\n'
          'Content-Length: ${segment.length - start}\r\n'
          '${start == 0 ? '' : 'Content-Range: bytes $start-${segment.length - 1}/${segment.length}\r\n'}'
          'Connection: close\r\n\r\n',
        );
        socket.add(segment.sublist(start, count == 1 ? 100 : segment.length));
        await socket.flush();
        socket.destroy();
        return;
      } else if (path == '/drop.m3u8') {
        out.write(playlist(['drop.ts']));
      } else if (path == '/cut.m3u8') {
        out.write(playlist(['once.bin', 'always.bin']));
      } else if (path == '/once.bin' || path == '/always.bin') {
        // No length: chunked, and broken off part way.
        if (path == '/always.bin' || count == 1) {
          final socket = await out.detachSocket(writeHeaders: false);
          socket.write(
            'HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n'
            '${segment.length.toRadixString(16)}\r\n',
          );
          socket.add(segment.sublist(0, 100));
          await socket.flush();
          socket.destroy();
          return;
        }
        out.add(segment);
      } else if (path.endsWith('.ts')) {
        out.add(utf8.encode(path));
      } else {
        out.statusCode = 404;
      }
      await out.close();
    });
    relay = StreamRelay();
    client = HttpClient();
  });

  tearDown(() async {
    client.close(force: true);
    await relay.dispose();
    await server.close(force: true);
  });

  Future<HttpClientResponse> get(Uri url) async =>
      (await client.getUrl(url)).close();

  Future<List<Uri>> entries(Uri url) async => [
    for (final line in (await utf8.decodeStream(await get(url))).split('\n'))
      if (line.startsWith('http://')) Uri.parse(line),
  ];

  Future<String> body(Uri url) async => utf8.decodeStream(await get(url));

  test('a long finite playlist keeps its first segment', () async {
    final all = await entries(await relay.openHls('long', local('/long.m3u8')));
    expect(all, hasLength(5000));
    expect(await body(all.first), '/s0.ts');
    expect(await body(all.last), '/s4999.ts');
  });

  test('a playlist over the bound is refused, not cut', () async {
    final small = StreamRelay(maxHlsResources: 8);
    addTearDown(small.dispose);
    final response = await get(
      await small.openHls('short', local('/short.m3u8')),
    );
    expect(response.statusCode, HttpStatus.requestEntityTooLarge);
  });

  test('a refused playlist leaves no addresses behind', () async {
    final small = StreamRelay(maxHlsResources: 32);
    addTearDown(small.dispose);
    final variants = await entries(
      await small.openHls('refused', local('/refused.m3u8')),
    );
    Future<int> held() async {
      var count = 0;
      for (var id = 0; id < 600; id++) {
        final response = await get(variants.first.resolve('$id.ts'));
        await response.drain<void>();
        if (response.statusCode != HttpStatus.notFound) count++;
      }
      return count;
    }

    for (final variant in variants.take(4)) {
      final response = await get(variant);
      await response.drain<void>();
      expect(response.statusCode, isNot(HttpStatus.notFound));
    }
    final segments = await entries(variants.last);
    expect(segments, hasLength(20));
    expect(await body(segments.last), '/s19.ts');
    // The master, its five variants and the 20 segments of the good one.
    expect(await held(), 26);
  });

  test('variants that share segments are bounded together', () async {
    final small = StreamRelay(maxHlsResources: 32);
    addTearDown(small.dispose);
    final variants = await entries(
      await small.openHls('shared', local('/shared.m3u8')),
    );
    expect(variants, hasLength(10));
    final statuses = <int>[];
    for (final variant in variants) {
      final response = await get(variant);
      await response.drain<void>();
      statuses.add(response.statusCode);
    }
    expect(statuses, [
      ...List.filled(5, HttpStatus.ok),
      ...List.filled(5, HttpStatus.requestEntityTooLarge),
    ]);
  });

  test('a cut segment reaches the engine as cut, and can be resumed', () async {
    final url = (await entries(
      await relay.openHls('drop', local('/drop.m3u8')),
    )).single;
    final first = await get(url);
    expect(first.headers.value('accept-ranges'), isNull);
    expect(first.contentLength, segment.length);
    final got = <int>[];
    await expectLater(first.forEach(got.addAll), throwsA(isA<HttpException>()));
    expect(got, segment.sublist(0, 100));
    final request = await client.getUrl(url);
    request.headers.set('range', 'bytes=100-');
    final rest = await request.close();
    expect(rest.statusCode, HttpStatus.partialContent);
    expect([
      for (final part in await rest.toList()) ...part,
    ], segment.sublist(100));
  });

  test('a live master keeps its variant past the bound', () async {
    final small = StreamRelay(maxHlsResources: 8);
    addTearDown(small.dispose);
    final variant = (await entries(
      await small.openHls('live', local('/master.m3u8')),
    )).single;
    var first = <Uri>[];
    var latest = <Uri>[];
    for (var i = 0; i < 6; i++) {
      latest = await entries(variant);
      expect(latest, hasLength(3), reason: 'refresh $i');
      if (i == 0) first = latest;
    }
    for (final (i, url) in latest.indexed) {
      expect(await body(url), '/s${15 + i}.ts');
    }
    // What has long left the window is forgotten.
    expect((await get(first.first)).statusCode, HttpStatus.notFound);
  });

  test('a response that is HLS is served as HLS, whatever its name', () async {
    for (final path in ['/unnamed', '/typed.mp3', '/moved.mp3']) {
      final url = await relay.openFile(path, local(path), detectHls: true);
      final request = await client.getUrl(url);
      request.headers.set('range', 'bytes=0-');
      final response = await request.close();
      expect(response.statusCode, 200);
      expect(
        response.headers.contentType?.mimeType,
        'application/vnd.apple.mpegurl',
      );
      final text = await utf8.decodeStream(response);
      final part = Uri.parse(
        text.split('\n').firstWhere((line) => line.startsWith('http://')),
      );
      expect(await body(part), endsWith('s0.ts'), reason: path);
      // A live playlist is read again at the same address.
      expect((await entries(url)).single, part);
    }
  });

  test('audio is not taken for a playlist', () async {
    final url = await relay.openFile('file', local('/s7.ts'), detectHls: true);
    expect(await body(url), '/s7.ts');
  });

  test('a segment without a length that breaks off is asked again', () async {
    final parts = await entries(await relay.openHls('cut', local('/cut.m3u8')));
    final healed = await get(parts.first);
    expect(healed.contentLength, segment.length);
    expect(await readAll(healed), segment);
    final broken = await get(parts.last);
    expect(broken.statusCode, HttpStatus.badGateway);
    expect(asked['/always.bin'], 2);
  });

  test('a hostile playlist gets nothing but web addresses served', () async {
    final url = await relay.openHls('hostile', local('/hostile.m3u8'));
    final served = await entries(url);
    // Only the web address that redirects to a file is taken over.
    expect(served, hasLength(1));
    expect((await get(served.single)).statusCode, HttpStatus.badGateway);
    for (var id = 2; id < 12; id++) {
      final other = url.replace(pathSegments: [url.pathSegments.first, '$id']);
      expect((await get(other)).statusCode, HttpStatus.notFound);
    }
  });
}
