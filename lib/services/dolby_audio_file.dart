import 'dart:io';
import 'dart:typed_data';

/// One box of an MP4 file: its type and where its body starts and ends.
typedef _Mp4Box = ({String type, int start, int end});

/// The boxes between [start] and [end] of [input], by their headers alone.
/// A box that claims to run past [end] ends the list.
Future<List<_Mp4Box>> _mp4Boxes(
  RandomAccessFile input,
  int start,
  int end,
) async {
  final boxes = <_Mp4Box>[];
  var offset = start;
  while (boxes.length < 256 && offset + 8 <= end) {
    await input.setPosition(offset);
    final header = await input.read(16);
    if (header.length < 8) break;
    var size = header.take(4).fold(0, (value, byte) => value << 8 | byte);
    var headerSize = 8;
    if (size == 1 && header.length == 16) {
      size = header.skip(8).fold(0, (value, byte) => value << 8 | byte);
      headerSize = 16;
    } else if (size == 0) {
      size = end - offset;
    }
    if (size < headerSize || offset + size > end) break;
    boxes.add((
      type: String.fromCharCodes(header.sublist(4, 8)),
      start: offset + headerSize,
      end: offset + size,
    ));
    offset += size;
  }
  return boxes;
}

/// Sample entries in the tracks of the MP4 file [input].
/// It follows moov, trak, mdia, minf, stbl to stsd and reads the entries'
/// types there, so tags and an embedded cover are never searched.
Future<List<_Mp4Box>> _mp4SampleEntries(
  RandomAccessFile input,
  int length,
) async {
  var level = [(type: '', start: 0, end: length)];
  for (final type in ['moov', 'trak', 'mdia', 'minf', 'stbl', 'stsd']) {
    final next = <_Mp4Box>[];
    for (final box in level) {
      final children = await _mp4Boxes(input, box.start, box.end);
      next.addAll(children.where((child) => child.type == type));
    }
    if (next.isEmpty) return [];
    level = next;
  }
  return [
    for (final stsd in level)
      ...await _mp4Boxes(input, stsd.start + 8, stsd.end),
  ];
}

/// The unprotected sample description for a single encrypted AC-4 track.
/// Preserve its exact Dolby configuration and strip the protection box.
Future<Uint8List?> clearAc4SampleEntry(String path) async {
  RandomAccessFile? input;
  try {
    input = await File(path).open();
    final entries = await _mp4SampleEntries(input, await input.length());
    if (entries.length != 1 || entries.single.type != 'enca') return null;
    final entry = entries.single;
    if (entry.end - entry.start < 28 || entry.end - entry.start > 65536) {
      return null;
    }
    await input.setPosition(entry.start);
    final header = await input.read(28);
    if (header.length != 28 || header[8] != 0 || header[9] != 0) return null;
    final children = await _mp4Boxes(input, entry.start + 28, entry.end);
    if (!children.any((box) => box.type == 'dac4' && box.end > box.start)) {
      return null;
    }
    final protection = children.where((box) => box.type == 'sinf').singleOrNull;
    if (protection == null) return null;
    final fields = await _mp4Boxes(input, protection.start, protection.end);
    final original = fields.where((box) => box.type == 'frma').singleOrNull;
    if (original == null || original.end - original.start != 4) return null;
    await input.setPosition(original.start);
    if (String.fromCharCodes(await input.read(4)) != 'ac-4') return null;
    final body = BytesBuilder()..add(header);
    for (final box in children.where((box) => box.type != 'sinf')) {
      await input.setPosition(box.start);
      final data = await input.read(box.end - box.start);
      body.add(_box(box.type, data));
    }
    return _box('ac-4', body.takeBytes());
  } on FileSystemException {
    return null;
  } finally {
    await input?.close();
  }
}

Uint8List _box(String type, Uint8List body) {
  final data = Uint8List(8 + body.length);
  ByteData.sublistView(data).setUint32(0, data.length);
  data.setRange(4, 8, type.codeUnits);
  data.setAll(8, body);
  return data;
}
