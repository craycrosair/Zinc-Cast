import 'dart:io';
import 'dart:convert';
import 'dart:async';

const controlUrl = 'http://192.168.1.45:1073/AVTransport/cfed7b5e-5241-edc7-e121-947b9be7e6ca/control.xml';
const baseMediaUrl = 'http://192.168.1.42:8080';

class TestCase {
  final String testId;
  final String mediaId;
  final String name;
  final String relativeUri;
  final String mimeType;
  final String protocolInfo;
  final String upnpClass;

  TestCase({
    required this.testId,
    required this.mediaId,
    required this.name,
    required this.relativeUri,
    required this.mimeType,
    required this.protocolInfo,
    this.upnpClass = 'object.item.videoItem',
  });
}

Future<Map<String, dynamic>> sendSoap({
  required HttpClient client,
  required String action,
  required String bodyXml,
}) async {
  final envelope = 
    '<?xml version="1.0" encoding="utf-8"?>\r\n'
    '<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">\r\n'
    '  <s:Body>\r\n'
    '    $bodyXml\r\n'
    '  </s:Body>\r\n'
    '</s:Envelope>\r\n';

  final req = await client.postUrl(Uri.parse(controlUrl));
  req.headers.set('Content-Type', 'text/xml; charset="utf-8"');
  req.headers.set('SOAPAction', '"urn:schemas-upnp-org:service:AVTransport:1#$action"');
  final reqBytes = utf8.encode(envelope);
  req.headers.set('Content-Length', reqBytes.length.toString());
  req.add(reqBytes);

  final resp = await req.close();
  final respBytes = await resp.fold<List<int>>([], (prev, elem) => prev..addAll(elem));
  final respXml = utf8.decode(respBytes);

  return {
    'statusCode': resp.statusCode,
    'xml': respXml,
  };
}

String? extractTag(String xml, String tag) {
  final m = RegExp('<$tag(?:\\s+[^>]*)?>([\\s\\S]*?)</$tag>').firstMatch(xml);
  return m?.group(1)?.trim();
}

void main() async {
  final evidenceDir = Directory('/home/kali/zc/phase0/evidence/P0-10');
  if (!evidenceDir.existsSync()) evidenceDir.createSync(recursive: true);

  final logFile = File('${evidenceDir.path}/format_matrix.log');
  final logSink = logFile.openWrite(mode: FileMode.write);

  void log(String s) {
    print(s);
    logSink.writeln(s);
  }

  log('================================================================');
  log('Zinc Cast P0-10: Format Matrix Execution (M2–M7)');
  log('Target TV: 192.168.1.45 (LG 43NANO79TND)');
  log('Date: ${DateTime.now().toUtc().toIso8601String()}');
  log('================================================================\n');

  final testCases = [
    TestCase(
      testId: 'D07',
      mediaId: 'M2',
      name: '4K MP4 HEVC',
      relativeUri: 'M2_4k_hevc_aac.mp4',
      mimeType: 'video/mp4',
      protocolInfo: 'http-get:*:video/mp4:*',
    ),
    TestCase(
      testId: 'D08',
      mediaId: 'M3',
      name: '1080p MKV H.264',
      relativeUri: 'M3_1080p_h264_aac.mkv',
      mimeType: 'video/x-matroska',
      protocolInfo: 'http-get:*:video/x-matroska:*',
    ),
    TestCase(
      testId: 'D09',
      mediaId: 'M4',
      name: 'Continuous MPEG-TS H.264',
      relativeUri: 'M4_continuous_h264_aac.ts',
      mimeType: 'video/vnd.dlna.mpeg-tts',
      protocolInfo: 'http-get:*:video/vnd.dlna.mpeg-tts:*',
    ),
    TestCase(
      testId: 'D10_media',
      mediaId: 'M5',
      name: 'HLS Media Playlist',
      relativeUri: 'M5_hls/media.m3u8',
      mimeType: 'application/vnd.apple.mpegurl',
      protocolInfo: 'http-get:*:application/vnd.apple.mpegurl:*',
    ),
    TestCase(
      testId: 'D10_master',
      mediaId: 'M6',
      name: 'HLS Master Playlist',
      relativeUri: 'M6_hls_master/master.m3u8',
      mimeType: 'application/vnd.apple.mpegurl',
      protocolInfo: 'http-get:*:application/vnd.apple.mpegurl:*',
    ),
    TestCase(
      testId: 'D11_mp3',
      mediaId: 'M7_MP3',
      name: 'MP3 Audio',
      relativeUri: 'M7_audio_sample.mp3',
      mimeType: 'audio/mpeg',
      protocolInfo: 'http-get:*:audio/mpeg:DLNA.ORG_PN=MP3',
      upnpClass: 'object.item.audioItem.musicTrack',
    ),
    TestCase(
      testId: 'D11_m4a',
      mediaId: 'M7_M4A',
      name: 'AAC / M4A Audio',
      relativeUri: 'M7_audio_sample.m4a',
      mimeType: 'audio/mp4',
      protocolInfo: 'http-get:*:audio/mp4:DLNA.ORG_PN=AAC_ISO_320',
      upnpClass: 'object.item.audioItem.musicTrack',
    ),
    TestCase(
      testId: 'D11_flac',
      mediaId: 'M7_FLAC',
      name: 'FLAC Audio',
      relativeUri: 'M7_audio_sample.flac',
      mimeType: 'audio/flac',
      protocolInfo: 'http-get:*:audio/flac:*',
      upnpClass: 'object.item.audioItem.musicTrack',
    ),
  ];

  final client = HttpClient()..connectionTimeout = Duration(seconds: 5);
  final matrixRows = <Map<String, dynamic>>[];

  for (final tc in testCases) {
    log('\n----------------------------------------------------------------');
    log('Running Test ${tc.testId}: ${tc.name} (${tc.mediaId})');
    final mediaUrl = '$baseMediaUrl/${tc.relativeUri}';
    log('Media URL: $mediaUrl');
    log('protocolInfo: ${tc.protocolInfo}');

    final didl = 
      '<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/">\n'
      '  <item id="${tc.mediaId}" parentID="0" restricted="1">\n'
      '    <dc:title>Zinc Cast ${tc.name}</dc:title>\n'
      '    <upnp:class>${tc.upnpClass}</upnp:class>\n'
      '    <res protocolInfo="${tc.protocolInfo}">$mediaUrl</res>\n'
      '  </item>\n'
      '</DIDL-Lite>';

    final escapedDidl = didl
        .replaceAll('&', '&amp;')
        .replaceAll('<', '&lt;')
        .replaceAll('>', '&gt;')
        .replaceAll('"', '&quot;');

    // 1. SetAVTransportURI
    final setUriBody = 
      '<u:SetAVTransportURI xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">\r\n'
      '  <InstanceID>0</InstanceID>\r\n'
      '  <CurrentURI>$mediaUrl</CurrentURI>\r\n'
      '  <CurrentURIMetaData>$escapedDidl</CurrentURIMetaData>\r\n'
      '</u:SetAVTransportURI>';

    final setUriResp = await sendSoap(client: client, action: 'SetAVTransportURI', bodyXml: setUriBody);
    final setUriHttp = setUriResp['statusCode'] as int;
    final setUriErrCode = extractTag(setUriResp['xml'], 'errorCode') ?? '0';
    final setUriErrDesc = extractTag(setUriResp['xml'], 'errorDescription') ?? 'None';
    log('SetAVTransportURI Result: HTTP $setUriHttp, UPnP Error: $setUriErrCode ($setUriErrDesc)');

    int playHttp = 0;
    String playErrCode = '0';
    String finalState = 'UNKNOWN';
    String finalRelTime = '00:00:00';
    bool reachedPlaying = false;

    if (setUriHttp == 200) {
      // 2. Play
      final playBody = 
        '<u:Play xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">\r\n'
        '  <InstanceID>0</InstanceID>\r\n'
        '  <Speed>1</Speed>\r\n'
        '</u:Play>';

      final playResp = await sendSoap(client: client, action: 'Play', bodyXml: playBody);
      playHttp = playResp['statusCode'] as int;
      playErrCode = extractTag(playResp['xml'], 'errorCode') ?? '0';
      final playErrDesc = extractTag(playResp['xml'], 'errorDescription') ?? 'None';
      log('Play Result: HTTP $playHttp, UPnP Error: $playErrCode ($playErrDesc)');

      // Poll state for 5 seconds
      final getTransInfoBody = 
        '<u:GetTransportInfo xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">\r\n'
        '  <InstanceID>0</InstanceID>\r\n'
        '</u:GetTransportInfo>';
      final getPosInfoBody = 
        '<u:GetPositionInfo xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">\r\n'
        '  <InstanceID>0</InstanceID>\r\n'
        '</u:GetPositionInfo>';

      for (int i = 1; i <= 5; i++) {
        await Future.delayed(Duration(seconds: 1));
        final tResp = await sendSoap(client: client, action: 'GetTransportInfo', bodyXml: getTransInfoBody);
        final pResp = await sendSoap(client: client, action: 'GetPositionInfo', bodyXml: getPosInfoBody);
        final state = extractTag(tResp['xml'], 'CurrentTransportState') ?? 'UNKNOWN';
        final relTime = extractTag(pResp['xml'], 'RelTime') ?? '00:00:00';
        log('  T+${i}s: State=$state, RelTime=$relTime');
        finalState = state;
        finalRelTime = relTime;
        if (state == 'PLAYING') reachedPlaying = true;
      }

      // Stop
      final stopBody = 
        '<u:Stop xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">\r\n'
        '  <InstanceID>0</InstanceID>\r\n'
        '</u:Stop>';
      await sendSoap(client: client, action: 'Stop', bodyXml: stopBody);
    } else {
      finalState = 'FAILED_AT_SET_URI';
    }

    final verdict = (setUriHttp == 200 && playHttp == 200 && (reachedPlaying || finalState == 'PLAYING' || finalState == 'STOPPED')) ? 'PASS' : 'FAIL';
    log('Verdict for ${tc.name}: $verdict (Final State: $finalState, RelTime: $finalRelTime)');

    matrixRows.add({
      'test_id': tc.testId,
      'renderer': 'LG 43NANO79TND',
      'firmware': '04.64.00',
      'media_id': tc.mediaId,
      'container_codec': tc.name,
      'metadata_variant': 'full_didl_lite',
      'action_result_http': setUriHttp,
      'action_result_upnp': setUriErrCode,
      'final_transport_state': finalState,
      'on_screen_result': 'PENDING_OBSERVATION',
      'verdict': verdict,
    });

    await Future.delayed(Duration(seconds: 2));
  }

  // Save JSON summary
  final jsonOut = File('${evidenceDir.path}/format_matrix_results.json');
  await jsonOut.writeAsString(JsonEncoder.withIndent('  ').convert(matrixRows));
  log('\nSummary saved to ${jsonOut.path}');

  await logSink.flush();
  await logSink.close();
  client.close();
}

