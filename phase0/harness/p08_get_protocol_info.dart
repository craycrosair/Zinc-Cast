import 'dart:io';
import 'dart:convert';

const controlUrl = 'http://192.168.1.45:1073/ConnectionManager/cfed7b5e-5241-edc7-e121-947b9be7e6ca/control.xml';

void main() async {
  final fixturesDir = Directory('/home/kali/zc/phase0/fixtures/lg-43nano79tnd');
  final soapDir = Directory('${fixturesDir.path}/soap');
  final evidenceDir = Directory('/home/kali/zc/phase0/evidence/P0-08');
  if (!soapDir.existsSync()) soapDir.createSync(recursive: true);
  if (!evidenceDir.existsSync()) evidenceDir.createSync(recursive: true);

  const soapAction = '"urn:schemas-upnp-org:service:ConnectionManager:1#GetProtocolInfo"';
  const soapRequest = 
    '<?xml version="1.0" encoding="utf-8"?>\r\n'
    '<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">\r\n'
    '  <s:Body>\r\n'
    '    <u:GetProtocolInfo xmlns:u="urn:schemas-upnp-org:service:ConnectionManager:1"/>\r\n'
    '  </s:Body>\r\n'
    '</s:Envelope>\r\n';

  print('Sending GetProtocolInfo to $controlUrl ...');
  final client = HttpClient()..connectionTimeout = Duration(seconds: 5);
  final req = await client.postUrl(Uri.parse(controlUrl));
  req.headers.set('Content-Type', 'text/xml; charset="utf-8"');
  req.headers.set('SOAPAction', soapAction);
  final reqBytes = utf8.encode(soapRequest);
  req.headers.set('Content-Length', reqBytes.length.toString());
  req.add(reqBytes);

  await File('${soapDir.path}/GetProtocolInfo-request.xml').writeAsString(soapRequest);

  final resp = await req.close();
  final respBytes = await resp.fold<List<int>>([], (prev, elem) => prev..addAll(elem));
  final respXml = utf8.decode(respBytes);

  print('Received HTTP ${resp.statusCode} from TV');
  await File('${soapDir.path}/GetProtocolInfo-response.xml').writeAsBytes(respBytes);

  // Extract <Sink>
  final sinkMatch = RegExp(r'<Sink>([\s\S]*?)</Sink>').firstMatch(respXml);
  final sinkString = sinkMatch?.group(1)?.trim() ?? '';

  // Extract <Source>
  final srcMatch = RegExp(r'<Source>([\s\S]*?)</Source>').firstMatch(respXml);
  final sourceString = srcMatch?.group(1)?.trim() ?? '';

  print('Sink string length: ${sinkString.length} chars');
  await File('${fixturesDir.path}/protocol-info.txt').writeAsString(sinkString);
  await File('${evidenceDir.path}/protocol-info.txt').writeAsString(sinkString);

  // Split into entries
  final entries = sinkString.split(',').map((e) => e.trim()).where((e) => e.isNotEmpty).toList();
  print('Total Sink Protocol Entries: ${entries.length}');

  final parsedEntries = <Map<String, String>>[];
  final mimeSet = <String>{};

  for (final e in entries) {
    final parts = e.split(':');
    final protocol = parts.isNotEmpty ? parts[0] : '';
    final network = parts.length > 1 ? parts[1] : '';
    final contentFormat = parts.length > 2 ? parts[2] : '';
    final additionalInfo = parts.length > 3 ? parts[3] : '';

    mimeSet.add(contentFormat.toLowerCase());
    parsedEntries.add({
      'raw': e,
      'protocol': protocol,
      'network': network,
      'contentFormat': contentFormat,
      'additionalInfo': additionalInfo,
    });
  }

  // Map M1 to M7 against sink list
  final formatMap = {
    'M1 (MP4 H.264+AAC)': {
      'mimes': ['video/mp4'],
      'matching': entries.where((e) => e.contains('video/mp4') && (e.contains('AVC') || e.contains('H264') || e.contains('*'))).toList(),
    },
    'M2 (MP4 4K HEVC)': {
      'mimes': ['video/mp4'],
      'matching': entries.where((e) => e.contains('video/mp4') && (e.contains('HEVC') || e.contains('*'))).toList(),
    },
    'M3 (MKV H.264+AAC)': {
      'mimes': ['video/x-matroska', 'video/mkv'],
      'matching': entries.where((e) => e.contains('matroska') || e.contains('mkv')).toList(),
    },
    'M4 (MPEG-TS H.264+AAC)': {
      'mimes': ['video/vnd.dlna.mpeg-tts', 'video/mp2t'],
      'matching': entries.where((e) => e.contains('mpeg-tts') || e.contains('mp2t') || e.contains('mpegts')).toList(),
    },
    'M5/M6 (HLS Playlists)': {
      'mimes': ['application/vnd.apple.mpegurl', 'application/x-mpegurl'],
      'matching': entries.where((e) => e.toLowerCase().contains('mpegurl') || e.toLowerCase().contains('hls')).toList(),
    },
    'M7_MP3 (Audio)': {
      'mimes': ['audio/mpeg', 'audio/mp3'],
      'matching': entries.where((e) => e.contains('audio/mpeg') || e.contains('audio/mp3')).toList(),
    },
    'M7_M4A (AAC Audio)': {
      'mimes': ['audio/mp4', 'audio/aac', 'audio/x-m4a'],
      'matching': entries.where((e) => e.contains('audio/mp4') || e.contains('audio/aac') || e.contains('audio/x-m4a')).toList(),
    },
    'M7_FLAC (Audio)': {
      'mimes': ['audio/flac', 'audio/x-flac'],
      'matching': entries.where((e) => e.contains('audio/flac') || e.contains('audio/x-flac')).toList(),
    },
  };

  print('\n=== Format Sink Mapping Analysis ===');
  final mappingSummary = <String, dynamic>{};

  formatMap.forEach((name, data) {
    final matches = data['matching'] as List<String>;
    final inSink = matches.isNotEmpty;
    print('$name: ${inSink ? "ADVERTISED" : "NOT ADVERTISED"} (${matches.length} matching entries)');
    if (inSink) {
      print('  Sample: ${matches.take(3).join(", ")}');
    }
    mappingSummary[name] = {
      'advertised': inSink,
      'matching_entries_count': matches.length,
      'sample_entries': matches.take(5).toList(),
    };
  });

  final analysisFile = File('${evidenceDir.path}/sink_mapping_analysis.json');
  await analysisFile.writeAsString(JsonEncoder.withIndent('  ').convert({
    'total_sink_entries': entries.length,
    'unique_mime_types': mimeSet.toList()..sort(),
    'format_mapping': mappingSummary,
    'raw_entries': parsedEntries,
  }));
  print('\nFull analysis written to ${analysisFile.path}');

  client.close();
}
