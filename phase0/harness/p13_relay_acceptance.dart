import 'dart:io';
import 'dart:convert';
import 'dart:async';
import 'dart_range_server.dart';

const controlUrl = 'http://192.168.1.45:1073/AVTransport/cfed7b5e-5241-edc7-e121-947b9be7e6ca/control.xml';
const tvHost = '192.168.1.45';
const kaliHost = '192.168.1.42';
const relayPort = 8095;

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

class RelayConfigTest {
  final String id;
  final String name;
  final bool dlnaHeaders;
  final bool headAllowed;

  RelayConfigTest({
    required this.id,
    required this.name,
    required this.dlnaHeaders,
    required this.headAllowed,
  });
}

void main() async {
  final evidenceDir = Directory('/home/kali/zc/phase0/evidence/P0-13');
  if (!evidenceDir.existsSync()) evidenceDir.createSync(recursive: true);

  final logFile = File('${evidenceDir.path}/p13_execution.log');
  final logSink = logFile.openWrite(mode: FileMode.write);

  void log(String s) {
    print(s);
    logSink.writeln(s);
  }

  log('================================================================');
  log('Zinc Cast P0-13: Local Media Relay Acceptance (D12, V7)');
  log('Target TV: $tvHost (LG 43NANO79TND)');
  log('Date: ${DateTime.now().toUtc().toIso8601String()}');
  log('================================================================\n');

  // Start Dart Range Server on 192.168.1.42:8095
  log('Starting Dart Range Server isolate on $kaliHost:$relayPort...');
  final server = await startDartRangeServer(host: kaliHost, port: relayPort);
  log('Dart Range Server running at http://${server.host}:${server.port}');

  const token = 'p13-token-c8d1';
  const m1Path = '/home/kali/zc/phase0/media/M1_1080p_h264_aac.mp4';
  await server.registerAsset(
    token: token,
    filePath: m1Path,
    mimeType: 'video/mp4',
  );
  final mediaUrl = 'http://$kaliHost:$relayPort/$token/M1_1080p_h264_aac.mp4';
  log('Registered M1 under token $token. URL: $mediaUrl\n');

  final configs = [
    RelayConfigTest(
      id: 'CFG_1',
      name: 'DLNA Headers ON, HEAD Allowed (200)',
      dlnaHeaders: true,
      headAllowed: true,
    ),
    RelayConfigTest(
      id: 'CFG_2',
      name: 'DLNA Headers ON, HEAD Rejected (405)',
      dlnaHeaders: true,
      headAllowed: false,
    ),
    RelayConfigTest(
      id: 'CFG_3',
      name: 'DLNA Headers OFF, HEAD Allowed (200)',
      dlnaHeaders: false,
      headAllowed: true,
    ),
    RelayConfigTest(
      id: 'CFG_4',
      name: 'DLNA Headers OFF, HEAD Rejected (405)',
      dlnaHeaders: false,
      headAllowed: false,
    ),
  ];

  final client = HttpClient()..connectionTimeout = Duration(seconds: 5);
  final matrixResults = <Map<String, dynamic>>[];

  final didl = 
    '<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/">\n'
    '  <item id="M1_Relay" parentID="0" restricted="1">\n'
    '    <dc:title>Zinc Cast Relay M1</dc:title>\n'
    '    <upnp:class>object.item.videoItem</upnp:class>\n'
    '    <res protocolInfo="http-get:*:video/mp4:*">$mediaUrl</res>\n'
    '  </item>\n'
    '</DIDL-Lite>';

  final escapedDidl = didl
      .replaceAll('&', '&amp;')
      .replaceAll('<', '&lt;')
      .replaceAll('>', '&gt;')
      .replaceAll('"', '&quot;');

  for (final cfg in configs) {
    log('----------------------------------------------------------------');
    log('Testing Config ${cfg.id}: ${cfg.name}');
    log('Setting server options: dlnaHeaders=${cfg.dlnaHeaders}, headAllowed=${cfg.headAllowed}');
    await server.setOptions(dlnaHeaders: cfg.dlnaHeaders, headAllowed: cfg.headAllowed);
    await Future.delayed(Duration(milliseconds: 500));

    // 1. SetAVTransportURI
    final setUriBody = 
      '<u:SetAVTransportURI xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">\r\n'
      '  <InstanceID>0</InstanceID>\r\n'
      '  <CurrentURI>$mediaUrl</CurrentURI>\r\n'
      '  <CurrentURIMetaData>$escapedDidl</CurrentURIMetaData>\r\n'
      '</u:SetAVTransportURI>';

    final setUriResp = await sendSoap(client: client, action: 'SetAVTransportURI', bodyXml: setUriBody);
    final setUriHttp = setUriResp['statusCode'] as int;
    final setUriErr = extractTag(setUriResp['xml'], 'errorCode') ?? '0';
    log('SetAVTransportURI: HTTP $setUriHttp, UPnP Error: $setUriErr');

    bool plays = false;
    bool seekMidOk = false;
    bool seekEndOk = false;
    String midRelTime = '';
    String endRelTime = '';

    if (setUriHttp == 200) {
      // 2. Play
      final playBody = 
        '<u:Play xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">\r\n'
        '  <InstanceID>0</InstanceID>\r\n'
        '  <Speed>1</Speed>\r\n'
        '</u:Play>';
      final playResp = await sendSoap(client: client, action: 'Play', bodyXml: playBody);
      final playHttp = playResp['statusCode'] as int;
      final playErr = extractTag(playResp['xml'], 'errorCode') ?? '0';
      log('Play Action: HTTP $playHttp, UPnP Error: $playErr');

      // Poll state for 3 seconds
      final getTransInfoBody = '<u:GetTransportInfo xmlns:u="urn:schemas-upnp-org:service:AVTransport:1"><InstanceID>0</InstanceID></u:GetTransportInfo>';
      final getPosInfoBody = '<u:GetPositionInfo xmlns:u="urn:schemas-upnp-org:service:AVTransport:1"><InstanceID>0</InstanceID></u:GetPositionInfo>';

      for (int i = 1; i <= 3; i++) {
        await Future.delayed(Duration(seconds: 1));
        final tResp = await sendSoap(client: client, action: 'GetTransportInfo', bodyXml: getTransInfoBody);
        final state = extractTag(tResp['xml'], 'CurrentTransportState') ?? 'UNKNOWN';
        log('  T+${i}s: State=$state');
        if (state == 'PLAYING') plays = true;
      }

      // 3. Seek to middle (00:00:04)
      log('Issuing Seek to 00:00:04 (Middle)...');
      final seekMidBody = 
        '<u:Seek xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">\r\n'
        '  <InstanceID>0</InstanceID>\r\n'
        '  <Unit>REL_TIME</Unit>\r\n'
        '  <Target>00:00:04</Target>\r\n'
        '</u:Seek>';
      final seekMidResp = await sendSoap(client: client, action: 'Seek', bodyXml: seekMidBody);
      final seekMidHttp = seekMidResp['statusCode'] as int;
      final seekMidErr = extractTag(seekMidResp['xml'], 'errorCode') ?? '0';
      log('Seek Mid Result: HTTP $seekMidHttp, UPnP Error: $seekMidErr');

      await Future.delayed(Duration(seconds: 2));
      final posMidResp = await sendSoap(client: client, action: 'GetPositionInfo', bodyXml: getPosInfoBody);
      midRelTime = extractTag(posMidResp['xml'], 'RelTime') ?? 'UNKNOWN';
      log('Position after Mid-Seek: RelTime=$midRelTime');
      if (seekMidHttp == 200) seekMidOk = true;

      // 4. Seek near end (00:00:08)
      log('Issuing Seek to 00:00:08 (Near End)...');
      final seekEndBody = 
        '<u:Seek xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">\r\n'
        '  <InstanceID>0</InstanceID>\r\n'
        '  <Unit>REL_TIME</Unit>\r\n'
        '  <Target>00:00:08</Target>\r\n'
        '</u:Seek>';
      final seekEndResp = await sendSoap(client: client, action: 'Seek', bodyXml: seekEndBody);
      final seekEndHttp = seekEndResp['statusCode'] as int;
      final seekEndErr = extractTag(seekEndResp['xml'], 'errorCode') ?? '0';
      log('Seek End Result: HTTP $seekEndHttp, UPnP Error: $seekEndErr');

      await Future.delayed(Duration(seconds: 2));
      final posEndResp = await sendSoap(client: client, action: 'GetPositionInfo', bodyXml: getPosInfoBody);
      endRelTime = extractTag(posEndResp['xml'], 'RelTime') ?? 'UNKNOWN';
      log('Position after End-Seek: RelTime=$endRelTime');
      if (seekEndHttp == 200) seekEndOk = true;

      // Stop
      final stopBody = '<u:Stop xmlns:u="urn:schemas-upnp-org:service:AVTransport:1"><InstanceID>0</InstanceID></u:Stop>';
      await sendSoap(client: client, action: 'Stop', bodyXml: stopBody);
    }

    final verdict = (plays && seekMidOk && seekEndOk) ? 'PASS' : (plays ? 'PARTIAL' : 'FAIL');
    log('Config ${cfg.id} Verdict: $verdict (Plays=$plays, SeekMid=$seekMidOk, SeekEnd=$seekEndOk)\n');

    matrixResults.add({
      'config_id': cfg.id,
      'name': cfg.name,
      'dlna_headers': cfg.dlnaHeaders,
      'head_allowed': cfg.headAllowed,
      'plays': plays,
      'seek_mid_ok': seekMidOk,
      'seek_end_ok': seekEndOk,
      'mid_rel_time': midRelTime,
      'end_rel_time': endRelTime,
      'verdict': verdict,
    });

    await Future.delayed(Duration(seconds: 2));
  }

  // Determine minimal working configuration
  // Search for the configuration with least headers / features that still passes
  log('================================================================');
  log('=== V7 Finding Analysis ===');
  for (final res in matrixResults) {
    log('${res['config_id']} (${res['name']}): Verdict=${res['verdict']}');
  }

  final summaryFile = File('${evidenceDir.path}/p13_results.json');
  await summaryFile.writeAsString(JsonEncoder.withIndent('  ').convert(matrixResults));
  log('\nSummary saved to ${summaryFile.path}');

  await server.stop();
  log('Dart relay server stopped cleanly.');

  await logSink.flush();
  await logSink.close();
  client.close();
}

