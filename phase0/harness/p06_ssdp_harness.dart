import 'dart:io';
import 'dart:convert';
import 'dart:async';

class SsdpResponse {
  final String raw;
  final Map<String, String> headers;
  final String sourceIp;
  final int sourcePort;
  final double latencyMs;

  SsdpResponse({
    required this.raw,
    required this.headers,
    required this.sourceIp,
    required this.sourcePort,
    required this.latencyMs,
  });

  String? get st => headers['st'];
  String? get usn => headers['usn'];
  String? get location => headers['location'];
  String? get cacheControl => headers['cache-control'];
  String? get server => headers['server'];
}

Map<String, String> parseHeaders(String text) {
  final headers = <String, String>{};
  final lines = LineSplitter.split(text);
  for (final line in lines) {
    final idx = line.indexOf(':');
    if (idx > 0) {
      final key = line.substring(0, idx).trim().toLowerCase();
      final val = line.substring(idx + 1).trim();
      headers[key] = val;
    }
  }
  return headers;
}

Future<List<SsdpResponse>> runSearch({
  required String searchTarget,
  required int mx,
  required int numAttempts,
  required Duration delayBetweenAttempts,
  required Duration listenDuration,
}) async {
  final socket = await RawDatagramSocket.bind(InternetAddress.anyIPv4, 0);
  socket.broadcastEnabled = true;

  final multicastAddress = InternetAddress('239.255.255.250');
  const port = 1900;

  final msg = 
    'M-SEARCH * HTTP/1.1\r\n'
    'HOST: 239.255.255.250:1900\r\n'
    'MAN: "ssdp:discover"\r\n'
    'MX: $mx\r\n'
    'ST: $searchTarget\r\n'
    'USER-AGENT: ZincCast/0.1 UPnP/1.1\r\n'
    '\r\n';
  final msgBytes = utf8.encode(msg);

  final responses = <SsdpResponse>[];
  final stopwatch = Stopwatch()..start();

  final sub = socket.listen((RawSocketEvent event) {
    if (event == RawSocketEvent.read) {
      final dg = socket.receive();
      if (dg != null) {
        final elapsed = stopwatch.elapsedMilliseconds.toDouble();
        final text = utf8.decode(dg.data, allowMalformed: true);
        final headers = parseHeaders(text);
        responses.add(SsdpResponse(
          raw: text,
          headers: headers,
          sourceIp: dg.address.address,
          sourcePort: dg.port,
          latencyMs: elapsed,
        ));
      }
    }
  });

  for (int i = 0; i < numAttempts; i++) {
    socket.send(msgBytes, multicastAddress, port);
    if (i < numAttempts - 1) {
      await Future.delayed(delayBetweenAttempts);
    }
  }

  await Future.delayed(listenDuration);
  await sub.cancel();
  socket.close();

  return responses;
}

void main() async {
  final evidenceDir = Directory('/home/kali/zc/phase0/evidence/P0-06');
  final fixturesDir = Directory('/home/kali/zc/phase0/fixtures/lg-43nano79tnd');
  if (!evidenceDir.existsSync()) evidenceDir.createSync(recursive: true);
  if (!fixturesDir.existsSync()) fixturesDir.createSync(recursive: true);

  final logFile = File('${evidenceDir.path}/ssdp_harness.log');
  final fixtureFile = File('${fixturesDir.path}/ssdp-responses.txt');
  final logSink = logFile.openWrite(mode: FileMode.write);
  final fixtureSink = fixtureFile.openWrite(mode: FileMode.write);

  void log(String s) {
    print(s);
    logSink.writeln(s);
  }

  log('================================================================');
  log('Zinc Cast P0-06: SSDP Discovery Benchmark & Harness Execution');
  log('Date: ${DateTime.now().toUtc().toIso8601String()}');
  log('Target IP: 192.168.1.45 (LG 43NANO79TND)');
  log('================================================================\n');

  // --- Part 1: 10 Searches for urn:schemas-upnp-org:device:MediaRenderer:1 ---
  log('--- Part 1: 10 Searches for MediaRenderer:1 (TV ON) ---');
  final mediaRendererResults = <Map<String, dynamic>>[];
  final distinctUuids = <String>{};

  for (int run = 1; run <= 10; run++) {
    log('\n[Run $run/10] Sending 3 M-SEARCH attempts (MediaRenderer:1)...');
    final responses = await runSearch(
      searchTarget: 'urn:schemas-upnp-org:device:MediaRenderer:1',
      mx: 2,
      numAttempts: 3,
      delayBetweenAttempts: Duration(milliseconds: 250),
      listenDuration: Duration(seconds: 3),
    );

    final tvResponses = responses.where((r) => r.sourceIp == '192.168.1.45').toList();
    log('Run $run: Received ${responses.length} total SSDP responses, ${tvResponses.length} from LG TV');

    if (tvResponses.isNotEmpty) {
      final first = tvResponses.first;
      log('  First TV Response Latency: ${first.latencyMs} ms');
      log('  LOCATION: ${first.location}');
      log('  ST: ${first.st}');
      log('  USN: ${first.usn}');
      log('  SERVER: ${first.server}');
      log('  CACHE-CONTROL: ${first.cacheControl}');

      if (first.usn != null) {
        final uuidMatch = RegExp(r'uuid:([0-9a-fA-F\-]+)').firstMatch(first.usn!);
        if (uuidMatch != null) distinctUuids.add(uuidMatch.group(1)!);
      }

      mediaRendererResults.add({
        'run': run,
        'success': true,
        'latency_ms': first.latencyMs,
        'location': first.location,
        'usn': first.usn,
        'server': first.server,
        'cache_control': first.cacheControl,
      });

      for (final r in tvResponses) {
        fixtureSink.writeln('=== RUN $run (MediaRenderer:1) ===');
        fixtureSink.writeln(r.raw.trim());
        fixtureSink.writeln('');
      }
    } else {
      log('  NO response from LG TV in run $run');
      mediaRendererResults.add({
        'run': run,
        'success': false,
      });
    }

    await Future.delayed(Duration(milliseconds: 500));
  }

  // --- Part 2: 1 Search for ssdp:all to inspect full device tree ---
  log('\n--- Part 2: Comprehensive ssdp:all Search ---');
  final allResponses = await runSearch(
    searchTarget: 'ssdp:all',
    mx: 2,
    numAttempts: 3,
    delayBetweenAttempts: Duration(milliseconds: 250),
    listenDuration: Duration(seconds: 4),
  );

  final tvAllResponses = allResponses.where((r) => r.sourceIp == '192.168.1.45').toList();
  log('ssdp:all: Received ${allResponses.length} total responses, ${tvAllResponses.length} from LG TV');

  final distinctLocations = <String>{};
  final distinctServices = <String>{};

  for (final r in tvAllResponses) {
    if (r.location != null) distinctLocations.add(r.location!);
    if (r.st != null) distinctServices.add(r.st!);
    fixtureSink.writeln('=== SSDP:ALL RESPONSE ===');
    fixtureSink.writeln(r.raw.trim());
    fixtureSink.writeln('');
  }

  log('\nDistinct Endpoints Discovered on LG TV:');
  for (final loc in distinctLocations) {
    log('  - $loc');
  }

  log('\nDistinct Services / Device Types Advertised:');
  for (final st in distinctServices) {
    log('  - $st');
  }

  // --- Part 3: Summary and Acceptance Evaluation ---
  final successCount = mediaRendererResults.where((r) => r['success'] == true).length;
  final latencies = mediaRendererResults
      .where((r) => r['success'] == true)
      .map((r) => r['latency_ms'] as double)
      .toList();
  final avgLatency = latencies.isNotEmpty ? (latencies.reduce((a, b) => a + b) / latencies.length) : 0.0;
  final minLatency = latencies.isNotEmpty ? latencies.reduce((a, b) => a < b ? a : b) : 0.0;
  final maxLatency = latencies.isNotEmpty ? latencies.reduce((a, b) => a > b ? a : b) : 0.0;

  log('\n================================================================');
  log('P0-06 Discovery Metrics Summary:');
  log('MediaRenderer:1 Searches: 10 attempted, $successCount successful');
  log('Success Rate: ${(successCount / 10.0) * 100}%');
  log('Latency to first response (ms): min=$minLatency, avg=${avgLatency.toStringAsFixed(2)}, max=$maxLatency');
  log('Distinct UUIDs observed: ${distinctUuids.toList()}');
  log('UUID Stability: ${distinctUuids.length == 1 ? "STABLE (1 unique UUID across all runs)" : "UNSTABLE"}');
  log('Proposed Acceptance Threshold (>= 9/10): ${successCount >= 9 ? "PASSED" : "FAILED"}');
  log('================================================================');

  await logSink.flush();
  await logSink.close();
  await fixtureSink.flush();
  await fixtureSink.close();
}
