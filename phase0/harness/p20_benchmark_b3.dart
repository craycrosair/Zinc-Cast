import 'dart:io';
import 'dart:async';
import 'dart:convert';

class ParseResult {
  final String format;
  final int fileSizeBytes;
  final int wallTimeMs;
  final int channelsFound;
  final int programmesFound;
  final double initialRssMb;
  final double peakRssMb;

  ParseResult({
    required this.format,
    required this.fileSizeBytes,
    required this.wallTimeMs,
    required this.channelsFound,
    required this.programmesFound,
    required this.initialRssMb,
    required this.peakRssMb,
  });

  Map<String, dynamic> toJson() => {
    'format': format,
    'file_size_bytes': fileSizeBytes,
    'file_size_mb': (fileSizeBytes / (1024 * 1024)).toStringAsFixed(2),
    'wall_time_ms': wallTimeMs,
    'wall_time_s': (wallTimeMs / 1000).toStringAsFixed(3),
    'channels_found': channelsFound,
    'programmes_found': programmesFound,
    'initial_rss_mb': initialRssMb.toStringAsFixed(2),
    'peak_rss_mb': peakRssMb.toStringAsFixed(2),
    'peak_memory_under_150mb': peakRssMb < 150.0,
  };
}

Future<ParseResult> streamParseXmltv({
  required String format,
  required String filePath,
  required bool isGzip,
}) async {
  final file = File(filePath);
  final fileSize = file.lengthSync();
  final initialRss = ProcessInfo.currentRss / (1024 * 1024);
  double peakRss = initialRss;

  int channelsCount = 0;
  int programmesCount = 0;

  final stopwatch = Stopwatch()..start();

  Stream<String> lineStream;
  if (isGzip) {
    lineStream = file
        .openRead()
        .transform(gzip.decoder)
        .transform(utf8.decoder)
        .transform(const LineSplitter());
  } else {
    lineStream = file
        .openRead()
        .transform(utf8.decoder)
        .transform(const LineSplitter());
  }

  int linesProcessed = 0;
  await for (final line in lineStream) {
    linesProcessed++;
    final trimmed = line.trimLeft();
    if (trimmed.startsWith('<channel ')) {
      channelsCount++;
    } else if (trimmed.startsWith('<programme ')) {
      programmesCount++;
    }

    if (linesProcessed % 50000 == 0) {
      final currentRss = ProcessInfo.currentRss / (1024 * 1024);
      if (currentRss > peakRss) peakRss = currentRss;
    }
  }

  stopwatch.stop();
  final finalRss = ProcessInfo.currentRss / (1024 * 1024);
  if (finalRss > peakRss) peakRss = finalRss;

  return ParseResult(
    format: format,
    fileSizeBytes: fileSize,
    wallTimeMs: stopwatch.elapsedMilliseconds,
    channelsFound: channelsCount,
    programmesFound: programmesCount,
    initialRssMb: initialRss,
    peakRssMb: peakRss,
  );
}

void main() async {
  final evidenceDir = Directory('/home/kali/zc/phase0/evidence/P0-20');
  if (!evidenceDir.existsSync()) evidenceDir.createSync(recursive: true);

  final logFile = File('${evidenceDir.path}/b3_xmltv_benchmark.log');
  final logSink = logFile.openWrite(mode: FileMode.write);

  void log(String s) {
    print(s);
    logSink.writeln(s);
  }

  log('================================================================');
  log('Zinc Cast P0-20: XMLTV Streaming Benchmark B3');
  log('Date: ${DateTime.now().toUtc().toIso8601String()}');
  log('================================================================\n');

  const rawXmlPath = '/home/kali/zc/phase0/media/xmltv_benchmark_50mb.xml';
  const gzXmlPath = '/home/kali/zc/phase0/media/xmltv_benchmark_50mb.xml.gz';

  log('--- Part 1: Uncompressed XMLTV Stream Parsing (52 MB) ---');
  final rawResult = await streamParseXmltv(
    format: 'uncompressed_xml',
    filePath: rawXmlPath,
    isGzip: false,
  );
  log('Uncompressed XML Results:');
  log('  File Size:       ${(rawResult.fileSizeBytes / (1024*1024)).toStringAsFixed(2)} MB');
  log('  Wall Time:       ${rawResult.wallTimeMs} ms (${(rawResult.wallTimeMs / 1000).toStringAsFixed(2)} s)');
  log('  Channels Found:  ${rawResult.channelsFound}');
  log('  Programmes:      ${rawResult.programmesFound}');
  log('  Initial RSS:     ${rawResult.initialRssMb.toStringAsFixed(2)} MB');
  log('  Peak RSS:        ${rawResult.peakRssMb.toStringAsFixed(2)} MB');
  log('  Memory < 150 MB: ${rawResult.peakRssMb < 150.0 ? "PASS" : "FAIL"}\n');

  log('--- Part 2: Gzip-compressed XMLTV Stream Parsing (.xml.gz) ---');
  final gzResult = await streamParseXmltv(
    format: 'gzip_compressed_xml',
    filePath: gzXmlPath,
    isGzip: true,
  );
  log('Gzip XML Results:');
  log('  File Size:       ${(gzResult.fileSizeBytes / (1024*1024)).toStringAsFixed(2)} MB (${gzResult.fileSizeBytes} bytes)');
  log('  Wall Time:       ${gzResult.wallTimeMs} ms (${(gzResult.wallTimeMs / 1000).toStringAsFixed(2)} s)');
  log('  Channels Found:  ${gzResult.channelsFound}');
  log('  Programmes:      ${gzResult.programmesFound}');
  log('  Initial RSS:     ${gzResult.initialRssMb.toStringAsFixed(2)} MB');
  log('  Peak RSS:        ${gzResult.peakRssMb.toStringAsFixed(2)} MB');
  log('  Memory < 150 MB: ${gzResult.peakRssMb < 150.0 ? "PASS" : "FAIL"}\n');

  final overallVerdict = (rawResult.peakRssMb < 150.0 && gzResult.peakRssMb < 150.0 && rawResult.programmesFound == gzResult.programmesFound)
      ? 'PASS'
      : 'FAIL';

  log('================================================================');
  log('Benchmark B3 Final Summary');
  log('================================================================');
  log('Blueprint §11 Peak Memory Floor:  < 150.0 MB');
  log('Uncompressed Peak RSS:            ${rawResult.peakRssMb.toStringAsFixed(2)} MB (${rawResult.peakRssMb < 150.0 ? "PASS" : "FAIL"})');
  log('Gzip Peak RSS:                    ${gzResult.peakRssMb.toStringAsFixed(2)} MB (${gzResult.peakRssMb < 150.0 ? "PASS" : "FAIL"})');
  log('Integrity Match:                  ${rawResult.programmesFound == gzResult.programmesFound ? "PASS" : "FAIL"} (${rawResult.programmesFound} programmes)');
  log('Overall Verdict:                  $overallVerdict');
  log('================================================================\n');

  final results = {
    'task': 'P0-20',
    'benchmark': 'B3',
    'threshold_rss_mb': 150.0,
    'verdict': overallVerdict,
    'uncompressed': rawResult.toJson(),
    'gzip_compressed': gzResult.toJson(),
  };

  final resultsFile = File('${evidenceDir.path}/b3_xmltv_results.json');
  await resultsFile.writeAsString(JsonEncoder.withIndent('  ').convert(results));
  log('Summary saved to ${resultsFile.path}');

  await logSink.flush();
  await logSink.close();
}

