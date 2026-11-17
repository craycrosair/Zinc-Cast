import 'dart:io';
import 'dart:async';
import 'dart:isolate';
import 'dart:convert';
import 'dart:typed_data';

class ServerConfig {
  final SendPort sendPort;
  final String host;
  final int port;

  ServerConfig({
    required this.sendPort,
    required this.host,
    required this.port,
  });
}

class RegisteredAsset {
  final String filePath;
  final String mimeType;
  final int fileSize;

  RegisteredAsset({
    required this.filePath,
    required this.mimeType,
    required this.fileSize,
  });
}

void _serverIsolate(ServerConfig config) async {
  final receivePort = ReceivePort();
  config.sendPort.send(receivePort.sendPort);

  final assets = <String, RegisteredAsset>{};
  bool dlnaHeadersEnabled = false;
  bool headAllowed = true;

  final server = await HttpServer.bind(config.host, config.port);
  config.sendPort.send({'status': 'LISTENING', 'port': server.port, 'address': server.address.address});

  receivePort.listen((message) {
    if (message is Map) {
      final cmd = message['cmd'];
      if (cmd == 'REGISTER') {
        final token = message['token'] as String;
        final path = message['filePath'] as String;
        final mime = message['mimeType'] as String;
        final file = File(path);
        if (file.existsSync()) {
          assets[token] = RegisteredAsset(
            filePath: path,
            mimeType: mime,
            fileSize: file.lengthSync(),
          );
          config.sendPort.send({'status': 'REGISTERED', 'token': token, 'size': assets[token]!.fileSize});
        } else {
          config.sendPort.send({'status': 'ERROR', 'error': 'File not found: $path'});
        }
      } else if (cmd == 'SET_OPTIONS') {
        if (message.containsKey('dlnaHeaders')) {
          dlnaHeadersEnabled = message['dlnaHeaders'] as bool;
        }
        if (message.containsKey('headAllowed')) {
          headAllowed = message['headAllowed'] as bool;
        }
        config.sendPort.send({'status': 'OPTIONS_SET', 'dlnaHeaders': dlnaHeadersEnabled, 'headAllowed': headAllowed});
      } else if (cmd == 'SHUTDOWN') {
        server.close(force: true).then((_) {
          Isolate.current.kill();
        });
      }
    }
  });

  await for (HttpRequest req in server) {
    _handleRequest(req, assets, dlnaHeadersEnabled, headAllowed);
  }
}

void _handleRequest(HttpRequest req, Map<String, RegisteredAsset> assets, bool dlnaHeadersEnabled, bool headAllowed) async {
  final pathSegments = req.uri.pathSegments;

  // Basic security: require at least a token segment
  if (pathSegments.isEmpty) {
    req.response.statusCode = HttpStatus.notFound;
    await req.response.close();
    return;
  }

  final token = pathSegments[0];
  final asset = assets[token];

  if (asset == null) {
    req.response.statusCode = HttpStatus.notFound;
    req.response.headers.contentType = ContentType.text;
    req.response.write('404 Not Found: Invalid or expired token\n');
    await req.response.close();
    return;
  }

  // Reject path traversal attempts explicitly if someone crafts raw URI
  if (req.uri.path.contains('..')) {
    req.response.statusCode = HttpStatus.forbidden;
    req.response.write('403 Forbidden: Path traversal prohibited\n');
    await req.response.close();
    return;
  }

  if (req.method == 'HEAD') {
    if (!headAllowed) {
      req.response.statusCode = HttpStatus.methodNotAllowed;
      await req.response.close();
      return;
    }
    req.response.statusCode = HttpStatus.ok;
    req.response.headers.set(HttpHeaders.acceptRangesHeader, 'bytes');
    req.response.headers.set(HttpHeaders.contentLengthHeader, asset.fileSize.toString());
    req.response.headers.set(HttpHeaders.contentTypeHeader, asset.mimeType);
    if (dlnaHeadersEnabled) {
      req.response.headers.set('transferMode.dlna.org', 'Streaming');
      req.response.headers.set('contentFeatures.dlna.org', 'DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000');
    }
    await req.response.close();
    return;
  }

  if (req.method != 'GET') {
    req.response.statusCode = HttpStatus.methodNotAllowed;
    await req.response.close();
    return;
  }

  final rangeHeader = req.headers.value(HttpHeaders.rangeHeader);
  final file = File(asset.filePath);
  final fileSize = asset.fileSize;

  if (rangeHeader == null) {
    // Full 200 GET
    req.response.statusCode = HttpStatus.ok;
    req.response.headers.set(HttpHeaders.acceptRangesHeader, 'bytes');
    req.response.headers.set(HttpHeaders.contentLengthHeader, fileSize.toString());
    req.response.headers.set(HttpHeaders.contentTypeHeader, asset.mimeType);
    if (dlnaHeadersEnabled) {
      req.response.headers.set('transferMode.dlna.org', 'Streaming');
      req.response.headers.set('contentFeatures.dlna.org', 'DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000');
    }
    await file.openRead().pipe(req.response);
    return;
  }

  // Parse Range header: bytes=start-end, bytes=start-, bytes=-suffix
  final match = RegExp(r'^bytes=(\d*)-(\d*)$').firstMatch(rangeHeader.trim());
  if (match == null) {
    req.response.statusCode = HttpStatus.requestedRangeNotSatisfiable;
    req.response.headers.set(HttpHeaders.contentRangeHeader, 'bytes */$fileSize');
    await req.response.close();
    return;
  }

  final startStr = match.group(1);
  final endStr = match.group(2);

  int start;
  int end;

  if (startStr != null && startStr.isNotEmpty && endStr != null && endStr.isNotEmpty) {
    start = int.parse(startStr);
    end = int.parse(endStr);
  } else if (startStr != null && startStr.isNotEmpty) {
    start = int.parse(startStr);
    end = fileSize - 1;
  } else if (endStr != null && endStr.isNotEmpty) {
    final suffixLength = int.parse(endStr);
    if (suffixLength == 0) {
      start = fileSize;
      end = fileSize - 1;
    } else {
      start = (fileSize - suffixLength).clamp(0, fileSize);
      end = fileSize - 1;
    }
  } else {
    req.response.statusCode = HttpStatus.requestedRangeNotSatisfiable;
    req.response.headers.set(HttpHeaders.contentRangeHeader, 'bytes */$fileSize');
    await req.response.close();
    return;
  }

  // Validate range
  if (start > end || start >= fileSize || end >= fileSize) {
    req.response.statusCode = HttpStatus.requestedRangeNotSatisfiable;
    req.response.headers.set(HttpHeaders.contentRangeHeader, 'bytes */$fileSize');
    await req.response.close();
    return;
  }

  final contentLength = end - start + 1;
  req.response.statusCode = HttpStatus.partialContent;
  req.response.headers.set(HttpHeaders.acceptRangesHeader, 'bytes');
  req.response.headers.set(HttpHeaders.contentRangeHeader, 'bytes $start-$end/$fileSize');
  req.response.headers.set(HttpHeaders.contentLengthHeader, contentLength.toString());
  req.response.headers.set(HttpHeaders.contentTypeHeader, asset.mimeType);
  if (dlnaHeadersEnabled) {
    req.response.headers.set('transferMode.dlna.org', 'Streaming');
    req.response.headers.set('contentFeatures.dlna.org', 'DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000');
  }

  final raf = await file.open(mode: FileMode.read);
  await raf.setPosition(start);

  var remaining = contentLength;
  const chunkSize = 64 * 1024;

  try {
    while (remaining > 0) {
      final toRead = remaining > chunkSize ? chunkSize : remaining;
      final bytes = await raf.read(toRead);
      if (bytes.isEmpty) break;
      req.response.add(bytes);
      await req.response.flush();
      remaining -= bytes.length;
    }
  } catch (e) {
    // Client aborted
  } finally {
    await raf.close();
    await req.response.close();
  }
}

class DartRangeServerHandle {
  final Isolate isolate;
  final SendPort sendPort;
  final String host;
  final int port;

  DartRangeServerHandle({
    required this.isolate,
    required this.sendPort,
    required this.host,
    required this.port,
  });

  Future<void> registerAsset({
    required String token,
    required String filePath,
    required String mimeType,
  }) async {
    final respPort = ReceivePort();
    sendPort.send({
      'cmd': 'REGISTER',
      'token': token,
      'filePath': filePath,
      'mimeType': mimeType,
    });
  }

  Future<void> setOptions({bool? dlnaHeaders, bool? headAllowed}) async {
    sendPort.send({
      'cmd': 'SET_OPTIONS',
      if (dlnaHeaders != null) 'dlnaHeaders': dlnaHeaders,
      if (headAllowed != null) 'headAllowed': headAllowed,
    });
  }

  Future<void> stop() async {
    sendPort.send({'cmd': 'SHUTDOWN'});
    isolate.kill();
  }
}

Future<DartRangeServerHandle> startDartRangeServer({
  String host = '0.0.0.0',
  int port = 8090,
}) async {
  final initPort = ReceivePort();
  final config = ServerConfig(sendPort: initPort.sendPort, host: host, port: port);
  final isolate = await Isolate.spawn(_serverIsolate, config);

  SendPort? serverSendPort;
  int? boundPort;
  String? boundHost;

  final completer = Completer<DartRangeServerHandle>();

  initPort.listen((msg) {
    if (msg is SendPort) {
      serverSendPort = msg;
    } else if (msg is Map && msg['status'] == 'LISTENING') {
      boundPort = msg['port'] as int;
      boundHost = msg['address'] as String;
      completer.complete(DartRangeServerHandle(
        isolate: isolate,
        sendPort: serverSendPort!,
        host: boundHost!,
        port: boundPort!,
      ));
    }
  });

  return completer.future;
}

// Standalone runner for testing or background execution
void main(List<String> args) async {
  print('Starting standalone Dart Range Server on 192.168.1.42:8090...');
  final server = await startDartRangeServer(host: '192.168.1.42', port: 8090);
  print('Dart Range Server running at http://${server.host}:${server.port}');

  // Register M1 by default
  const token = 'm1-test-token-7a9f';
  await server.registerAsset(
    token: token,
    filePath: '/home/kali/zc/phase0/media/M1_1080p_h264_aac.mp4',
    mimeType: 'video/mp4',
  );
  print('Registered asset M1 under token: $token');
  print('URL: http://${server.host}:${server.port}/$token/M1_1080p_h264_aac.mp4');

  ProcessSignal.sigint.watch().listen((_) async {
    print('Shutting down server...');
    await server.stop();
    exit(0);
  });
}

