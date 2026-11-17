import 'dart:io';
import 'dart:async';
import 'dart:convert';
import 'dart:typed_data';

const tvHost = '192.168.1.45';
const controlUrl = 'http://$tvHost:1073/AVTransport/cfed7b5e-5241-edc7-e121-947b9be7e6ca/control.xml';
const kaliHost = '192.168.1.42';
const b2Port = 8098;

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

class BenchmarkMetrics {
  int connectionsOpened = 0;
  int connectionsCompleted = 0;
  int connectionsAborted = 0;
  int serverErrors = 0;
  int totalBytesSent = 0;
  int bytesInCurrentSecond = 0;
  final List<double> throughputPerSecond = []; // in MB/s
}

void main() async {
  final evidenceDir = Directory('/home/kali/zc/phase0/evidence/P0-14');
  if (!evidenceDir.existsSync()) evidenceDir.createSync(recursive: true);

  final logFile = File('${evidenceDir.path}/b2_pc_benchmark.log');
  final logSink = logFile.openWrite(mode: FileMode.write);

  void log(String s) {
    print(s);
    logSink.writeln(s);
  }

  log('================================================================');
  log('Zinc Cast P0-14: PC Relay Benchmark B2 (V9 Method Validation)');
  log('Target TV: $tvHost (LG 43NANO79TND)');
  log('Date: ${DateTime.now().toUtc().toIso8601String()}');
  log('================================================================\n');

  final m8Path = '/home/kali/zc/phase0/media/M8_benchmark_highbitrate.mp4';
  final m8File = File(m8Path);
  final m8Size = m8File.lengthSync();
  const m8Mime = 'video/mp4';
  const m8BitrateBps = 1520113; // ~1.52 Mbps from ffprobe
  const targetThroughputBps = m8BitrateBps * 1.5; // 2.28 Mbps
  const targetThroughputMBps = targetThroughputBps / (8 * 1024 * 1024); // ~0.272 MB/s

  log('Asset M8 Size: $m8Size bytes (${(m8Size / (1024*1024)).toStringAsFixed(2)} MB)');
  log('Asset M8 Average Bitrate: ${(m8BitrateBps / 1000000).toStringAsFixed(2)} Mbps');
  log('Pass Criterion Threshold (1.5x bitrate): ${(targetThroughputBps / 1000000).toStringAsFixed(2)} Mbps (${targetThroughputMBps.toStringAsFixed(3)} MB/s)\n');

  // Start HTTP Range Server with byte accounting
  final metrics = BenchmarkMetrics();
  final server = await HttpServer.bind(kaliHost, b2Port);
  log('B2 Benchmark HTTP Server listening on http://$kaliHost:$b2Port');

  // Second-by-second ticker
  final ticker = Timer.periodic(Duration(seconds: 1), (t) {
    final bytes = metrics.bytesInCurrentSecond;
    metrics.bytesInCurrentSecond = 0;
    final mbps = bytes / (1024 * 1024);
    metrics.throughputPerSecond.add(mbps);
  });

  server.listen((HttpRequest req) async {
    metrics.connectionsOpened++;
    final path = req.uri.path;

    if (req.method == 'HEAD') {
      req.response.statusCode = HttpStatus.ok;
      req.response.headers.set(HttpHeaders.acceptRangesHeader, 'bytes');
      req.response.headers.set(HttpHeaders.contentLengthHeader, m8Size.toString());
      req.response.headers.set(HttpHeaders.contentTypeHeader, m8Mime);
      await req.response.close();
      metrics.connectionsCompleted++;
      return;
    }

    if (req.method != 'GET') {
      req.response.statusCode = HttpStatus.methodNotAllowed;
      await req.response.close();
      metrics.connectionsCompleted++;
      return;
    }

    final rangeHeader = req.headers.value(HttpHeaders.rangeHeader);
    int start = 0;
    int end = m8Size - 1;

    if (rangeHeader != null) {
      final match = RegExp(r'^bytes=(\d*)-(\d*)$').firstMatch(rangeHeader.trim());
      if (match != null) {
        final sStr = match.group(1);
        final eStr = match.group(2);
        if (sStr != null && sStr.isNotEmpty) start = int.parse(sStr);
        if (eStr != null && eStr.isNotEmpty) end = int.parse(eStr);
      }
    }

    if (start >= m8Size || end >= m8Size || start > end) {
      req.response.statusCode = HttpStatus.requestedRangeNotSatisfiable;
      await req.response.close();
      metrics.serverErrors++;
      metrics.connectionsCompleted++;
      return;
    }

    final contentLength = end - start + 1;
    req.response.statusCode = rangeHeader != null ? HttpStatus.partialContent : HttpStatus.ok;
    req.response.headers.set(HttpHeaders.acceptRangesHeader, 'bytes');
    req.response.headers.set(HttpHeaders.contentTypeHeader, m8Mime);
    req.response.headers.set(HttpHeaders.contentLengthHeader, contentLength.toString());
    if (rangeHeader != null) {
      req.response.headers.set(HttpHeaders.contentRangeHeader, 'bytes $start-$end/$m8Size');
    }

    final raf = await m8File.open(mode: FileMode.read);
    await raf.setPosition(start);

    var remaining = contentLength;
    const chunkSize = 64 * 1024;

    try {
      while (remaining > 0) {
        final toRead = remaining > chunkSize ? chunkSize : remaining;
        final chunk = await raf.read(toRead);
        if (chunk.isEmpty) break;
        req.response.add(chunk);
        await req.response.flush();
        metrics.totalBytesSent += chunk.length;
        metrics.bytesInCurrentSecond += chunk.length;
        remaining -= chunk.length;
      }
      metrics.connectionsCompleted++;
    } catch (e) {
      metrics.connectionsAborted++;
    } finally {
      await raf.close();
      await req.response.close().catchError((_) {});
    }
  });

  final mediaUrl = 'http://$kaliHost:$b2Port/b2-benchmark/M8_benchmark_highbitrate.mp4';
  final didl = 
    '<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/">\n'
    '  <item id="M8_Benchmark" parentID="0" restricted="1">\n'
    '    <dc:title>Zinc Cast Benchmark M8</dc:title>\n'
    '    <upnp:class>object.item.videoItem</upnp:class>\n'
    '    <res protocolInfo="http-get:*:video/mp4:*">$mediaUrl</res>\n'
    '  </item>\n'
    '</DIDL-Lite>';
  final escapedDidl = didl.replaceAll('&', '&amp;').replaceAll('<', '&lt;').replaceAll('>', '&gt;').replaceAll('"', '&quot;');

  final client = HttpClient()..connectionTimeout = Duration(seconds: 5);

  Future<void> startPlayback() async {
    final setUriBody = 
      '<u:SetAVTransportURI xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">\r\n'
      '  <InstanceID>0</InstanceID>\r\n'
      '  <CurrentURI>$mediaUrl</CurrentURI>\r\n'
      '  <CurrentURIMetaData>$escapedDidl</CurrentURIMetaData>\r\n'
      '</u:SetAVTransportURI>';
    await sendSoap(client: client, action: 'SetAVTransportURI', bodyXml: setUriBody);
    await sendSoap(client: client, action: 'Play', bodyXml: '<u:Play xmlns:u="urn:schemas-upnp-org:service:AVTransport:1"><InstanceID>0</InstanceID><Speed>1</Speed></u:Play>');
  }

  Future<void> issueSeek(String target) async {
    log('>>> Issuing UPnP Seek to $target...');
    final seekBody = 
      '<u:Seek xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">\r\n'
      '  <InstanceID>0</InstanceID>\r\n'
      '  <Unit>REL_TIME</Unit>\r\n'
      '  <Target>$target</Target>\r\n'
      '</u:Seek>';
    final res = await sendSoap(client: client, action: 'Seek', bodyXml: seekBody);
    log('    Seek response: HTTP ${res['statusCode']}');
  }

  log('Initiating Benchmark B2 playback on LG TV...');
  await startPlayback();

  // Run benchmark for 180 seconds (3 minutes) with scheduled seeks at T=45s, T=90s, T=135s
  const benchmarkDurationSeconds = 180;
  final seekTimes = {45: '00:00:10', 90: '00:00:20', 135: '00:00:05'};

  log('Beginning sustained 180-second benchmark run with seeks at T=45s, T=90s, T=135s...\n');

  for (int s = 1; s <= benchmarkDurationSeconds; s++) {
    await Future.delayed(Duration(seconds: 1));

    if (seekTimes.containsKey(s)) {
      await issueSeek(seekTimes[s]!);
    }

    if (s % 15 == 0) {
      // Poll transport state and check if looping is needed
      final tResp = await sendSoap(client: client, action: 'GetTransportInfo', bodyXml: '<u:GetTransportInfo xmlns:u="urn:schemas-upnp-org:service:AVTransport:1"><InstanceID>0</InstanceID></u:GetTransportInfo>');
      final state = extractTag(tResp['xml'], 'CurrentTransportState') ?? 'UNKNOWN';
      final currentThroughput = metrics.throughputPerSecond.isNotEmpty ? metrics.throughputPerSecond.last : 0.0;
      final totalMB = (metrics.totalBytesSent / (1024 * 1024)).toStringAsFixed(2);
      final rssMB = (ProcessInfo.currentRss / (1024 * 1024)).toStringAsFixed(1);

      log('  [T+${s.toString().padLeft(3)}s] State: $state | Cur Speed: ${currentThroughput.toStringAsFixed(3)} MB/s | Total Sent: $totalMB MB | Conn: open=${metrics.connectionsOpened}, comp=${metrics.connectionsCompleted}, abort=${metrics.connectionsAborted} | RSS: $rssMB MB');

      if (state == 'STOPPED') {
        log('    [Loop] Track finished; restarting playback for continuous load...');
        await startPlayback();
      }
    }
  }

  // Stop playback
  log('\nStopping playback...');
  await sendSoap(client: client, action: 'Stop', bodyXml: '<u:Stop xmlns:u="urn:schemas-upnp-org:service:AVTransport:1"><InstanceID>0</InstanceID></u:Stop>');

  ticker.cancel();
  await server.close(force: true);

  // Compute metrics
  final activeSamples = metrics.throughputPerSecond.where((t) => t > 0.0).toList();
  final peakThroughput = metrics.throughputPerSecond.fold<double>(0.0, (prev, elem) => elem > prev ? elem : prev);
  final meanThroughput = activeSamples.isNotEmpty 
      ? (activeSamples.reduce((a, b) => a + b) / activeSamples.length)
      : 0.0;

  final totalMBSent = metrics.totalBytesSent / (1024 * 1024);
  final sustainedThroughputMbps = meanThroughput * 8; // MB/s * 8 = Mbps
  final passThroughput = sustainedThroughputMbps >= (targetThroughputBps / 1000000);
  final zeroErrors = metrics.serverErrors == 0;
  final verdict = (zeroErrors && passThroughput) ? 'PASS' : 'FAIL';

  log('\n================================================================');
  log('Benchmark B2 Results Summary (PC Validation)');
  log('================================================================');
  log('Duration:                    $benchmarkDurationSeconds seconds');
  log('Total Bytes Sent:            ${metrics.totalBytesSent} bytes (${totalMBSent.toStringAsFixed(2)} MB)');
  log('Peak Throughput:             ${peakThroughput.toStringAsFixed(3)} MB/s (${(peakThroughput * 8).toStringAsFixed(2)} Mbps)');
  log('Mean Active Throughput:      ${meanThroughput.toStringAsFixed(3)} MB/s (${sustainedThroughputMbps.toStringAsFixed(2)} Mbps)');
  log('Target Threshold (1.5x):     ${targetThroughputMBps.toStringAsFixed(3)} MB/s (${(targetThroughputBps / 1000000).toStringAsFixed(2)} Mbps)');
  log('Throughput Criterion:        ${passThroughput ? "PASS" : "FAIL"} (${sustainedThroughputMbps.toStringAsFixed(2)} Mbps >= ${(targetThroughputBps / 1000000).toStringAsFixed(2)} Mbps)');
  log('Connections Opened:          ${metrics.connectionsOpened}');
  log('Connections Completed:       ${metrics.connectionsCompleted}');
  log('Connections Aborted:         ${metrics.connectionsAborted}');
  log('Server Errors (5xx):         ${metrics.serverErrors}');
  log('Zero Server Errors:          ${zeroErrors ? "PASS" : "FAIL"}');
  log('Final Method Verdict:        $verdict');
  log('Visual TV Stalls:            PENDING_OBSERVATION (OBS-01)');
  log('================================================================\n');

  final summary = {
    'task': 'P0-14',
    'benchmark': 'B2',
    'environment': 'Kali Linux (AMD64) to LG 43NANO79TND',
    'asset': 'M8_benchmark_highbitrate.mp4',
    'asset_size_bytes': m8Size,
    'duration_seconds': benchmarkDurationSeconds,
    'total_bytes_sent': metrics.totalBytesSent,
    'total_mb_sent': totalMBSent,
    'peak_throughput_mb_s': peakThroughput,
    'peak_throughput_mbps': peakThroughput * 8,
    'mean_throughput_mb_s': meanThroughput,
    'mean_throughput_mbps': sustainedThroughputMbps,
    'target_threshold_mbps': targetThroughputBps / 1000000,
    'connections_opened': metrics.connectionsOpened,
    'connections_completed': metrics.connectionsCompleted,
    'connections_aborted': metrics.connectionsAborted,
    'server_errors': metrics.serverErrors,
    'throughput_criterion_met': passThroughput,
    'zero_server_errors': zeroErrors,
    'verdict': verdict,
    'visual_observation': 'PENDING_OBSERVATION (OBS-01)',
    'throughput_timeline_mb_s': metrics.throughputPerSecond,
  };

  final summaryFile = File('${evidenceDir.path}/b2_pc_metrics.json');
  await summaryFile.writeAsString(JsonEncoder.withIndent('  ').convert(summary));
  log('Detailed metrics saved to ${summaryFile.path}');

  await logSink.flush();
  await logSink.close();
  client.close();
}

