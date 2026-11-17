import 'dart:io';
import 'dart:convert';
import 'dart:async';

const controlUrl = 'http://192.168.1.45:1073/AVTransport/cfed7b5e-5241-edc7-e121-947b9be7e6ca/control.xml';
const m1Url = 'http://192.168.1.42:8080/M1_1080p_h264_aac.mp4';

Future<Map<String, dynamic>> sendSoap({
  required HttpClient client,
  required String action,
  required String bodyXml,
  String? saveRequestPath,
  String? saveResponsePath,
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

  if (saveRequestPath != null) {
    await File(saveRequestPath).writeAsString(envelope);
  }

  final resp = await req.close();
  final respBytes = await resp.fold<List<int>>([], (prev, elem) => prev..addAll(elem));
  final respXml = utf8.decode(respBytes);

  if (saveResponsePath != null) {
    await File(saveResponsePath).writeAsBytes(respBytes);
  }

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
  final evidenceDir = Directory('/home/kali/zc/phase0/evidence/P0-09');
  final fixturesDir = Directory('/home/kali/zc/phase0/fixtures/lg-43nano79tnd');
  final soapDir = Directory('${fixturesDir.path}/soap');
  if (!evidenceDir.existsSync()) evidenceDir.createSync(recursive: true);
  if (!soapDir.existsSync()) soapDir.createSync(recursive: true);

  final logFile = File('${evidenceDir.path}/play_acceptance.log');
  final logSink = logFile.openWrite(mode: FileMode.write);

  void log(String s) {
    print(s);
    logSink.writeln(s);
  }

  log('================================================================');
  log('Zinc Cast P0-09: SetAVTransportURI and Play Acceptance Test');
  log('Target TV: 192.168.1.45 (LG 43NANO79TND)');
  log('Media URL: $m1Url');
  log('Date: ${DateTime.now().toUtc().toIso8601String()}');
  log('================================================================\n');

  final client = HttpClient()..connectionTimeout = Duration(seconds: 5);

  // ====================================================================
  // TEST CASE (a): Empty Metadata (CurrentURIMetaData="")
  // ====================================================================
  log('--- TEST CASE (a): SetAVTransportURI with EMPTY METADATA ---');
  final setUriBodyEmpty = 
    '<u:SetAVTransportURI xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">\r\n'
    '  <InstanceID>0</InstanceID>\r\n'
    '  <CurrentURI>$m1Url</CurrentURI>\r\n'
    '  <CurrentURIMetaData></CurrentURIMetaData>\r\n'
    '</u:SetAVTransportURI>';

  final setUriEmptyResp = await sendSoap(
    client: client,
    action: 'SetAVTransportURI',
    bodyXml: setUriBodyEmpty,
    saveRequestPath: '${soapDir.path}/SetAVTransportURI-empty-request.xml',
    saveResponsePath: '${soapDir.path}/SetAVTransportURI-empty-response.xml',
  );

  log('SetAVTransportURI (Empty Metadata) Status: HTTP ${setUriEmptyResp['statusCode']}');
  final emptyErrorCode = extractTag(setUriEmptyResp['xml'], 'errorCode');
  final emptyErrorDesc = extractTag(setUriEmptyResp['xml'], 'errorDescription');
  log('  UPnP Error: ${emptyErrorCode != null ? "$emptyErrorCode ($emptyErrorDesc)" : "None"}');

  log('\nCalling Play for Case (a)...');
  final playBody = 
    '<u:Play xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">\r\n'
    '  <InstanceID>0</InstanceID>\r\n'
    '  <Speed>1</Speed>\r\n'
    '</u:Play>';

  final playEmptyResp = await sendSoap(
    client: client,
    action: 'Play',
    bodyXml: playBody,
    saveRequestPath: '${soapDir.path}/Play-empty-request.xml',
    saveResponsePath: '${soapDir.path}/Play-empty-response.xml',
  );
  log('Play (Empty Metadata) Status: HTTP ${playEmptyResp['statusCode']}');

  // Check state briefly
  await Future.delayed(Duration(seconds: 2));
  final getTransInfoBody = 
    '<u:GetTransportInfo xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">\r\n'
    '  <InstanceID>0</InstanceID>\r\n'
    '</u:GetTransportInfo>';

  final infoRespEmpty = await sendSoap(
    client: client,
    action: 'GetTransportInfo',
    bodyXml: getTransInfoBody,
  );
  final stateEmpty = extractTag(infoRespEmpty['xml'], 'CurrentTransportState');
  final statusEmpty = extractTag(infoRespEmpty['xml'], 'CurrentTransportStatus');
  log('State after Empty Metadata Play: $stateEmpty (Status: $statusEmpty)');

  // Stop Case (a)
  log('Stopping playback for Case (a)...');
  final stopBody = 
    '<u:Stop xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">\r\n'
    '  <InstanceID>0</InstanceID>\r\n'
    '</u:Stop>';
  await sendSoap(
    client: client,
    action: 'Stop',
    bodyXml: stopBody,
  );
  await Future.delayed(Duration(seconds: 2));

  // ====================================================================
  // TEST CASE (b): Full DIDL-Lite Metadata
  // ====================================================================
  log('\n--- TEST CASE (b): SetAVTransportURI with FULL DIDL-LITE METADATA ---');

  const rawDidl = 
    '<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/">\n'
    '  <item id="1" parentID="0" restricted="1">\n'
    '    <dc:title>Zinc Cast M1 Acceptance Test</dc:title>\n'
    '    <upnp:class>object.item.videoItem</upnp:class>\n'
    '    <res protocolInfo="http-get:*:video/mp4:DLNA.ORG_PN=AVC_MP4_BL_CIF15_AAC_520;DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000">http://192.168.1.42:8080/M1_1080p_h264_aac.mp4</res>\n'
    '  </item>\n'
    '</DIDL-Lite>';

  final escapedDidl = rawDidl
      .replaceAll('&', '&amp;')
      .replaceAll('<', '&lt;')
      .replaceAll('>', '&gt;')
      .replaceAll('"', '&quot;');

  final setUriBodyFull = 
    '<u:SetAVTransportURI xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">\r\n'
    '  <InstanceID>0</InstanceID>\r\n'
    '  <CurrentURI>$m1Url</CurrentURI>\r\n'
    '  <CurrentURIMetaData>$escapedDidl</CurrentURIMetaData>\r\n'
    '</u:SetAVTransportURI>';

  final setUriFullResp = await sendSoap(
    client: client,
    action: 'SetAVTransportURI',
    bodyXml: setUriBodyFull,
    saveRequestPath: '${soapDir.path}/SetAVTransportURI-full-request.xml',
    saveResponsePath: '${soapDir.path}/SetAVTransportURI-full-response.xml',
  );

  log('SetAVTransportURI (Full DIDL-Lite) Status: HTTP ${setUriFullResp['statusCode']}');

  log('Calling Play for Case (b)...');
  final playFullResp = await sendSoap(
    client: client,
    action: 'Play',
    bodyXml: playBody,
    saveRequestPath: '${soapDir.path}/Play-full-request.xml',
    saveResponsePath: '${soapDir.path}/Play-full-response.xml',
  );
  log('Play (Full DIDL-Lite) Status: HTTP ${playFullResp['statusCode']}');

  // ====================================================================
  // Polling GetTransportInfo & GetPositionInfo
  // ====================================================================
  log('\n--- Polling GetTransportInfo & GetPositionInfo every second (up to 60s) ---');
  final getPosInfoBody = 
    '<u:GetPositionInfo xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">\r\n'
    '  <InstanceID>0</InstanceID>\r\n'
    '</u:GetPositionInfo>';

  bool reachedPlaying = false;
  bool positionAdvanced = false;
  String lastRelTime = '00:00:00';
  int secondsPlaying = 0;

  for (int s = 1; s <= 60; s++) {
    final tResp = await sendSoap(
      client: client,
      action: 'GetTransportInfo',
      bodyXml: getTransInfoBody,
      saveRequestPath: (s == 1) ? '${soapDir.path}/GetTransportInfo-request.xml' : null,
      saveResponsePath: (s == 1) ? '${soapDir.path}/GetTransportInfo-response.xml' : null,
    );
    final pResp = await sendSoap(
      client: client,
      action: 'GetPositionInfo',
      bodyXml: getPosInfoBody,
      saveRequestPath: (s == 1) ? '${soapDir.path}/GetPositionInfo-request.xml' : null,
      saveResponsePath: (s == 1) ? '${soapDir.path}/GetPositionInfo-response.xml' : null,
    );

    final state = extractTag(tResp['xml'], 'CurrentTransportState') ?? 'UNKNOWN';
    final status = extractTag(tResp['xml'], 'CurrentTransportStatus') ?? 'UNKNOWN';
    final trackDur = extractTag(pResp['xml'], 'TrackDuration') ?? '00:00:00';
    final relTime = extractTag(pResp['xml'], 'RelTime') ?? '00:00:00';

    log('T+${s}s: State=$state, Status=$status, RelTime=$relTime, Duration=$trackDur');

    if (state == 'PLAYING') {
      reachedPlaying = true;
      secondsPlaying++;
      if (relTime != lastRelTime && relTime != '00:00:00') {
        positionAdvanced = true;
      }
      lastRelTime = relTime;
    }

    if (state == 'STOPPED' && reachedPlaying && s > 12) {
      log('Playback ended naturally (asset duration 10s reached).');
      break;
    }

    await Future.delayed(Duration(seconds: 1));
  }

  log('\nStopping playback...');
  final stopResp = await sendSoap(
    client: client,
    action: 'Stop',
    bodyXml: stopBody,
    saveRequestPath: '${soapDir.path}/Stop-request.xml',
    saveResponsePath: '${soapDir.path}/Stop-response.xml',
  );
  log('Stop Status: HTTP ${stopResp['statusCode']}');

  log('\n================================================================');
  log('P0-09 Acceptance Summary:');
  log('Case (a) Empty Metadata: SetAVTransportURI HTTP ${setUriEmptyResp['statusCode']}, Play HTTP ${playEmptyResp['statusCode']}, State: $stateEmpty');
  log('Case (b) Full Metadata: SetAVTransportURI HTTP ${setUriFullResp['statusCode']}, Play HTTP ${playFullResp['statusCode']}');
  log('Reached PLAYING State: $reachedPlaying');
  log('Position Advanced: $positionAdvanced (Max observed RelTime: $lastRelTime)');
  log('Visual Observation: PENDING physical human observation (never inferred from SOAP)');
  log('Phase 0 LG Acceptance Status: ${reachedPlaying && positionAdvanced ? "SOAP VERIFIED PASS (Visual Observation Pending)" : "FAILED"}');
  log('================================================================');

  await logSink.flush();
  await logSink.close();
  client.close();
}

