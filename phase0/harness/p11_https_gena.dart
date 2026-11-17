import 'dart:io';
import 'dart:convert';
import 'dart:async';

const controlUrl = 'http://192.168.1.45:1073/AVTransport/cfed7b5e-5241-edc7-e121-947b9be7e6ca/control.xml';
const eventUrlPath = '/AVTransport/cfed7b5e-5241-edc7-e121-947b9be7e6ca/event.xml';
const tvHost = '192.168.1.45';
const tvPort = 1073;

const kaliHost = '192.168.1.42';
const callbackPort = 8088;
const callbackUrl = 'http://$kaliHost:$callbackPort/callback';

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

Future<String> sendRawHttp({
  required String host,
  required int port,
  required String requestString,
}) async {
  final socket = await Socket.connect(host, port, timeout: Duration(seconds: 5));
  socket.write(requestString);
  await socket.flush();

  final sb = StringBuffer();
  final completer = Completer<String>();

  socket.listen(
    (chunk) {
      sb.write(utf8.decode(chunk, allowMalformed: true));
    },
    onDone: () {
      if (!completer.isCompleted) completer.complete(sb.toString());
    },
    onError: (e) {
      if (!completer.isCompleted) completer.completeError(e);
    },
  );

  // Fallback timeout
  Timer(Duration(seconds: 3), () {
    if (!completer.isCompleted) {
      socket.destroy();
      completer.complete(sb.toString());
    }
  });

  return completer.future;
}

void main() async {
  final evidenceDir = Directory('/home/kali/zc/phase0/evidence/P0-11');
  if (!evidenceDir.existsSync()) evidenceDir.createSync(recursive: true);

  final logFile = File('${evidenceDir.path}/p11_execution.log');
  final logSink = logFile.openWrite(mode: FileMode.write);

  void log(String s) {
    print(s);
    logSink.writeln(s);
  }

  log('================================================================');
  log('Zinc Cast P0-11: Stretch HTTPS (D20, V6) & GENA (D17, V8)');
  log('Target TV: $tvHost:$tvPort (LG 43NANO79TND)');
  log('Date: ${DateTime.now().toUtc().toIso8601String()}');
  log('================================================================\n');

  final client = HttpClient()..connectionTimeout = Duration(seconds: 5);
  final summary = <String, dynamic>{};

  // -------------------------------------------------------------------------
  // Part 1: D20 & V6 - HTTPS Playback Acceptance
  // -------------------------------------------------------------------------
  log('=== PART 1: D20 / V6 — Public HTTPS Playback Acceptance ===');
  const httpsUrl = 'https://interactive-examples.mdn.mozilla.net/media/cc0-videos/flower.mp4';
  log('Target HTTPS URL: $httpsUrl');

  final didlHttps = 
    '<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/">\n'
    '  <item id="https_test_01" parentID="0" restricted="1">\n'
    '    <dc:title>MDN Flower HTTPS Test</dc:title>\n'
    '    <upnp:class>object.item.videoItem</upnp:class>\n'
    '    <res protocolInfo="http-get:*:video/mp4:*">$httpsUrl</res>\n'
    '  </item>\n'
    '</DIDL-Lite>';

  final escapedDidl = didlHttps
      .replaceAll('&', '&amp;')
      .replaceAll('<', '&lt;')
      .replaceAll('>', '&gt;')
      .replaceAll('"', '&quot;');

  final setUriBody = 
    '<u:SetAVTransportURI xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">\r\n'
    '  <InstanceID>0</InstanceID>\r\n'
    '  <CurrentURI>$httpsUrl</CurrentURI>\r\n'
    '  <CurrentURIMetaData>$escapedDidl</CurrentURIMetaData>\r\n'
    '</u:SetAVTransportURI>';

  log('Sending SetAVTransportURI with HTTPS URL...');
  final setUriResp = await sendSoap(client: client, action: 'SetAVTransportURI', bodyXml: setUriBody);
  final setUriHttp = setUriResp['statusCode'] as int;
  final setUriErrCode = extractTag(setUriResp['xml'], 'errorCode') ?? '0';
  final setUriErrDesc = extractTag(setUriResp['xml'], 'errorDescription') ?? 'None';
  log('SetAVTransportURI Result: HTTP $setUriHttp, UPnP Error: $setUriErrCode ($setUriErrDesc)');

  int playHttp = 0;
  String playErrCode = '0';
  String playErrDesc = 'None';
  String httpsFinalState = 'UNKNOWN';
  String httpsFinalRelTime = '00:00:00';
  bool httpsReachedPlaying = false;

  if (setUriHttp == 200) {
    final playBody = 
      '<u:Play xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">\r\n'
      '  <InstanceID>0</InstanceID>\r\n'
      '  <Speed>1</Speed>\r\n'
      '</u:Play>';
    log('Sending Play action...');
    final playResp = await sendSoap(client: client, action: 'Play', bodyXml: playBody);
    playHttp = playResp['statusCode'] as int;
    playErrCode = extractTag(playResp['xml'], 'errorCode') ?? '0';
    playErrDesc = extractTag(playResp['xml'], 'errorDescription') ?? 'None';
    log('Play Result: HTTP $playHttp, UPnP Error: $playErrCode ($playErrDesc)');

    // Poll for 6 seconds
    final getTransInfoBody = 
      '<u:GetTransportInfo xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">\r\n'
      '  <InstanceID>0</InstanceID>\r\n'
      '</u:GetTransportInfo>';
    final getPosInfoBody = 
      '<u:GetPositionInfo xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">\r\n'
      '  <InstanceID>0</InstanceID>\r\n'
      '</u:GetPositionInfo>';

    for (int i = 1; i <= 6; i++) {
      await Future.delayed(Duration(seconds: 1));
      final tResp = await sendSoap(client: client, action: 'GetTransportInfo', bodyXml: getTransInfoBody);
      final pResp = await sendSoap(client: client, action: 'GetPositionInfo', bodyXml: getPosInfoBody);
      final state = extractTag(tResp['xml'], 'CurrentTransportState') ?? 'UNKNOWN';
      final relTime = extractTag(pResp['xml'], 'RelTime') ?? '00:00:00';
      log('  HTTPS T+${i}s: State=$state, RelTime=$relTime');
      httpsFinalState = state;
      httpsFinalRelTime = relTime;
      if (state == 'PLAYING') httpsReachedPlaying = true;
    }

    // Stop
    final stopBody = 
      '<u:Stop xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">\r\n'
      '  <InstanceID>0</InstanceID>\r\n'
      '</u:Stop>';
    await sendSoap(client: client, action: 'Stop', bodyXml: stopBody);
  }

  final httpsVerdict = (setUriHttp == 200 && playHttp == 200 && httpsReachedPlaying) ? 'PASS' : 'FAIL';
  log('D20/V6 Verdict: $httpsVerdict (Final State: $httpsFinalState, RelTime: $httpsFinalRelTime)');

  summary['D20_https'] = {
    'target_url': httpsUrl,
    'set_uri_http': setUriHttp,
    'set_uri_upnp_code': setUriErrCode,
    'set_uri_upnp_desc': setUriErrDesc,
    'play_http': playHttp,
    'play_upnp_code': playErrCode,
    'play_upnp_desc': playErrDesc,
    'reached_playing': httpsReachedPlaying,
    'final_state': httpsFinalState,
    'final_rel_time': httpsFinalRelTime,
    'verdict': httpsVerdict,
  };

  await Future.delayed(Duration(seconds: 2));

  // -------------------------------------------------------------------------
  // Part 2: D17 & V8 - UPnP GENA Eventing Acceptance
  // -------------------------------------------------------------------------
  log('\n=== PART 2: D17 / V8 — UPnP GENA Eventing Acceptance ===');

  // Start HTTP callback listener
  log('Starting HTTP callback server on $kaliHost:$callbackPort...');
  final callbackServer = await HttpServer.bind(kaliHost, callbackPort);
  log('Callback server listening on ${callbackServer.address.address}:${callbackServer.port}');

  final receivedEvents = <Map<String, dynamic>>[];
  callbackServer.listen((HttpRequest req) async {
    log('>>> Incoming HTTP request: ${req.method} ${req.uri.path}');
    final headers = <String, String>{};
    req.headers.forEach((name, values) {
      headers[name] = values.join(', ');
    });

    final bodyBytes = await req.fold<List<int>>([], (prev, elem) => prev..addAll(elem));
    final bodyStr = utf8.decode(bodyBytes);

    receivedEvents.add({
      'timestamp': DateTime.now().toUtc().toIso8601String(),
      'method': req.method,
      'path': req.uri.path,
      'headers': headers,
      'body': bodyStr,
    });

    log('    Headers: NT=${headers['nt']}, NTS=${headers['nts']}, SID=${headers['sid']}, SEQ=${headers['seq']}');
    log('    Body length: ${bodyStr.length} chars');

    // UPnP GENA specifies response to NOTIFY must be 200 OK
    req.response.statusCode = HttpStatus.ok;
    await req.response.close();
  });

  // Step 2.1: Send initial SUBSCRIBE
  log('\nSending GENA SUBSCRIBE to $tvHost:$tvPort$eventUrlPath...');
  final subReq = 
    'SUBSCRIBE $eventUrlPath HTTP/1.1\r\n'
    'Host: $tvHost:$tvPort\r\n'
    'CALLBACK: <$callbackUrl>\r\n'
    'NT: upnp:event\r\n'
    'TIMEOUT: Second-300\r\n'
    '\r\n';

  final subRespRaw = await sendRawHttp(host: tvHost, port: tvPort, requestString: subReq);
  log('SUBSCRIBE Response:\n$subRespRaw');

  // Parse SID and TIMEOUT from response
  final sidMatch = RegExp(r'[sS][iI][dD]:\s*([^\r\n]+)').firstMatch(subRespRaw);
  final timeoutMatch = RegExp(r'[tT][iI][mM][eE][oO][uU][tT]:\s*([^\r\n]+)').firstMatch(subRespRaw);
  final sid = sidMatch?.group(1)?.trim();
  final subTimeout = timeoutMatch?.group(1)?.trim();

  log('Parsed Subscription: SID=$sid, TIMEOUT=$subTimeout');

  // Wait 3 seconds for initial SEQ 0 event
  log('Waiting 3s for initial NOTIFY event (SEQ 0)...');
  await Future.delayed(Duration(seconds: 3));

  // Step 2.2: Trigger state change (SetAVTransportURI + Play M1) to verify event generation
  log('\nTriggering playback of M1 to generate state transition events...');
  const m1Url = 'http://192.168.1.42:8080/M1_1080p_h264_aac.mp4';
  final didlM1 = 
    '<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/">\n'
    '  <item id="M1" parentID="0" restricted="1">\n'
    '    <dc:title>Zinc Cast M1</dc:title>\n'
    '    <upnp:class>object.item.videoItem</upnp:class>\n'
    '    <res protocolInfo="http-get:*:video/mp4:*">$m1Url</res>\n'
    '  </item>\n'
    '</DIDL-Lite>';
  final escapedM1 = didlM1.replaceAll('&', '&amp;').replaceAll('<', '&lt;').replaceAll('>', '&gt;').replaceAll('"', '&quot;');

  final setM1Body = 
    '<u:SetAVTransportURI xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">\r\n'
    '  <InstanceID>0</InstanceID>\r\n'
    '  <CurrentURI>$m1Url</CurrentURI>\r\n'
    '  <CurrentURIMetaData>$escapedM1</CurrentURIMetaData>\r\n'
    '</u:SetAVTransportURI>';

  await sendSoap(client: client, action: 'SetAVTransportURI', bodyXml: setM1Body);
  await sendSoap(client: client, action: 'Play', bodyXml: '<u:Play xmlns:u="urn:schemas-upnp-org:service:AVTransport:1"><InstanceID>0</InstanceID><Speed>1</Speed></u:Play>');

  log('Waiting 3s during PLAYING...');
  await Future.delayed(Duration(seconds: 3));

  await sendSoap(client: client, action: 'Pause', bodyXml: '<u:Pause xmlns:u="urn:schemas-upnp-org:service:AVTransport:1"><InstanceID>0</InstanceID></u:Pause>');
  log('Waiting 2s during PAUSED_PLAYBACK...');
  await Future.delayed(Duration(seconds: 2));

  await sendSoap(client: client, action: 'Stop', bodyXml: '<u:Stop xmlns:u="urn:schemas-upnp-org:service:AVTransport:1"><InstanceID>0</InstanceID></u:Stop>');
  log('Waiting 2s during STOPPED...');
  await Future.delayed(Duration(seconds: 2));

  // Step 2.3: Test Subscription Renewal
  String renewRespRaw = '';
  if (sid != null) {
    log('\nTesting Subscription Renewal (SUBSCRIBE with SID)...');
    final renewReq = 
      'SUBSCRIBE $eventUrlPath HTTP/1.1\r\n'
      'Host: $tvHost:$tvPort\r\n'
      'SID: $sid\r\n'
      'TIMEOUT: Second-300\r\n'
      '\r\n';
    renewRespRaw = await sendRawHttp(host: tvHost, port: tvPort, requestString: renewReq);
    log('Renewal Response:\n$renewRespRaw');

    // Step 2.4: Unsubscribe
    log('\nTesting UNSUBSCRIBE...');
    final unsubReq = 
      'UNSUBSCRIBE $eventUrlPath HTTP/1.1\r\n'
      'Host: $tvHost:$tvPort\r\n'
      'SID: $sid\r\n'
      '\r\n';
    final unsubRespRaw = await sendRawHttp(host: tvHost, port: tvPort, requestString: unsubReq);
    log('UNSUBSCRIBE Response:\n$unsubRespRaw');
  }

  // Close callback server
  await callbackServer.close(force: true);
  log('HTTP callback server closed.');

  final genaSubOk = subRespRaw.contains('200 OK') && sid != null;
  final genaEventsCount = receivedEvents.length;
  final genaRenewOk = renewRespRaw.contains('200 OK');
  final genaVerdict = (genaSubOk && genaEventsCount > 0) ? 'PASS' : 'FAIL';

  log('\n=== D17 / V8 GENA Summary ===');
  log('Subscription Success: $genaSubOk (SID: $sid)');
  log('Events Received: $genaEventsCount');
  log('Renewal Success: $genaRenewOk');
  log('GENA Verdict: $genaVerdict');

  summary['D17_V8_gena'] = {
    'subscription_response': subRespRaw,
    'sid': sid,
    'timeout': subTimeout,
    'events_received_count': genaEventsCount,
    'renewal_response': renewRespRaw,
    'verdict': genaVerdict,
    'events': receivedEvents,
  };

  // Save summary JSON
  final summaryFile = File('${evidenceDir.path}/p11_summary.json');
  await summaryFile.writeAsString(JsonEncoder.withIndent('  ').convert(summary));
  log('Summary saved to ${summaryFile.path}');

  await logSink.flush();
  await logSink.close();
  client.close();
}
