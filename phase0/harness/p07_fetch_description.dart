import 'dart:io';
import 'dart:convert';

void main() async {
  final fixturesDir = Directory('/home/kali/zc/phase0/fixtures/lg-43nano79tnd');
  if (!fixturesDir.existsSync()) fixturesDir.createSync(recursive: true);

  const locationUrl = 'http://192.168.1.45:1073/';
  print('Fetching root device description from $locationUrl ...');

  final client = HttpClient()..connectionTimeout = Duration(seconds: 5);

  // 1. Fetch description.xml
  final descReq = await client.getUrl(Uri.parse(locationUrl));
  final descResp = await descReq.close();
  final descBytes = await descResp.fold<List<int>>([], (prev, elem) => prev..addAll(elem));
  final descXml = utf8.decode(descBytes);

  final descFile = File('${fixturesDir.path}/description.xml');
  await descFile.writeAsBytes(descBytes);
  print('Saved description.xml (${descBytes.length} bytes)');

  // Simple XML parsing helpers
  String? getTag(String xml, String tag) {
    final m = RegExp('<$tag(?:\\s+[^>]*)?>([\\s\\S]*?)</$tag>').firstMatch(xml);
    return m?.group(1)?.trim();
  }

  final friendlyName = getTag(descXml, 'friendlyName');
  final manufacturer = getTag(descXml, 'manufacturer');
  final modelName = getTag(descXml, 'modelName');
  final modelNumber = getTag(descXml, 'modelNumber');
  final udn = getTag(descXml, 'UDN');
  final urlBase = getTag(descXml, 'URLBase');

  print('\n=== LG TV Device Description Parsed ===');
  print('Friendly Name: $friendlyName');
  print('Manufacturer:  $manufacturer');
  print('Model Name:    $modelName');
  print('Model Number:  $modelNumber');
  print('UDN:           $udn');
  print('URLBase:       $urlBase (fallback to base URL)');

  final baseUrl = (urlBase != null && urlBase.isNotEmpty) ? urlBase : locationUrl;

  // Extract services
  final serviceRegex = RegExp(r'<service>([\s\S]*?)</service>');
  final services = <Map<String, String>>[];

  for (final sm in serviceRegex.allMatches(descXml)) {
    final sXml = sm.group(1)!;
    final sType = getTag(sXml, 'serviceType') ?? '';
    final sId = getTag(sXml, 'serviceId') ?? '';
    final scpdUrl = getTag(sXml, 'SCPDURL') ?? '';
    final controlUrl = getTag(sXml, 'controlURL') ?? '';
    final eventSubUrl = getTag(sXml, 'eventSubURL') ?? '';

    services.add({
      'serviceType': sType,
      'serviceId': sId,
      'SCPDURL': scpdUrl,
      'controlURL': controlUrl,
      'eventSubURL': eventSubUrl,
    });
  }

  print('\nServices Found: ${services.length}');
  final parsedSummary = {
    'friendlyName': friendlyName,
    'manufacturer': manufacturer,
    'modelName': modelName,
    'modelNumber': modelNumber,
    'UDN': udn,
    'URLBase': urlBase,
    'resolvedBaseUrl': baseUrl,
    'services': <Map<String, dynamic>>[],
  };

  for (final s in services) {
    final scpdFull = Uri.parse(baseUrl).resolve(s['SCPDURL']!).toString();
    final ctrlFull = Uri.parse(baseUrl).resolve(s['controlURL']!).toString();
    final eventFull = Uri.parse(baseUrl).resolve(s['eventSubURL']!).toString();

    print('\nService: ${s['serviceType']}');
    print('  Control URL:  $ctrlFull');
    print('  EventSub URL: $eventFull');
    print('  SCPD URL:     $scpdFull');

    // Fetch SCPD document
    String fileName = 'scpd.xml';
    if (s['serviceType']!.contains('AVTransport')) {
      fileName = 'scpd-avt.xml';
    } else if (s['serviceType']!.contains('RenderingControl')) {
      fileName = 'scpd-rc.xml';
    } else if (s['serviceType']!.contains('ConnectionManager')) {
      fileName = 'scpd-cm.xml';
    }

    final scpdReq = await client.getUrl(Uri.parse(scpdFull));
    final scpdResp = await scpdReq.close();
    final scpdBytes = await scpdResp.fold<List<int>>([], (prev, elem) => prev..addAll(elem));
    final scpdFile = File('${fixturesDir.path}/$fileName');
    await scpdFile.writeAsBytes(scpdBytes);
    print('  Saved $fileName (${scpdBytes.length} bytes)');

    final scpdXml = utf8.decode(scpdBytes);
    final actionMatches = RegExp(r'<action>\s*<name>([^<]+)</name>').allMatches(scpdXml);
    final actions = actionMatches.map((m) => m.group(1)!.trim()).toList();

    (parsedSummary['services'] as List).add({
      'serviceType': s['serviceType'],
      'serviceId': s['serviceId'],
      'controlUrl': ctrlFull,
      'eventSubUrl': eventFull,
      'scpdUrl': scpdFull,
      'scpdFile': fileName,
      'actions': actions,
    });

    if (s['serviceType']!.contains('AVTransport')) {
      print('  AVTransport Actions (${actions.length}): ${actions.join(", ")}');
      print('  Has Seek: ${actions.contains("Seek")}');
      print('  Has Pause: ${actions.contains("Pause")}');
      print('  Has SetNextAVTransportURI: ${actions.contains("SetNextAVTransportURI")}');
    }

    if (s['serviceType']!.contains('RenderingControl')) {
      print('  RenderingControl Actions (${actions.length}): ${actions.join(", ")}');
      print('  Has SetVolume: ${actions.contains("SetVolume")}');
      print('  Has GetVolume: ${actions.contains("GetVolume")}');
      final valRange = RegExp(r'<allowedValueRange>[\s\S]*?<minimum>([^<]+)</minimum>[\s\S]*?<maximum>([^<]+)</maximum>[\s\S]*?<step>([^<]+)</step>')
          .firstMatch(scpdXml);
      if (valRange != null) {
        print('  Volume Range: min=${valRange.group(1)}, max=${valRange.group(2)}, step=${valRange.group(3)}');
      }
    }
  }

  final summaryFile = File('/home/kali/zc/phase0/evidence/P0-07/description_summary.json');
  summaryFile.parent.createSync(recursive: true);
  await summaryFile.writeAsString(JsonEncoder.withIndent('  ').convert(parsedSummary));
  print('\nSummary saved to ${summaryFile.path}');

  client.close();
}
