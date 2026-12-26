import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:math';

import 'package:flutter_test/flutter_test.dart';
import 'package:mornye/services/stream_gateway.dart';
import 'package:mornye/services/streaming/stream_relay.dart';
import 'package:mornye/services/streaming/stream_resolver.dart';

typedef _Answer = Future<void> Function(Socket socket, Future<void> gone);

/// A raw upstream: [onConnection] gets the socket, the request head, the
/// connection count and a future that completes when the peer goes away.
Future<ServerSocket> upstream(
  FutureOr<void> Function(
    Socket socket,
    String request,
    int index,
    Future<void> gone,
  )
  onConnection,
) async {
  final server = await ServerSocket.bind(InternetAddress.loopbackIPv4, 0);
  var count = 0;
  server.listen((socket) {
    final buffer = <int>[];
    final gone = Completer<void>();
    var answered = false;
    void left() {
      if (!gone.isCompleted) gone.complete();
    }

    socket.done.then<void>((_) => left(), onError: (Object _) => left());
    socket.listen(
      (data) {
        if (answered) return;
        buffer.addAll(data);
        final text = latin1.decode(buffer);
        if (!text.contains('\r\n\r\n')) return;
        answered = true;
        final index = count++;
        unawaited(
          Future.sync(
            () => onConnection(socket, text, index, gone.future),
          ).catchError((Object _) {}),
        );
      },
      onDone: left,
      onError: (Object _) => left(),
    );
  });
  return server;
}

Uri local(int port, String path) => Uri.parse('http://127.0.0.1:$port$path');

/// Reads [stream] until [count] bytes or its end, then cancels it.
Future<List<int>> take(Stream<List<int>> stream, int count) async {
  final out = <int>[];
  final done = Completer<void>();
  final subscription = stream.listen(
    (data) {
      out.addAll(data);
      if (out.length >= count && !done.isCompleted) done.complete();
    },
    onDone: () {
      if (!done.isCompleted) done.complete();
    },
    onError: (Object _) {
      if (!done.isCompleted) done.complete();
    },
  );
  await done.future.timeout(const Duration(seconds: 10));
  await subscription.cancel();
  return out;
}

List<int> icyBlock(String text) {
  final bytes = utf8.encode(text);
  final length = (bytes.length + 15) ~/ 16;
  return [length, ...bytes, ...List.filled(length * 16 - bytes.length, 0)];
}

void main() {
  late StreamRelay relay;
  late HttpClient client;
  final closers = <Future<void> Function()>[];
  late Future<void> Function() closeSegment;

  setUp(() {
    relay = StreamRelay(
      reconnectDelays: const [
        Duration(milliseconds: 20),
        Duration(milliseconds: 20),
      ],
    );
    client = HttpClient();
  });

  tearDown(() async {
    client.close(force: true);
    await relay.dispose();
    for (final close in closers.reversed) {
      await close();
    }
    closers.clear();
  });

  Future<ServerSocket> raw(
    FutureOr<void> Function(
      Socket socket,
      String request,
      int index,
      Future<void> gone,
    )
    onConnection,
  ) async {
    final sockets = <Socket>[];
    final server = await upstream((socket, request, index, gone) {
      sockets.add(socket);
      return onConnection(socket, request, index, gone);
    });
    closers.add(() async {
      for (final socket in sockets) {
        socket.destroy();
      }
      await server.close();
    });
    return server;
  }

  Future<HttpServer> serve(
    void Function(HttpRequest request, HttpResponse out) handle,
  ) async {
    final server = await HttpServer.bind(InternetAddress.loopbackIPv4, 0);
    server.listen((request) async {
      handle(request, request.response);
      await request.response.close();
    });
    closers.add(() => server.close(force: true));
    return server;
  }

  ResolvedStream stream(int port, {String contentType = 'audio/mpeg'}) =>
      ResolvedStream(
        url: local(port, '/live'),
        finalUrl: local(port, '/live'),
        contentType: contentType,
      );

  Future<HttpClientResponse> fetch(
    Uri url, {
    String method = 'GET',
    Map<String, String> headers = const {},
  }) async {
    final request = await client.openUrl(method, url);
    headers.forEach(request.headers.set);
    return request.close();
  }

  test('serves exactly the audio and publishes the stream title', () async {
    final audio = List.generate(24, (i) => i + 1);
    String? icyRequest;
    final server = await raw((socket, request, index, gone) async {
      icyRequest = request;
      socket.add(
        latin1.encode(
          'ICY 200 OK\r\nicy-metaint: 8\r\nicy-name: Test FM\r\n'
          'content-type: audio/aacp\r\n\r\n',
        ),
      );
      socket.add([
        ...audio.sublist(0, 8),
        ...icyBlock("StreamTitle='One - First';"),
        ...audio.sublist(8, 16),
        0,
        ...audio.sublist(16, 24),
        ...icyBlock("StreamTitle='Two - Second';"),
      ]);
      await socket.flush();
      await gone;
    });
    final url = await relay.openLive(
      'radio:test',
      stream(server.port, contentType: 'audio/aac'),
    );
    expect(url.host, '127.0.0.1');
    expect(url.path, endsWith('/live.aac'));
    expect(relay.live.value, const LiveStreamInfo(mediaId: 'radio:test'));

    final titles = <String?>[];
    void listener() => titles.add(relay.live.value?.title);
    relay.live.addListener(listener);
    addTearDown(() => relay.live.removeListener(listener));

    final response = await fetch(url);
    expect(response.statusCode, 200);
    expect(response.headers.contentType?.mimeType, 'audio/aac');
    expect(response.headers.value('content-length'), isNull);
    expect(response.headers.chunkedTransferEncoding, isFalse);
    expect(await take(response, audio.length), audio);
    expect(icyRequest, contains('Icy-MetaData: 1\r\n'));
    await Future<void>.delayed(const Duration(milliseconds: 50));
    expect(
      relay.live.value,
      const LiveStreamInfo(
        mediaId: 'radio:test',
        title: 'Two - Second',
        station: 'Test FM',
      ),
    );
    expect(titles, contains('One - First'));
  });

  test('reconnects when the upstream drops mid-stream', () async {
    final first = List.generate(100, (i) => i);
    final second = List.generate(100, (i) => 200 - i);
    var connections = 0;
    final server = await raw((socket, request, index, gone) async {
      connections++;
      socket.add(
        latin1.encode('HTTP/1.0 200 OK\r\ncontent-type: audio/mpeg\r\n\r\n'),
      );
      socket.add(index == 0 ? first : second);
      await socket.flush();
      if (index == 0) {
        await socket.close();
      } else {
        await gone;
      }
    });
    final url = await relay.openLive('radio:drop', stream(server.port));
    final response = await fetch(url);
    expect(response.statusCode, 200);
    expect(await take(response, 200), [...first, ...second]);
    expect(connections, 2);
  });

  test('ends the response when reconnecting keeps failing', () async {
    var connections = 0;
    final server = await raw((socket, request, index, gone) async {
      connections++;
      socket.add(latin1.encode('HTTP/1.0 200 OK\r\n\r\n'));
      socket.add([index]);
      await socket.flush();
      await socket.close();
    });
    final url = await relay.openLive('radio:flaky', stream(server.port));
    final response = await fetch(url);
    final body = await take(response, 1000);
    expect(body, [0, 1, 2]);
    expect(connections, 3);
  });

  test('closes the upstream as soon as the engine goes away', () async {
    final upstreamGone = Completer<void>();
    var connections = 0;
    final server = await raw((socket, request, index, gone) async {
      connections++;
      socket.add(
        latin1.encode('HTTP/1.0 200 OK\r\ncontent-type: audio/mpeg\r\n\r\n'),
      );
      final timer = Timer.periodic(const Duration(milliseconds: 10), (_) {
        try {
          socket.add(List.filled(512, 7));
        } catch (_) {}
      });
      await gone;
      timer.cancel();
      upstreamGone.complete();
    });
    final url = await relay.openLive('radio:leave', stream(server.port));
    final response = await fetch(url);
    expect(await take(response, 2048), hasLength(greaterThanOrEqualTo(2048)));
    client.close(force: true);
    await upstreamGone.future.timeout(const Duration(seconds: 5));
    await Future<void>.delayed(const Duration(milliseconds: 200));
    expect(connections, 1);
  });

  test('each request on a session gets its own upstream', () async {
    var connections = 0;
    final server = await raw((socket, request, index, gone) async {
      connections++;
      socket.add(latin1.encode('HTTP/1.0 200 OK\r\n\r\n'));
      socket.add(List.filled(64, index));
      await socket.flush();
      await gone;
    });
    final url = await relay.openLive('radio:twice', stream(server.port));
    expect(StreamRelay.isLiveAddress(url.toString()), isTrue);
    final probe = await take(await fetch(url), 64);
    final play = await take(await fetch(url), 64);
    expect(probe, List.filled(64, 0));
    expect(play, List.filled(64, 1));
    expect(connections, 2);
  });

  group('file session', () {
    final data = List.generate(100, (i) => i);

    Future<HttpServer> fileServer() => serve((request, out) {
      out.headers
        ..set('accept-ranges', 'bytes')
        ..set('content-type', 'audio/mpeg');
      final range = RegExp(
        r'bytes=(\d+)-(\d*)',
      ).firstMatch(request.headers.value('range') ?? '');
      if (range == null) {
        out.contentLength = data.length;
        if (request.method != 'HEAD') out.add(data);
        return;
      }
      final start = int.parse(range.group(1)!);
      final end = range.group(2)!.isEmpty
          ? data.length - 1
          : int.parse(range.group(2)!);
      if (start >= data.length) {
        out
          ..statusCode = 416
          ..headers.set('content-range', 'bytes */${data.length}');
        return;
      }
      out
        ..statusCode = 206
        ..headers.set('content-range', 'bytes $start-$end/${data.length}')
        ..contentLength = end - start + 1;
      out.add(data.sublist(start, end + 1));
    });

    test('passes a range through with 206 and its headers', () async {
      final server = await fileServer();
      final url = await relay.openFile(
        'episode:a:b',
        local(server.port, '/show/episode.mp3'),
      );
      expect(url.path, endsWith('/file.mp3'));
      expect(StreamRelay.isLiveAddress(url.toString()), isFalse);
      final response = await fetch(url, headers: {'range': 'bytes=10-19'});
      expect(response.statusCode, 206);
      expect(response.headers.value('content-range'), 'bytes 10-19/100');
      expect(response.headers.value('accept-ranges'), 'bytes');
      expect(response.headers.contentLength, 10);
      expect(response.headers.contentType?.mimeType, 'audio/mpeg');
      expect(await take(response, 100), data.sublist(10, 20));
    });

    test('closes the upstream when the engine drops a range', () async {
      final upstreamGone = Completer<void>();
      final server = await raw((socket, request, index, gone) async {
        socket.add(
          latin1.encode(
            'HTTP/1.1 200 OK\r\nContent-Length: 100000000\r\n'
            'Accept-Ranges: bytes\r\n\r\n',
          ),
        );
        final timer = Timer.periodic(const Duration(milliseconds: 10), (_) {
          try {
            socket.add(List.filled(1024, 9));
          } catch (_) {}
        });
        await gone;
        timer.cancel();
        upstreamGone.complete();
      });
      final url = await relay.openFile(
        'episode:a:d',
        local(server.port, '/long.mp3'),
      );
      final response = await fetch(url);
      expect(response.headers.contentLength, 100000000);
      expect(await take(response, 4096), hasLength(greaterThanOrEqualTo(4096)));
      client.close(force: true);
      await upstreamGone.future.timeout(const Duration(seconds: 5));
    });

    test('mirrors a whole answer, HEAD and 416', () async {
      final server = await fileServer();
      final url = await relay.openFile(
        'episode:a:c',
        local(server.port, '/episode.mp3'),
      );
      final whole = await fetch(url);
      expect(whole.statusCode, 200);
      expect(whole.headers.contentLength, 100);
      expect(await take(whole, 1000), data);

      final head = await fetch(url, method: 'HEAD');
      expect(head.statusCode, 200);
      expect(head.headers.contentLength, 100);
      expect(await take(head, 1000), isEmpty);

      final beyond = await fetch(url, headers: {'range': 'bytes=200-'});
      expect(beyond.statusCode, 416);
      expect(beyond.headers.value('content-range'), 'bytes */100');
      await take(beyond, 1000);
    });
  });

  test('refuses an unknown token and a closed session', () async {
    final server = await raw((socket, request, index, gone) async {
      socket.add(latin1.encode('HTTP/1.0 200 OK\r\n\r\n'));
      await socket.close();
    });
    final url = await relay.openLive('radio:gone', stream(server.port));
    final unknown = await fetch(
      url.replace(path: '/00112233445566778899aabbccddeeff/live.mp3'),
    );
    expect(unknown.statusCode, 404);
    await take(unknown, 100);
    final bare = await fetch(url.replace(path: '/'));
    expect(bare.statusCode, 404);
    await take(bare, 100);

    await relay.close('radio:gone');
    expect(relay.live.value, isNull);
    final closed = await fetch(url);
    expect(closed.statusCode, 404);
    await take(closed, 100);
  });

  test('answers 502 when the upstream never answers with audio', () async {
    final server = await raw((socket, request, index, gone) async {
      socket.add(
        latin1.encode('HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n'),
      );
      await socket.close();
    });
    final url = await relay.openLive('radio:missing', stream(server.port));
    final response = await fetch(url);
    expect(response.statusCode, 502);
    await take(response, 100);
  });

  test('serves an http HLS stream with every address rewritten', () async {
    final segment = List.generate(50, (i) => 255 - i);
    final server = await serve((request, out) {
      switch (request.uri.path) {
        case '/hls/master.m3u8':
          out.headers.set('content-type', 'application/vnd.apple.mpegurl');
          out.write(
            '#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=64000\nlow/index.m3u8\n',
          );
        case '/hls/low/index.m3u8':
          out.headers.set('content-type', 'application/vnd.apple.mpegurl');
          out.write(
            '#EXTM3U\n#EXT-X-TARGETDURATION:4\n'
            '#EXT-X-KEY:METHOD=AES-128,URI="key.bin"\n'
            '#EXTINF:4,\nseg1.ts\n'
            '#EXTINF:4,\nhttp://other.example.com/seg2.ts\n',
          );
        case '/hls/low/seg1.ts':
          out.headers.set('content-type', 'video/mp2t');
          out.add(segment);
        default:
          out.statusCode = 404;
      }
    });
    final root = await relay.openHls(
      'radio:hls',
      local(server.port, '/hls/master.m3u8'),
    );
    final prefix =
        '${root.scheme}://${root.authority}/${root.pathSegments.first}/';
    final master = await fetch(root);
    expect(
      master.headers.contentType?.mimeType,
      'application/vnd.apple.mpegurl',
    );
    final masterText = utf8.decode(await take(master, 1 << 16));
    final variant = masterText
        .split('\n')
        .firstWhere((line) => line.startsWith('http'));
    expect(variant, startsWith(prefix));
    expect(variant, endsWith('.m3u8'));

    final media = utf8.decode(
      await take(await fetch(Uri.parse(variant)), 1 << 16),
    );
    final lines = media.split('\n');
    final entries = lines.where((line) => line.startsWith('http')).toList();
    expect(entries, hasLength(2));
    expect(entries.every((line) => line.startsWith(prefix)), isTrue);
    expect(entries.every((line) => line.endsWith('.ts')), isTrue);
    final key = lines.firstWhere((line) => line.startsWith('#EXT-X-KEY'));
    expect(key, contains('URI="$prefix'));
    expect(media, isNot(contains('other.example.com')));

    final served = await fetch(Uri.parse(entries.first));
    expect(served.statusCode, 200);
    expect(await take(served, 1000), segment);
  });

  group('a segment without a stated length', () {
    final first = List.filled(100, 1);
    final rest = List.filled(100, 2);

    /// A playlist of one chunked segment, sent in two halves; [second] says
    /// when the other half follows, or breaks the segment off with false.
    Future<Uri> segment(
      StreamRelay relay,
      Future<bool> Function() second, {
      bool? hold,
      void Function()? asked,
    }) async {
      final server = await raw((socket, request, index, gone) async {
        if (request.startsWith('GET /list.m3u8')) {
          const playlist = '#EXTM3U\n#EXTINF:4,\nseg.ts\n';
          socket.write(
            'HTTP/1.1 200 OK\r\nContent-Length: ${playlist.length}\r\n'
            'Connection: close\r\n\r\n$playlist',
          );
        } else {
          asked?.call();
          void chunk(List<int> bytes) {
            socket.write('${bytes.length.toRadixString(16)}\r\n');
            socket.add(bytes);
            socket.write('\r\n');
          }

          socket.write('HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n');
          chunk(first);
          await socket.flush();
          if (!await second()) return socket.destroy();
          chunk(rest);
          socket.write('0\r\n\r\n');
        }
        await socket.close();
      });
      final url = local(server.port, '/list.m3u8');
      final list = await (hold == null
          ? relay.openHls('seg', url)
          : relay.openHls('seg', url, holdSegments: hold));
      final text = utf8.decode(await take(await fetch(list), 1 << 16));
      return Uri.parse(
        text.split('\n').firstWhere((line) => line.startsWith('http')),
      );
    }

    StreamRelay holding(Duration hold) {
      final relay = StreamRelay(segmentHold: hold);
      addTearDown(relay.dispose);
      return relay;
    }

    test('goes on to the engine once it has taken too long', () async {
      final more = Completer<bool>();
      final url = await segment(
        holding(const Duration(milliseconds: 200)),
        () => more.future,
      );
      // FFmpeg asks for a range from the start.
      final response = await fetch(
        url,
        headers: {'range': 'bytes=0-'},
      ).timeout(const Duration(seconds: 5));
      expect(response.contentLength, -1);
      final got = <int>[];
      final done = response.forEach((bytes) {
        got.addAll(bytes);
        if (got.length == first.length && !more.isCompleted) {
          more.complete(true);
        }
      });
      await done.timeout(const Duration(seconds: 5));
      expect(got, [...first, ...rest]);
    });

    test('that breaks off after it went on is asked again', () async {
      var requests = 0;
      var got = <int>[];
      final url = await segment(
        holding(const Duration(milliseconds: 200)),
        // The first answer breaks off once its half has arrived.
        () async {
          if (requests > 1) return true;
          while (got.length < first.length) {
            await Future<void>.delayed(const Duration(milliseconds: 10));
          }
          return false;
        },
        asked: () => requests++,
      );
      final response = await fetch(url).timeout(const Duration(seconds: 5));
      await response.forEach(got.addAll).timeout(const Duration(seconds: 5));
      // What had gone to the engine is not sent twice.
      expect(got, [...first, ...rest]);
      expect(requests, 2);
    });

    test('that breaks off twice ends there', () async {
      var requests = 0;
      final got = <int>[];
      final url = await segment(
        holding(const Duration(milliseconds: 200)),
        () async {
          if (requests > 1) return false;
          while (got.length < first.length) {
            await Future<void>.delayed(const Duration(milliseconds: 10));
          }
          return false;
        },
        asked: () => requests++,
      );
      final response = await fetch(url).timeout(const Duration(seconds: 5));
      await response.forEach(got.addAll).timeout(const Duration(seconds: 5));
      expect(got, first);
      expect(requests, 2);
    });

    // FFmpeg asks for a part to go on after a drop; this server ignores that.
    for (final (range, contentRange, part) in [
      // No "-*": FFmpeg reads it as a range that ends before it starts.
      ('bytes=50-', 'bytes 50/*', [...first, ...rest].sublist(50)),
      ('bytes=150-', 'bytes 150/*', rest.sublist(50)),
      ('bytes=50-149', 'bytes 50-149/*', [...first, ...rest].sublist(50, 150)),
    ]) {
      test('a part of it, $range, goes on after too long', () async {
        final more = Completer<bool>();
        final url = await segment(
          holding(const Duration(milliseconds: 200)),
          () => more.future,
        );
        final response = await fetch(
          url,
          headers: {'range': range},
        ).timeout(const Duration(seconds: 5));
        expect(response.statusCode, HttpStatus.partialContent);
        expect(response.headers.value('content-range'), contentRange);
        expect(response.contentLength, -1);
        more.complete(true);
        expect(
          await take(response, 1000).timeout(const Duration(seconds: 5)),
          part,
        );
      });
    }

    for (final from in [50, 150]) {
      test('a part from $from that breaks off goes on where it was', () async {
        var requests = 0;
        final got = <int>[];
        final answered = Completer<void>();
        final url = await segment(
          holding(const Duration(milliseconds: 200)),
          () async {
            if (requests > 1) return true;
            // Once what the first half holds of the part has arrived.
            await answered.future;
            while (got.length < first.length - from) {
              await Future<void>.delayed(const Duration(milliseconds: 10));
            }
            return false;
          },
          asked: () => requests++,
        );
        final response = await fetch(
          url,
          headers: {'range': 'bytes=$from-'},
        ).timeout(const Duration(seconds: 5));
        answered.complete();
        await response.forEach(got.addAll).timeout(const Duration(seconds: 5));
        expect(got, [...first, ...rest].sublist(from));
        expect(requests, 2);
      });
    }

    test('in time is given whole, with its length', () async {
      final url = await segment(
        holding(const Duration(seconds: 5)),
        () async => true,
      );
      final response = await fetch(url);
      expect(response.contentLength, first.length + rest.length);
      expect(await take(response, 1000), [...first, ...rest]);
    });

    test('is passed on as it arrives for the other engines', () async {
      final more = Completer<bool>();
      final url = await segment(
        holding(const Duration(seconds: 30)),
        () => more.future,
        hold: false,
      );
      final response = await fetch(url).timeout(const Duration(seconds: 5));
      expect(response.contentLength, -1);
      final got = <int>[];
      final done = response.forEach((bytes) {
        got.addAll(bytes);
        if (!more.isCompleted) more.complete(true);
      });
      await done.timeout(const Duration(seconds: 5));
      expect(got, [...first, ...rest]);
    });
  });

  group('a segment asked again', () {
    final first = List.filled(100, 1);
    final rest = List.filled(100, 2);
    final all = [...first, ...rest];
    const limit = Duration(seconds: 5);

    String head(int status, [List<String> more = const []]) => [
      'HTTP/1.1 $status X',
      'Connection: close',
      ...more,
      '',
      '',
    ].join('\r\n');

    void chunk(Socket socket, List<int> bytes) {
      socket.write('${bytes.length.toRadixString(16)}\r\n');
      socket.add(bytes);
      socket.write('\r\n');
    }

    /// Half a body with no stated length, broken off once [when] is done.
    _Answer cut({int status = 200, Future<void> Function()? when}) =>
        (socket, gone) async {
          socket.write(head(status, ['Transfer-Encoding: chunked']));
          chunk(socket, first);
          await socket.flush();
          if (when != null) await when();
          socket.destroy();
        };

    /// [body], with [length] stated when there is one.
    _Answer answer(int status, List<int> body, {int? length, String? range}) =>
        (socket, gone) async {
          socket.write(
            head(status, [
              if (length != null) 'Content-Length: $length',
              if (range != null) 'Content-Range: $range',
            ]),
          );
          socket.add(body);
          await socket.close();
        };

    Future<void> hangUp(Socket socket, Future<void> gone) async =>
        socket.destroy();
    Future<void> silent(Socket socket, Future<void> gone) => gone;
    _Answer halfThenSilent() => (socket, gone) async {
      socket.write(head(200, ['Transfer-Encoding: chunked']));
      chunk(socket, first);
      await socket.flush();
      await gone;
    };

    /// One segment whose server gives [answers] in turn, the last one again
    /// after that; [asked] lists the segment requests.
    Future<Uri> segment(
      List<_Answer> answers, {
      required List<String> asked,
      Duration hold = const Duration(seconds: 30),
      Duration timeout = const Duration(seconds: 15),
      int buffered = 32 << 20,
    }) async {
      final relay = StreamRelay(
        segmentHold: hold,
        upstreamTimeout: timeout,
        maxBufferedSegment: buffered,
      );
      addTearDown(relay.dispose);
      final server = await raw((socket, request, index, gone) async {
        if (request.startsWith('GET /list.m3u8')) {
          const playlist = '#EXTM3U\n#EXTINF:4,\nseg.ts\n';
          socket.write(
            head(200, ['Content-Length: ${playlist.length}']) + playlist,
          );
          return socket.close();
        }
        asked.add(request);
        await answers[min(asked.length, answers.length) - 1](socket, gone);
      });
      final list = await relay.openHls('seg', local(server.port, '/list.m3u8'));
      final text = utf8.decode(await take(await fetch(list), 1 << 16));
      addTearDown(() => relay.close('seg'));
      closeSegment = () => relay.close('seg');
      return Uri.parse(
        text.split('\n').firstWhere((line) => line.startsWith('http')),
      );
    }

    Future<void> gives(
      List<_Answer> answers, {
      String? range,
      int status = 200,
      List<int> bytes = const [],
      String? contentRange,
      int requests = 2,
      Duration timeout = const Duration(seconds: 15),
    }) async {
      final asked = <String>[];
      final url = await segment(answers, asked: asked, timeout: timeout);
      await () async {
        final response = await fetch(url, headers: {'range': ?range});
        final got = await take(response, 1000);
        expect(response.statusCode, status);
        expect(got, bytes);
        expect(response.headers.value('content-range'), contentRange);
      }().timeout(limit);
      // A request too many would be under way by now.
      await Future<void>.delayed(const Duration(milliseconds: 50));
      expect(asked, hasLength(requests));
    }

    group('before anything has gone to the engine', () {
      test('is given from a second answer with a length', () async {
        await gives([cut(), answer(200, all, length: 200)], bytes: all);
      });

      test('is given from a second answer with a part', () async {
        await gives(
          [
            cut(),
            answer(
              206,
              all.sublist(50),
              length: 150,
              range: 'bytes 50-199/200',
            ),
          ],
          range: 'bytes=50-',
          status: 206,
          bytes: all.sublist(50),
          contentRange: 'bytes 50-199/200',
        );
      });

      test('is cut to the part when the second answer is whole', () async {
        await gives(
          [cut(), answer(200, all, length: 200)],
          range: 'bytes=50-149',
          status: 206,
          bytes: all.sublist(50, 150),
          contentRange: 'bytes 50-149/200',
        );
      });

      test('says so when the part is past a second answer', () async {
        await gives(
          [cut(), answer(200, first, length: 100)],
          range: 'bytes=150-',
          status: 416,
          contentRange: 'bytes */100',
        );
      });

      test('is given from a second answer without a length', () async {
        await gives([cut(), answer(200, all)], bytes: all);
      });

      for (final status in [404, 502]) {
        for (final length in [null, 4]) {
          final kind = length == null ? 'without' : 'with';
          test('passes a second answer $status $kind a length on', () async {
            await gives(
              [
                cut(),
                answer(status, 'gone'.codeUnits, length: length),
                answer(200, all, length: 200),
              ],
              status: status,
              bytes: 'gone'.codeUnits,
            );
          });
        }
      }

      test('fails when the second answer breaks off too', () async {
        await gives([cut(), cut()], status: 502);
      });

      test('fails when the second answer never starts', () async {
        await gives([cut(), hangUp], status: 502);
      });

      test('fails when the second answer is silent', () async {
        await gives(
          [cut(), silent],
          status: 502,
          timeout: const Duration(milliseconds: 300),
        );
      });

      test('ends a second answer with a length where it breaks', () async {
        await gives([cut(), answer(200, first, length: 200)], bytes: first);
      });

      test('fails when the first answer never starts', () async {
        await gives([hangUp], status: 502, requests: 1);
      });

      test('is not asked again when the first answer is an error', () async {
        await gives(
          [cut(status: 404), answer(200, all, length: 200)],
          status: 404,
          bytes: first,
          requests: 1,
        );
      });

      test('is not asked again when the first length was stated', () async {
        await gives(
          [answer(200, first, length: 200)],
          bytes: first,
          requests: 1,
        );
      });
    });

    group('after half of it has gone to the engine', () {
      /// The bytes and segment requests once the first answer broke off.
      Future<(List<int>, int)> broken(
        List<_Answer> then, {
        List<_Answer> before = const [],
        String? range,
        int skipped = 0,
        Duration timeout = const Duration(seconds: 15),
      }) async {
        final asked = <String>[];
        final got = <int>[];
        final answered = Completer<void>();
        final url = await segment(
          [
            ...before,
            cut(
              when: () async {
                await answered.future;
                while (got.length < first.length - skipped) {
                  await Future<void>.delayed(const Duration(milliseconds: 10));
                }
              },
            ),
            ...then,
          ],
          asked: asked,
          hold: const Duration(milliseconds: 200),
          timeout: timeout,
        );
        await () async {
          final response = await fetch(url, headers: {'range': ?range});
          answered.complete();
          await response.forEach(got.addAll).catchError((Object _) {});
        }().timeout(limit);
        await Future<void>.delayed(const Duration(milliseconds: 50));
        return (got, asked.length);
      }

      test('goes on from a second answer with a length', () async {
        final (got, asked) = await broken([answer(200, all, length: 200)]);
        expect(got, all);
        expect(asked, 2);
      });

      test('goes on from a second answer with a part', () async {
        final (got, asked) = await broken(
          [
            answer(
              206,
              all.sublist(50),
              length: 150,
              range: 'bytes 50-199/200',
            ),
          ],
          range: 'bytes=50-',
          skipped: 50,
        );
        expect(got, all.sublist(50));
        expect(asked, 2);
      });

      for (final status in [404, 502]) {
        test('ends there when the second answer is $status', () async {
          final (got, asked) = await broken([answer(status, 'gone'.codeUnits)]);
          expect(got, first);
          expect(asked, 2);
        });
      }

      test('ends there when the second answer never starts', () async {
        final (got, asked) = await broken([hangUp]);
        expect(got, first);
        expect(asked, 2);
      });

      test('ends there when the second answer is silent', () async {
        final (got, asked) = await broken([
          silent,
        ], timeout: const Duration(milliseconds: 500));
        expect(got, first);
        expect(asked, 2);
      });

      test('ends where a second answer with a length breaks', () async {
        final (got, asked) = await broken([
          answer(200, all.sublist(0, 150), length: 200),
        ]);
        expect(got, all.sublist(0, 150));
        expect(asked, 2);
      });

      test('goes on when the second request was before the hold', () async {
        final (got, asked) = await broken(
          [answer(200, all, length: 200)],
          before: [cut()],
        );
        expect(got, all);
        expect(asked, 3);
      });
    });

    test('goes on after silence once it went on', () async {
      final asked = <String>[];
      final url = await segment(
        [halfThenSilent(), answer(200, all, length: 200)],
        asked: asked,
        hold: const Duration(milliseconds: 100),
        timeout: const Duration(milliseconds: 500),
      );
      final got = await () async {
        return take(await fetch(url), 1000);
      }().timeout(limit);
      expect(got, all);
      expect(asked, hasLength(2));
    });

    test('is asked again after silence before it went on', () async {
      await gives(
        [halfThenSilent(), answer(200, all, length: 200)],
        bytes: all,
        timeout: const Duration(milliseconds: 500),
      );
    });

    for (final again in [false, true]) {
      final moment = again ? 'while it is asked again' : 'while it is held';
      test('gives nothing of a session that ends $moment', () async {
        final asked = <String>[];
        final ended = Completer<void>();
        final dropped = Completer<void>();
        final count = again ? 2 : 1;
        final url = await segment([
          if (again) cut() else halfThenSilent(),
          // The second answer starts once the session is over, and never ends.
          (socket, gone) async {
            await ended.future;
            await halfThenSilent()(socket, gone);
            dropped.complete();
          },
        ], asked: asked);
        final got = () async {
          try {
            return await take(await fetch(url), 1000);
          } on IOException {
            return <int>[];
          }
        }();
        while (asked.length < count) {
          await Future<void>.delayed(const Duration(milliseconds: 10));
        }
        await closeSegment();
        ended.complete();
        expect(await got.timeout(limit), isEmpty);
        // Nothing goes on reading for a session that is over.
        if (again) await dropped.future.timeout(limit);
        await Future<void>.delayed(const Duration(milliseconds: 50));
        expect(asked, hasLength(count));
      });
    }

    test('waits for a second answer slower than the hold', () async {
      final asked = <String>[];
      final url = await segment(
        [
          cut(),
          (socket, gone) async {
            await Future<void>.delayed(const Duration(milliseconds: 300));
            await answer(200, all)(socket, gone);
          },
        ],
        asked: asked,
        hold: const Duration(milliseconds: 100),
      );
      final got = await () async {
        return take(await fetch(url), 1000);
      }().timeout(limit);
      expect(got, all);
      expect(asked, hasLength(2));
    });

    test('is asked again when too large to hold and cut', () async {
      final asked = <String>[];
      final got = <int>[];
      final url = await segment(
        [
          cut(
            when: () async {
              while (got.length < first.length) {
                await Future<void>.delayed(const Duration(milliseconds: 10));
              }
            },
          ),
          answer(200, all, length: 200),
        ],
        asked: asked,
        buffered: 50,
      );
      await () async {
        await (await fetch(url)).forEach(got.addAll);
      }().timeout(limit);
      expect(got, all);
      expect(asked, hasLength(2));
    });

    /// The first answer of a segment breaks off once half of it has arrived;
    /// [end] runs while the second one is awaited, which then never finishes.
    Future<void> left(
      Future<void> Function(StreamSubscription<List<int>>, Completer<void>) end,
    ) async {
      final asked = <String>[];
      final got = <int>[];
      final ended = Completer<void>();
      final dropped = Completer<void>();
      final url = await segment(
        [
          cut(
            when: () async {
              while (got.length < first.length) {
                await Future<void>.delayed(const Duration(milliseconds: 10));
              }
            },
          ),
          (socket, gone) async {
            await ended.future;
            await halfThenSilent()(socket, gone);
            dropped.complete();
          },
        ],
        asked: asked,
        hold: const Duration(milliseconds: 100),
      );
      final done = Completer<void>();
      final response = await fetch(url).timeout(limit);
      final subscription = response.listen(
        got.addAll,
        onDone: done.complete,
        onError: (Object _) => done.complete(),
      );
      while (asked.length < 2) {
        await Future<void>.delayed(const Duration(milliseconds: 10));
      }
      await end(subscription, done);
      ended.complete();
      await dropped.future.timeout(limit);
      expect(got, first);
      expect(asked, hasLength(2));
      await subscription.cancel();
    }

    test('stops when the session ends while it is asked to go on', () async {
      await left((_, done) async {
        await closeSegment();
        await done.future.timeout(limit);
      });
    });

    test('stops when the engine leaves while it is asked to go on', () async {
      await left((subscription, _) async {
        await subscription.cancel();
        client.close(force: true);
        // The relay has to notice before the second answer starts.
        await Future<void>.delayed(const Duration(milliseconds: 100));
      });
    });

    test('gives a later request while an earlier one is held', () async {
      final asked = <String>[];
      final url = await segment([
        halfThenSilent(),
        answer(206, rest, length: 100, range: 'bytes 100-199/200'),
      ], asked: asked);
      // The engine seeks: the first request is left as it is.
      unawaited(
        fetch(url).then((r) => r.drain<void>()).catchError((Object _) {}),
      );
      while (asked.isEmpty) {
        await Future<void>.delayed(const Duration(milliseconds: 10));
      }
      final got = await () async {
        return take(await fetch(url, headers: {'range': 'bytes=100-'}), 1000);
      }().timeout(limit);
      expect(got, rest);
      expect(asked, hasLength(2));
    });
  });

  group('a segment from a server without byte ranges', () {
    final body = List.generate(200, (i) => i);

    /// A playlist of one segment whose server answers every request whole.
    Future<Uri> segment(StreamRelay relay, {required bool length}) async {
      final server = await raw((socket, request, index, gone) async {
        final playlist = request.startsWith('GET /list.m3u8');
        final bytes = playlist
            ? latin1.encode('#EXTM3U\n#EXTINF:4,\nseg.ts\n')
            : body;
        socket.write(
          'HTTP/1.1 200 OK\r\nConnection: close\r\n'
          '${playlist || length ? 'Content-Length: ${bytes.length}\r\n' : ''}'
          '\r\n',
        );
        socket.add(bytes);
        await socket.close();
      });
      final list = await relay.openHls('seg', local(server.port, '/list.m3u8'));
      final text = utf8.decode(await take(await fetch(list), 1 << 16));
      return Uri.parse(
        text.split('\n').firstWhere((line) => line.startsWith('http')),
      );
    }

    for (final length in [true, false]) {
      final kind = length ? 'with' : 'without';
      test('is given from where the engine asks, $kind a length', () async {
        final relay = StreamRelay();
        addTearDown(relay.dispose);
        final url = await segment(relay, length: length);
        for (final (range, from, to) in [
          ('bytes=120-', 120, 199),
          ('bytes=50-149', 50, 149),
          ('bytes=0-99', 0, 99),
          ('bytes=190-500', 190, 199),
        ]) {
          final response = await fetch(url, headers: {'range': range});
          expect(response.statusCode, HttpStatus.partialContent, reason: range);
          expect(
            response.headers.value('content-range'),
            'bytes $from-$to/200',
          );
          expect(response.contentLength, to - from + 1);
          expect(await take(response, 1000), body.sublist(from, to + 1));
        }
        final all = await fetch(url, headers: {'range': 'bytes=0-'});
        expect(all.statusCode, HttpStatus.ok);
        expect(await take(all, 1000), body);
        final past = await fetch(url, headers: {'range': 'bytes=200-'});
        expect(past.statusCode, HttpStatus.requestedRangeNotSatisfiable);
      });
    }
  });

  test('rewrites playlists and keeps tags without addresses', () {
    final seen = <(Uri, bool)>[];
    final text = StreamRelay.rewriteHlsPlaylist(
      '#EXTM3U\n'
      '#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",URI="audio/index.m3u8"\n'
      '#EXT-X-STREAM-INF:BANDWIDTH=1\n'
      'video/index\n'
      '#EXT-X-MAP:URI="init.mp4"\n',
      Uri.parse('http://radio.example.com/hls/master.m3u8'),
      (target, playlist) {
        seen.add((target, playlist));
        return 'L${seen.length}';
      },
    );
    expect(
      text,
      '#EXTM3U\n'
      '#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",URI="L1"\n'
      '#EXT-X-STREAM-INF:BANDWIDTH=1\n'
      'L2\n'
      '#EXT-X-MAP:URI="L3"\n',
    );
    expect(seen, [
      (Uri.parse('http://radio.example.com/hls/audio/index.m3u8'), true),
      (Uri.parse('http://radio.example.com/hls/video/index'), true),
      (Uri.parse('http://radio.example.com/hls/init.mp4'), false),
    ]);
  });
}
