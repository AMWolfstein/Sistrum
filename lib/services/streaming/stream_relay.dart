import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:math';
import 'dart:typed_data';

import 'package:flutter/foundation.dart';
import 'package:mornye/services/stream_gateway.dart';
import 'package:mornye/services/streaming/icy.dart';
import 'package:mornye/services/streaming/open_http.dart';
import 'package:mornye/services/streaming/stream_playlist.dart';
import 'package:mornye/services/streaming/stream_resolver.dart';

/// Serves remote audio to the engines on loopback. The engines may open
/// loopback http everywhere, so stations on plain http, servers that answer
/// `ICY 200 OK` and streams with interleaved ICY metadata all reach them as
/// clean audio. Each session is reached by an unguessable token.
class StreamRelay {
  StreamRelay({
    OpenHttp? http,
    this.reconnectDelays = const [
      Duration(seconds: 1),
      Duration(seconds: 2),
      Duration(seconds: 4),
      Duration(seconds: 8),
    ],
    this.upstreamTimeout = const Duration(seconds: 15),
    this.steadyBytes = 64 << 10,
    this.maxHlsResources = 1 << 16,
    this.maxBufferedSegment = 32 << 20,
    this.segmentHold = const Duration(seconds: 6),
  }) : _http = http ?? OpenHttp();

  final OpenHttp _http;

  /// The waits before each reconnect after a live upstream drops; when they
  /// run out the engine's response ends.
  final List<Duration> reconnectDelays;

  /// Bounds connecting, the response head and each wait for upstream bytes.
  final Duration upstreamTimeout;

  /// Audio bytes a live connection must deliver before a later drop counts
  /// as a new failure rather than the next attempt of the same one.
  final int steadyBytes;

  /// The addresses one HLS session holds. Those its playlists name now are
  /// never forgotten: a playlist that needs more is refused.
  final int maxHlsResources;

  /// The largest HLS segment without a stated length that is read whole
  /// before the engine gets it.
  final int maxBufferedSegment;

  /// The longest the engine waits for such a segment to be read whole, which
  /// stays within the time it gives a server to answer.
  final Duration segmentHold;

  Future<HttpServer>? _server;
  final _sessions = <String, _Session>{};
  final _byMedia = <String, _Session>{};
  final _live = ValueNotifier<LiveStreamInfo?>(null);
  _LiveSession? _published;

  /// What the newest live session last announced.
  ValueListenable<LiveStreamInfo?> get live => _live;

  /// Starts a live session for [mediaId] and returns the URL an engine
  /// opens. Replaces an earlier session of the same item.
  Future<Uri> openLive(String mediaId, ResolvedStream stream) async {
    await close(mediaId);
    final session = _LiveSession(mediaId, _token(), stream)
      ..station = stream.icy.name ?? stream.title;
    _add(session);
    _published = session;
    _publish(session);
    final extension = StreamPlaylists.extensionFor(stream.contentType);
    return _local(session, 'live.$extension');
  }

  /// Starts a file session that passes ranges through to [url], so an
  /// engine can seek in a remote file it cannot open itself. With
  /// [detectHls], a response that is an HLS playlist turns the session into
  /// an HLS one: its address does not always say so.
  Future<Uri> openFile(
    String mediaId,
    Uri url, {
    bool detectHls = false,
  }) async {
    await close(mediaId);
    final session = _FileSession(mediaId, _token(), url, detectHls);
    _add(session);
    return _local(session, 'file.${_extensionOf(url) ?? 'audio'}');
  }

  /// Starts an HLS session for [playlist]: its playlists are served with
  /// every address rewritten to the relay, its segments passed through.
  /// [holdSegments] is for the FFaudio engine, which can not tell a segment
  /// without a stated length from one that broke off.
  Future<Uri> openHls(
    String mediaId,
    Uri playlist, {
    bool holdSegments = true,
  }) async {
    await close(mediaId);
    final session = _HlsSession(
      mediaId,
      _token(),
      maxHlsResources,
      holdSegments,
    )..register(playlist, true);
    _add(session);
    return _local(session, '0.m3u8');
  }

  /// Ends the session of [mediaId] and the upstream connections it holds.
  Future<void> close(String mediaId) async {
    final session = _byMedia.remove(mediaId);
    if (session == null) return;
    _sessions.remove(session.token);
    session.close();
    if (identical(_published, session)) {
      _published = null;
      _live.value = null;
    }
  }

  /// Ends every session and stops the server; a later open starts it again.
  Future<void> dispose() async {
    for (final session in _sessions.values) {
      session.close();
    }
    _sessions.clear();
    _byMedia.clear();
    _published = null;
    _live.value = null;
    final server = _server;
    _server = null;
    if (server != null) {
      try {
        await (await server).close(force: true);
      } catch (_) {}
    }
  }

  void _add(_Session session) {
    _sessions[session.token] = session;
    _byMedia[session.mediaId] = session;
  }

  static String _token() {
    final random = Random.secure();
    return [
      for (var i = 0; i < 16; i++)
        random.nextInt(256).toRadixString(16).padLeft(2, '0'),
    ].join();
  }

  static String? _extensionOf(Uri url) {
    final segments = url.pathSegments;
    final name = segments.isEmpty ? '' : segments.last.toLowerCase();
    final dot = name.lastIndexOf('.');
    final extension = dot < 0 ? '' : name.substring(dot + 1);
    return RegExp(r'^[a-z0-9]{1,5}$').hasMatch(extension) ? extension : null;
  }

  Future<Uri> _local(_Session session, String name) async {
    final HttpServer server;
    try {
      server = await (_server ??= _bind());
    } catch (_) {
      _server = null;
      await close(session.mediaId);
      rethrow;
    }
    return _address(server.port, session, name);
  }

  /// True for an address [openLive] returned: a station, not a file or HLS.
  static bool isLiveAddress(String url) {
    final uri = Uri.tryParse(url);
    if (uri == null || uri.host != InternetAddress.loopbackIPv4.address) {
      return false;
    }
    final segments = uri.pathSegments;
    return segments.length == 2 &&
        RegExp(r'^[0-9a-f]{32}$').hasMatch(segments.first) &&
        segments.last.startsWith('live.');
  }

  static Uri _address(int port, _Session session, String name) => Uri(
    scheme: 'http',
    host: InternetAddress.loopbackIPv4.address,
    port: port,
    path: '/${session.token}/$name',
  );

  Future<HttpServer> _bind() async {
    final server = await HttpServer.bind(InternetAddress.loopbackIPv4, 0);
    server.listen(
      (request) => unawaited(_handle(request)),
      onError: (Object _) {},
    );
    return server;
  }

  void _publish(_LiveSession session) {
    if (!identical(_published, session)) return;
    _live.value = LiveStreamInfo(
      mediaId: session.mediaId,
      title: session.title,
      station: session.station,
    );
  }

  Future<void> _handle(HttpRequest request) async {
    // One request per connection: bodies without a length end at close.
    final out = request.response
      ..persistentConnection = false
      ..bufferOutput = false;
    try {
      final peer = request.connectionInfo?.remoteAddress;
      if (peer == null || !peer.isLoopback) {
        return await _refuse(out, HttpStatus.forbidden);
      }
      final segments = request.uri.pathSegments;
      final session = segments.isEmpty ? null : _sessions[segments.first];
      if (session == null) return await _refuse(out, HttpStatus.notFound);
      if (request.method != 'GET' && request.method != 'HEAD') {
        return await _refuse(out, HttpStatus.methodNotAllowed);
      }
      switch (session) {
        case _LiveSession():
          await _serveLive(request, session);
        case _FileSession():
          await _pass(request, session, session.url);
        case _HlsSession():
          await _serveHls(request, session, segments);
      }
    } catch (_) {
      try {
        await out.close();
      } catch (_) {}
    }
  }

  static Future<void> _refuse(HttpResponse out, int status) async {
    out.statusCode = status;
    try {
      await out.close();
    } catch (_) {}
  }

  /// Sends the head of [out] and takes over its socket. The server would
  /// drop a socket the engine closed without telling the writer; owning it
  /// shows the engine leaving at once, so the upstream closes with it.
  static Future<Socket?> _detach(HttpResponse out, _Pipe pipe) async {
    try {
      final socket = await out.detachSocket();
      pipe.engine = socket;
      socket.listen(
        (_) {},
        onDone: pipe.end,
        onError: (Object _) => pipe.end(),
        cancelOnError: true,
      );
      return socket;
    } catch (_) {
      pipe.end();
      return null;
    }
  }

  /// Writes [bytes] and waits for the engine to take them; false when the
  /// engine has gone.
  static Future<bool> _send(Socket engine, _Pipe pipe, List<int> bytes) async {
    if (pipe.ended) return false;
    try {
      engine.add(bytes);
      await engine.flush();
      return !pipe.ended;
    } catch (_) {
      pipe.end();
      return false;
    }
  }

  /// Ends the body: a graceful close, then the socket is let go.
  static Future<void> _finishEngine(Socket engine) async {
    try {
      await engine.close().timeout(const Duration(seconds: 5));
    } catch (_) {}
    engine.destroy();
  }

  /// The first and last byte of a `Range` that asks for less than everything.
  static (int, int?)? _rangeAsked(String? header) {
    final match = RegExp(r'^bytes=(\d+)-(\d*)$').firstMatch(header ?? '');
    if (match == null) return null;
    final from = int.tryParse(match[1]!);
    final last = int.tryParse(match[2]!);
    if (from == null || (from == 0 && last == null)) return null;
    if (last != null && last < from) return null;
    return (from, last);
  }

  _Pipe _attach(_Session session) {
    final pipe = _Pipe();
    session.pipes.add(pipe);
    return pipe;
  }

  /// One engine request on a live session, with its own upstream. A drop
  /// is retried after each of [reconnectDelays], feeding the same response.
  Future<void> _serveLive(HttpRequest request, _LiveSession session) async {
    final out = request.response;
    final pipe = _attach(session);
    Socket? engine;
    var answered = false;
    var attempt = 0;
    try {
      while (!pipe.ended) {
        var delivered = 0;
        try {
          final upstream = await _http.get(
            session.stream.url,
            headers: const {'Icy-MetaData': '1', 'Accept-Encoding': 'identity'},
            timeout: upstreamTimeout,
          );
          pipe.upstream = upstream;
          if (pipe.ended) break;
          if (upstream.isSuccess) {
            final icy = IcyHeaders.from(upstream.headers);
            if (icy.name != null && icy.name != session.station) {
              session.station = icy.name;
              _publish(session);
            }
            final metaInt = icy.metaInt;
            final demuxer = metaInt == null
                ? null
                : IcyDemuxer(
                    metaInt,
                    onMetadata: (metadata) {
                      if (!metadata.fields.containsKey('StreamTitle')) return;
                      session.title = metadata.title;
                      _publish(session);
                    },
                  );
            if (!answered) {
              answered = true;
              out.statusCode = HttpStatus.ok;
              out.headers
                ..chunkedTransferEncoding = false
                // A station, without a length: the FFaudio engine takes its
                // end for a lost connection, not for the end of a file.
                ..set('icy-live', '1')
                ..set(HttpHeaders.contentTypeHeader, session.stream.contentType)
                ..set(HttpHeaders.cacheControlHeader, 'no-cache, no-store');
              if (request.method == 'HEAD') break;
              engine = await _detach(out, pipe);
            }
            final target = engine;
            if (target == null) break;
            await for (final chunk in upstream.body) {
              final audio = demuxer == null ? chunk : demuxer.add(chunk);
              if (audio.isEmpty) continue;
              if (!await _send(target, pipe, audio)) break;
              delivered += audio.length;
              if (delivered >= steadyBytes) attempt = 0;
            }
          }
        } catch (_) {
          // A failed or dropped upstream; retried below.
        } finally {
          final upstream = pipe.upstream;
          pipe.upstream = null;
          await upstream?.close();
        }
        if (pipe.ended || attempt >= reconnectDelays.length) break;
        await pipe.wait(reconnectDelays[attempt++]);
      }
    } finally {
      session.pipes.remove(pipe);
      if (engine != null) {
        await _finishEngine(engine);
      } else {
        if (!answered) out.statusCode = HttpStatus.badGateway;
        try {
          await out.close();
        } catch (_) {}
      }
      pipe.end();
    }
  }

  /// Passes one request through to [url]: `Range` goes up, and the status,
  /// length and range headers come back as the server sent them.
  ///
  /// A held HLS segment from a server that states no length is read whole
  /// first, so that a connection that breaks off is asked again and never
  /// passed on as the whole segment: the engine could not tell the two apart.
  /// One that takes longer than [segmentHold] goes on as it arrives. If it then
  /// breaks off, it is asked again and continued where it stopped. The engine
  /// can not be told that the second answer broke off too.
  ///
  /// The engine asks for part of a segment to go on after a drop. From a server
  /// that answers with all of it, the part is cut out here. While no length is
  /// known, the answer names no last byte and `*` for the length, as
  /// `bytes 50/*`: FFmpeg refuses `*` in place of the last byte.
  Future<void> _pass(HttpRequest request, _Session session, Uri url) async {
    final out = request.response;
    final pipe = _attach(session);
    final held = session is _HlsSession && session.holdSegments;
    final expired = Completer<bool>();
    final part = held
        ? _rangeAsked(request.headers.value(HttpHeaders.rangeHeader))
        : null;
    final hold = Timer(segmentHold, () => expired.complete(false));
    Socket? engine;
    try {
      final headers = {'Accept-Encoding': 'identity'};
      for (final name in const [HttpHeaders.rangeHeader, 'if-range']) {
        final value = request.headers.value(name);
        if (value != null) headers[name] = value;
      }
      Future<OpenHttpResponse?> send() async {
        try {
          return await _http.send(
            request.method,
            url,
            headers: headers,
            timeout: upstreamTimeout,
          );
        } on OpenHttpException {
          return null;
        }
      }

      final first = await send();
      if (first == null) {
        out.statusCode = HttpStatus.badGateway;
        return;
      }
      var upstream = first;
      pipe.upstream = upstream;
      if (pipe.ended) return;
      var body = StreamIterator(upstream.body);
      var head = const <int>[];
      var broken = false;
      var whole = false;
      // A read that was still under way when the segment was let go.
      Future<bool>? next;
      for (
        var attempt = 0;
        held &&
            request.method == 'GET' &&
            upstream.isSuccess &&
            upstream.contentLength == null;
        attempt++
      ) {
        final segment = BytesBuilder(copy: false);
        try {
          while (segment.length <= maxBufferedSegment) {
            final read = next = body.moveNext();
            final arrived = await Future.any([
              read.then((_) => true),
              expired.future,
            ]);
            if (!arrived) break;
            next = null;
            if (!await read) {
              whole = true;
              break;
            }
            segment.add(body.current);
          }
          head = segment.takeBytes();
          break;
        } catch (_) {
          // The failed read belongs to the answer that is given up.
          next = null;
          await upstream.close();
          if (pipe.ended) return;
          if (attempt > 0) {
            out.statusCode = HttpStatus.badGateway;
            return;
          }
          final again = await send();
          if (again == null) {
            out.statusCode = HttpStatus.badGateway;
            return;
          }
          upstream = again;
          pipe.upstream = upstream;
          if (pipe.ended) return;
          body = StreamIterator(upstream.body);
        }
      }
      if (session is _FileSession &&
          session.detectHls &&
          request.method == 'GET' &&
          upstream.isSuccess &&
          (headers[HttpHeaders.rangeHeader]?.startsWith('bytes=0-') ?? true)) {
        final start = BytesBuilder(copy: false);
        try {
          while (start.length < _playlistMarkBytes && await body.moveNext()) {
            start.add(body.current);
          }
        } catch (_) {
          broken = true;
        }
        head = start.takeBytes();
        if (_isHlsPlaylist(head, upstream.headers)) {
          await upstream.close();
          if (pipe.ended) return;
          final playlist = _asHls(session);
          return await _serveHls(request, playlist, [session.token, 'file.']);
        }
      }
      out.statusCode = upstream.statusCode;
      out.headers.chunkedTransferEncoding = false;
      for (final name in const [
        'content-type',
        'content-range',
        'accept-ranges',
        'content-encoding',
        'last-modified',
        'etag',
      ]) {
        final value = upstream.headers[name];
        if (value != null) out.headers.set(name, value);
      }
      var length = whole ? head.length : upstream.contentLength;
      // What of the upstream body is not for the engine.
      var skip = 0;
      int? wanted;
      var sent = 0;
      List<int> cut(List<int> chunk) {
        if (skip >= chunk.length) {
          skip -= chunk.length;
          return const [];
        }
        var unsent = skip == 0 ? chunk : chunk.sublist(skip);
        skip = 0;
        if (wanted != null && unsent.length > wanted - sent) {
          unsent = unsent.sublist(0, wanted - sent);
        }
        return unsent;
      }

      if (part != null && upstream.statusCode == HttpStatus.ok) {
        final (from, last) = part;
        if (length != null && from >= length) {
          out.statusCode = HttpStatus.requestedRangeNotSatisfiable;
          out.headers.set(HttpHeaders.contentRangeHeader, 'bytes */$length');
          out.contentLength = 0;
          return;
        }
        final to = length == null ? last : min(last ?? length, length - 1);
        out.statusCode = HttpStatus.partialContent;
        out.headers.set(
          HttpHeaders.contentRangeHeader,
          'bytes $from${to == null ? '' : '-$to'}/${length ?? '*'}',
        );
        skip = from;
        if (to != null) wanted = to - from + 1;
        if (length != null) length = wanted;
      }
      if (length != null) out.contentLength = length;
      if (request.method == 'HEAD') return;
      final target = engine = await _detach(out, pipe);
      if (target == null) return;
      head = cut(head);
      if (head.isNotEmpty && !await _send(target, pipe, head)) return;
      sent = head.length;
      // A body with a length the engine asks for again itself.
      var resumable = held && length == null && upstream.isSuccess;
      while (!broken && sent != wanted) {
        try {
          if (!await (next ?? body.moveNext())) break;
          next = null;
          final unsent = cut(body.current);
          if (unsent.isEmpty) continue;
          if (!await _send(target, pipe, unsent)) break;
          sent += unsent.length;
        } catch (_) {
          if (!resumable || pipe.ended) rethrow;
          resumable = false;
          next = null;
          await upstream.close();
          final again = await send();
          if (again == null) return;
          upstream = again;
          pipe.upstream = upstream;
          if (pipe.ended || !upstream.isSuccess) return;
          body = StreamIterator(upstream.body);
          // A server without ranges answers with the whole segment again.
          final from = upstream.statusCode == HttpStatus.ok ? part?.$1 : null;
          skip = sent + (from ?? 0);
        }
      }
    } catch (_) {
      // The upstream broke off; the engine sees a short body.
    } finally {
      hold.cancel();
      session.pipes.remove(pipe);
      if (engine != null) {
        await _finishEngine(engine);
      } else {
        try {
          await out.close();
        } catch (_) {}
      }
      pipe.end();
      await pipe.upstream?.close();
    }
  }

  /// Enough of a body to hold `#EXTM3U` after a byte order mark and blanks.
  static const _playlistMarkBytes = 64;

  static bool _isHlsPlaylist(List<int> head, Map<String, String> headers) {
    final type = headers['content-type']?.toLowerCase() ?? '';
    if (type.contains('mpegurl') && headers['content-encoding'] != null) {
      return true;
    }
    final bom = head.length >= 3 && head[0] == 0xEF && head[1] == 0xBB;
    return latin1
        .decode(head.sublist(bom ? 3 : 0, min(head.length, _playlistMarkBytes)))
        .trimLeft()
        .startsWith('#EXTM3U');
  }

  /// Replaces [file] with an HLS session on the same token and address.
  _HlsSession _asHls(_FileSession file) {
    final current = _sessions[file.token];
    if (current is _HlsSession) return current;
    // Only the FFaudio engine's sessions look for a playlist.
    final session = _HlsSession(file.mediaId, file.token, maxHlsResources, true)
      ..register(file.url, true);
    if (identical(current, file)) _add(session);
    return session;
  }

  Future<void> _serveHls(
    HttpRequest request,
    _HlsSession session,
    List<String> segments,
  ) async {
    final out = request.response;
    final name = segments.length < 2 ? '' : segments[1];
    // `file.` is the address of a file session that turned out to be HLS.
    final prefix = name.split('.').first;
    final id = prefix == 'file' ? 0 : int.tryParse(prefix);
    final remote = id == null ? null : session.resources[id];
    if (id == null || remote == null) {
      return _refuse(out, HttpStatus.notFound);
    }
    if (!session.playlists.contains(id)) {
      return _pass(request, session, remote);
    }
    try {
      final body = await _http.fetch(
        remote,
        maxBytes: 4 << 20,
        timeout: upstreamTimeout,
      );
      final port = (await _server!).port;
      final added = <int>{};
      var tooMany = false;
      var held = false;
      var text = '';
      try {
        text = rewriteHlsPlaylist(body.text, body.finalUrl, (target, playlist) {
          if (tooMany) return '';
          final id = session.register(target, playlist);
          added.add(id);
          tooMany = added.length >= maxHlsResources;
          final extension = playlist ? 'm3u8' : _extensionOf(target) ?? 'bin';
          return _address(port, session, '$id.$extension').toString();
        });
        held = !tooMany && session.keep(id, added);
      } finally {
        // Also when a bad address stops the rewriting part way.
        if (!held) session.drop(id, added);
      }
      if (!held) {
        // Failing is better than starting in the middle without a word.
        out.statusCode = HttpStatus.requestEntityTooLarge;
        return;
      }
      final bytes = utf8.encode(text);
      out.statusCode = HttpStatus.ok;
      out.headers
        ..set(HttpHeaders.contentTypeHeader, 'application/vnd.apple.mpegurl')
        ..set(HttpHeaders.cacheControlHeader, 'no-cache');
      out.contentLength = bytes.length;
      if (request.method != 'HEAD') out.add(bytes);
    } on OpenHttpException catch (error) {
      out.statusCode = error.statusCode ?? HttpStatus.badGateway;
    } finally {
      try {
        await out.close();
      } catch (_) {}
    }
  }

  /// Rewrites every address in an HLS playlist [text] fetched from [base]:
  /// entry lines and `URI="..."` attributes. [local] gets each absolute
  /// address and whether it is itself a playlist.
  @visibleForTesting
  static String rewriteHlsPlaylist(
    String text,
    Uri base,
    String Function(Uri target, bool playlist) local,
  ) {
    Uri? resolve(String value) {
      final parsed = Uri.tryParse(value.trim());
      if (parsed == null) return null;
      final target = base.resolveUri(parsed);
      return (target.scheme == 'http' || target.scheme == 'https') &&
              target.host.isNotEmpty
          ? target
          : null;
    }

    final out = StringBuffer();
    var nextIsPlaylist = false;
    for (final raw in const LineSplitter().convert(text)) {
      final line = raw.trim();
      if (line.isEmpty) {
        out.writeln();
        continue;
      }
      if (line.startsWith('#')) {
        final upper = line.toUpperCase();
        if (upper.startsWith('#EXT-X-STREAM-INF')) nextIsPlaylist = true;
        final playlistTag =
            upper.startsWith('#EXT-X-MEDIA:') ||
            upper.startsWith('#EXT-X-I-FRAME-STREAM-INF') ||
            upper.startsWith('#EXT-X-RENDITION-REPORT');
        out.writeln(
          line.replaceAllMapped(RegExp(r'URI="([^"]*)"'), (match) {
            final target = resolve(match.group(1)!);
            return target == null
                ? match.group(0)!
                : 'URI="${local(target, playlistTag)}"';
          }),
        );
        continue;
      }
      final target = resolve(line);
      final extension = _extensionOf(target ?? base);
      out.writeln(
        target == null
            ? line
            : local(
                target,
                nextIsPlaylist || extension == 'm3u8' || extension == 'm3u',
              ),
      );
      nextIsPlaylist = false;
    }
    return out.toString();
  }
}

/// One engine request and the upstream it holds.
class _Pipe {
  bool ended = false;
  OpenHttpResponse? upstream;

  /// The engine's socket once the head is sent.
  Socket? engine;
  Timer? _timer;
  Completer<void>? _waiting;

  /// Stops the request: the upstream closes, and a write the engine is not
  /// taking is broken off.
  void end() {
    if (ended) return;
    ended = true;
    unawaited(upstream?.close());
    engine?.destroy();
    _timer?.cancel();
    final waiting = _waiting;
    if (waiting != null && !waiting.isCompleted) waiting.complete();
  }

  /// Waits [delay], or less when the request ends meanwhile.
  Future<void> wait(Duration delay) {
    final waiting = _waiting = Completer<void>();
    _timer = Timer(delay, () {
      if (!waiting.isCompleted) waiting.complete();
    });
    return waiting.future;
  }
}

sealed class _Session {
  _Session(this.mediaId, this.token);

  final String mediaId;
  final String token;
  final pipes = <_Pipe>{};

  void close() {
    for (final pipe in pipes.toList()) {
      pipe.end();
    }
    pipes.clear();
  }
}

class _LiveSession extends _Session {
  _LiveSession(super.mediaId, super.token, this.stream);

  final ResolvedStream stream;
  String? station;
  String? title;
}

class _FileSession extends _Session {
  _FileSession(super.mediaId, super.token, this.url, this.detectHls);

  final Uri url;
  final bool detectHls;
}

class _HlsSession extends _Session {
  _HlsSession(super.mediaId, super.token, this.limit, this.holdSegments);

  final int limit;
  final bool holdSegments;
  final resources = <int, Uri>{};
  final playlists = <int>{};
  final _ids = <Uri, int>{};

  /// What the last answer of each playlist names.
  final _named = <int, Set<int>>{};
  var _next = 0;

  /// The id serving [target].
  int register(Uri target, bool playlist) {
    final known = _ids[target];
    if (known != null) {
      if (playlist) playlists.add(known);
      return known;
    }
    final id = _next++;
    resources[id] = target;
    _ids[target] = id;
    if (playlist) playlists.add(id);
    return id;
  }

  /// Takes [named] as what [playlist] names now. A live playlist adds
  /// segments all the time, so past the limit the oldest addresses that no
  /// playlist names are forgotten (never the root). False when those named
  /// are more than the limit by themselves, or all the lists of names more
  /// than twice it.
  bool keep(int playlist, Set<int> named) {
    final before = _named[playlist];
    _named[playlist] = named;
    // Playlists that share addresses name far more than there are: each list
    // is held, so they are bounded together too.
    if (_named.values.fold(0, (sum, ids) => sum + ids.length) <= 2 * limit) {
      var excess = resources.length - limit;
      if (excess <= 0) return true;
      final needed = <int>{
        0,
        playlist,
        for (final ids in _named.values) ...ids,
      };
      for (final id in resources.keys.toList()) {
        if (excess <= 0) break;
        if (needed.contains(id)) continue;
        _forget(id);
        excess--;
      }
      if (excess <= 0) return true;
    }
    if (before == null) {
      _named.remove(playlist);
    } else {
      _named[playlist] = before;
    }
    return false;
  }

  /// Forgets what an answer of [playlist] that is not given registered, but
  /// never the root or what a playlist names.
  void drop(int playlist, Set<int> added) {
    final kept = <int>{0, playlist, for (final ids in _named.values) ...ids};
    added.difference(kept).forEach(_forget);
  }

  void _forget(int id) {
    _ids.remove(resources.remove(id));
    playlists.remove(id);
    _named.remove(id);
  }
}
