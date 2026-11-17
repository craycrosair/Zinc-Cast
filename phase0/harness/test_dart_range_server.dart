import 'dart:io';
import 'dart:convert';
import 'dart:typed_data';
import 'dart_range_server.dart';

void main() async {
  final evidenceDir = Directory('/home/kali/zc/phase0/evidence/P0-12');
  if (!evidenceDir.existsSync()) evidenceDir.createSync(recursive: true);

  final logFile = File('${evidenceDir.path}/curl_range_matrix.log');
  final logSink = logFile.openWrite(mode: FileMode.write);

  void log(String s) {
    print(s);
    logSink.writeln(s);
  }

  log('================================================================');
  log('Zinc Cast P0-12: Dart Range Server Prototype & curl Matrix');
  log('Date: ${DateTime.now().toUtc().toIso8601String()}');
  log('================================================================\n');

  final server = await startDartRangeServer(host: '127.0.0.1', port: 8092);
  log('Range server isolate spawned. Listening on http://${server.host}:${server.port}');

  const token = 'dart-relay-token-42ab';
  const filePath = '/home/kali/zc/phase0/media/M1_1080p_h264_aac.mp4';
  final file = File(filePath);
  final fileSize = file.lengthSync();
  final fileBytes = file.readAsBytesSync();

  await server.registerAsset(
    token: token,
    filePath: filePath,
    mimeType: 'video/mp4',
  );
  log('Registered asset M1 ($fileSize bytes) under token: $token\n');

  final baseUrl = 'http://${server.host}:${server.port}/$token/M1_1080p_h264_aac.mp4';
  final results = <Map<String, dynamic>>[];

  // Helper to run curl
  Future<Map<String, dynamic>> runCurl({
    required String testName,
    required List<String> curlArgs,
    int? sliceStart,
    int? sliceEnd,
  }) async {
    log('--- Test: $testName ---');
    final fullArgs = ['-s', '-D', '-', ...curlArgs];
    log('curl ${fullArgs.join(' ')}');
    final res = await Process.run('curl', fullArgs, stdoutEncoding: null);
    
    // Split headers and body from curl output
    final stdoutBytes = res.stdout as List<int>;
    
    // Find header boundary \r\n\r\n or \n\n
    int headerEnd = -1;
    for (int i = 0; i < stdoutBytes.length - 3; i++) {
      if (stdoutBytes[i] == 13 && stdoutBytes[i+1] == 10 && stdoutBytes[i+2] == 13 && stdoutBytes[i+3] == 10) {
        headerEnd = i + 4;
        break;
      }
    }
    if (headerEnd == -1) {
      for (int i = 0; i < stdoutBytes.length - 1; i++) {
        if (stdoutBytes[i] == 10 && stdoutBytes[i+1] == 10) {
          headerEnd = i + 2;
          break;
        }
      }
    }

    String headerStr = '';
    Uint8List body = Uint8List(0);
    if (headerEnd != -1) {
      headerStr = utf8.decode(stdoutBytes.sublist(0, headerEnd), allowMalformed: true);
      body = Uint8List.fromList(stdoutBytes.sublist(headerEnd));
    } else {
      headerStr = utf8.decode(stdoutBytes, allowMalformed: true);
    }

    final statusLine = headerStr.split('\n').first.trim();
    final statusCodeMatch = RegExp(r'HTTP/\S+\s+(\d+)').firstMatch(statusLine);
    final statusCode = statusCodeMatch != null ? int.parse(statusCodeMatch.group(1)!) : 0;

    log('Status Line: $statusLine (HTTP $statusCode)');
    log('Headers:\n${headerStr.trim()}');
    log('Body length: ${body.length} bytes');

    bool checksumMatch = true;
    if (sliceStart != null && sliceEnd != null) {
      final expectedSlice = fileBytes.sublist(sliceStart, sliceEnd + 1);
      if (body.length != expectedSlice.length) {
        checksumMatch = false;
      } else {
        for (int i = 0; i < body.length; i++) {
          if (body[i] != expectedSlice[i]) {
            checksumMatch = false;
            break;
          }
        }
      }
      final procActual = await Process.start('sha256sum', []);
      procActual.stdin.add(body);
      await procActual.stdin.close();
      final actualSha256 = (await procActual.stdout.transform(utf8.decoder).join()).split(' ').first.trim();

      final procExpected = await Process.start('sha256sum', []);
      procExpected.stdin.add(expectedSlice);
      await procExpected.stdin.close();
      final expectedSha256 = (await procExpected.stdout.transform(utf8.decoder).join()).split(' ').first.trim();

      log('Slice Range: $sliceStart-$sliceEnd (Expected ${expectedSlice.length} bytes, Got ${body.length} bytes)');
      log('Actual SHA-256:   $actualSha256');
      log('Expected SHA-256: $expectedSha256');
      log('Byte Match:       $checksumMatch');
    }

    final entry = {
      'test_name': testName,
      'status_code': statusCode,
      'headers': headerStr.trim(),
      'body_length': body.length,
      'checksum_match': checksumMatch,
    };
    results.add(entry);
    log('Result: ${checksumMatch ? 'PASS' : 'FAIL'}\n');
    return entry;
  }

  // 1. Full GET
  await runCurl(
    testName: 'Full GET',
    curlArgs: [baseUrl],
  );

  // 2. HEAD
  await runCurl(
    testName: 'HEAD',
    curlArgs: ['-I', baseUrl],
  );

  // 3. Range bytes=0-0 (first byte)
  await runCurl(
    testName: 'Range bytes=0-0',
    curlArgs: ['-H', 'Range: bytes=0-0', baseUrl],
    sliceStart: 0,
    sliceEnd: 0,
  );

  // 4. Range bytes=0-1023 (first 1024 bytes)
  await runCurl(
    testName: 'Range bytes=0-1023',
    curlArgs: ['-H', 'Range: bytes=0-1023', baseUrl],
    sliceStart: 0,
    sliceEnd: 1023,
  );

  // 5. Mid-file range bytes=1000-1999 (1000 bytes)
  await runCurl(
    testName: 'Range bytes=1000-1999 (Mid-file)',
    curlArgs: ['-H', 'Range: bytes=1000-1999', baseUrl],
    sliceStart: 1000,
    sliceEnd: 1999,
  );

  // 6. Open-ended range bytes=5000-
  await runCurl(
    testName: 'Range bytes=5000- (Open-ended)',
    curlArgs: ['-H', 'Range: bytes=5000-', baseUrl],
    sliceStart: 5000,
    sliceEnd: fileSize - 1,
  );

  // 7. Suffix range bytes=-1024 (Last 1024 bytes)
  await runCurl(
    testName: 'Range bytes=-1024 (Suffix)',
    curlArgs: ['-H', 'Range: bytes=-1024', baseUrl],
    sliceStart: fileSize - 1024,
    sliceEnd: fileSize - 1,
  );

  // 8. Range beyond end bytes=999999999-
  await runCurl(
    testName: 'Range bytes=999999999- (Unsatisfiable)',
    curlArgs: ['-H', 'Range: bytes=999999999-', baseUrl],
  );

  // 9. Unknown token
  await runCurl(
    testName: 'Unknown Token',
    curlArgs: ['http://${server.host}:${server.port}/unknown-token-9999/M1_1080p_h264_aac.mp4'],
  );

  // 10. Path-traversal string
  await runCurl(
    testName: 'Path Traversal Attempt',
    curlArgs: ['--path-as-is', 'http://${server.host}:${server.port}/$token/../../../../etc/passwd'],
  );

  // Save JSON summary
  final jsonFile = File('${evidenceDir.path}/range_matrix_results.json');
  await jsonFile.writeAsString(JsonEncoder.withIndent('  ').convert(results));
  log('Results saved to ${jsonFile.path}');

  await server.stop();
  log('Server stopped cleanly.');

  await logSink.flush();
  await logSink.close();
}
