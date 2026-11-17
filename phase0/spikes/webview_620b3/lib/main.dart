import 'package:flutter/material.dart';
import 'package:flutter_inappwebview/flutter_inappwebview.dart';

void main() {
  WidgetsFlutterBinding.ensureInitialized();
  runApp(const MyApp());
}

class MyApp extends StatelessWidget {
  const MyApp({super.key});

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      title: 'Zinc Cast WebView Spike',
      theme: ThemeData(primarySwatch: Colors.blue),
      home: const WebViewSpikeScreen(),
    );
  }
}

class TabItem {
  final int id;
  final String title;
  final String url;
  final bool isIncognito;
  InAppWebViewController? controller;

  TabItem({
    required this.id,
    required this.title,
    required this.url,
    this.isIncognito = false,
  });
}

class WebViewSpikeScreen extends StatefulWidget {
  const WebViewSpikeScreen({super.key});

  @override
  State<WebViewSpikeScreen> createState() => _WebViewSpikeScreenState();
}

class _WebViewSpikeScreenState extends State<WebViewSpikeScreen> {
  final List<TabItem> _tabs = [
    TabItem(id: 1, title: 'HTML5 Video', url: 'https://interactive-examples.mdn.mozilla.net/media/cc0-videos/flower.mp4'),
    TabItem(id: 2, title: 'Download Test', url: 'http://192.168.1.42:8080/M1_1080p_h264_aac.mp4'),
    TabItem(id: 3, title: 'Incognito Tab', url: 'http://192.168.1.42:8080/M7_audio_sample.mp3', isIncognito: true),
  ];
  int _activeTabIndex = 0;

  final List<String> _interceptedUrls = [];
  final List<String> _detectedVideoSources = [];
  final List<String> _downloads = [];

  @override
  Widget build(BuildContext context) {
    final activeTab = _tabs[_activeTabIndex];

    return Scaffold(
      appBar: AppBar(
        title: Text('Tab ${_activeTabIndex + 1}: ${activeTab.title}'),
        actions: [
          IconButton(
            icon: const Icon(Icons.add),
            onPressed: () {
              if (_tabs.length < 5) {
                setState(() {
                  _tabs.add(TabItem(
                    id: _tabs.length + 1,
                    title: 'Media Tab ${_tabs.length + 1}',
                    url: 'http://192.168.1.42:8080/M2_4k_hevc_aac.mp4',
                  ));
                });
              }
            },
          )
        ],
      ),
      body: Column(
        children: [
          // Tab bar
          SingleChildScrollView(
            scrollDirection: Axis.horizontal,
            child: Row(
              children: List.generate(_tabs.length, (index) {
                return Padding(
                  padding: const EdgeInsets.symmetric(horizontal: 4.0),
                  child: ChoiceChip(
                    label: Text('${_tabs[index].title}${_tabs[index].isIncognito ? " (Incognito)" : ""}'),
                    selected: _activeTabIndex == index,
                    onSelected: (selected) {
                      if (selected) setState(() => _activeTabIndex = index);
                    },
                  ),
                );
              }),
            ),
          ),
          // Active WebView
          Expanded(
            child: IndexedStack(
              index: _activeTabIndex,
              children: _tabs.map((tab) {
                return InAppWebView(
                  initialUrlRequest: URLRequest(url: WebUri(tab.url)),
                  initialSettings: InAppWebViewSettings(
                    incognito: tab.isIncognito,
                    useHybridComposition: true,
                    allowsInlineMediaPlayback: true,
                    mediaPlaybackRequiresUserGesture: false,
                    useShouldInterceptRequest: true,
                  ),
                  onWebViewCreated: (controller) {
                    tab.controller = controller;
                    controller.addJavaScriptHandler(
                      handlerName: 'onVideoDetected',
                      callback: (args) {
                        final src = args.isNotEmpty ? args[0].toString() : '';
                        setState(() => _detectedVideoSources.add(src));
                        print('JS CHANNEL DETECTED VIDEO: $src');
                      },
                    );
                  },
                  onLoadStop: (controller, url) async {
                    print('WEBVIEW LOAD STOP: $url');
                    // Inject JS sniffer for video elements
                    await controller.evaluateJavascript(source: '''
                      (function() {
                        var videos = document.querySelectorAll('video');
                        videos.forEach(function(v) {
                          if (v.src) window.flutter_inappwebview.callHandler('onVideoDetected', v.src);
                          var sources = v.querySelectorAll('source');
                          sources.forEach(function(s) {
                            if (s.src) window.flutter_inappwebview.callHandler('onVideoDetected', s.src);
                          });
                        });
                      })();
                    ''');
                  },
                  shouldInterceptRequest: (controller, request) async {
                    final u = request.url.toString();
                    _interceptedUrls.add(u);
                    print('SHOULD_INTERCEPT_REQUEST: $u');
                    return null; // Let system handle default
                  },
                  onDownloadStartRequest: (controller, downloadRequest) {
                    final u = downloadRequest.url.toString();
                    _downloads.add(u);
                    print('ON_DOWNLOAD_START_REQUEST: $u (${downloadRequest.suggestedFilename})');
                  },
                );
              }).toList(),
            ),
          ),
          // Status panel
          Container(
            height: 120,
            color: Colors.grey[200],
            padding: const EdgeInsets.all(8.0),
            child: SingleChildScrollView(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text('Tabs: ${_tabs.length} | Intercepted URLs: ${_interceptedUrls.length} | Videos: ${_detectedVideoSources.length} | Downloads: ${_downloads.length}'),
                  const Divider(),
                  Text('Last Intercept: ${_interceptedUrls.isNotEmpty ? _interceptedUrls.last : "none"}', maxLines: 1),
                  Text('Last Video: ${_detectedVideoSources.isNotEmpty ? _detectedVideoSources.last : "none"}', maxLines: 1),
                  Text('Last Download: ${_downloads.isNotEmpty ? _downloads.last : "none"}', maxLines: 1),
                ],
              ),
            ),
          ),
        ],
      ),
    );
  }
}
