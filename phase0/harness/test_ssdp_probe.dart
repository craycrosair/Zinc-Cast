import 'dart:io';
import 'dart:convert';

void main() async {
  final socket = await RawDatagramSocket.bind(InternetAddress.anyIPv4, 0);
  socket.broadcastEnabled = true;
  socket.multicastLoopback = true;

  final multicastAddress = InternetAddress('239.255.255.250');
  const port = 1900;

  final searchMsg = 
    'M-SEARCH * HTTP/1.1\r\n'
    'HOST: 239.255.255.250:1900\r\n'
    'MAN: "ssdp:discover"\r\n'
    'MX: 2\r\n'
    'ST: ssdp:all\r\n'
    '\r\n';

  print('Binding socket on ${socket.address.address}:${socket.port}');
  print('Sending M-SEARCH ssdp:all to 239.255.255.250:1900...');
  
  socket.listen((RawSocketEvent event) {
    if (event == RawSocketEvent.read) {
      final dg = socket.receive();
      if (dg != null) {
        final resp = utf8.decode(dg.data, allowMalformed: true);
        print('--- Received from ${dg.address.address}:${dg.port} ---');
        print(resp.trim());
      }
    }
  });

  socket.send(utf8.encode(searchMsg), multicastAddress, port);
  await Future.delayed(Duration(milliseconds: 300));
  socket.send(utf8.encode(searchMsg), multicastAddress, port);
  await Future.delayed(Duration(milliseconds: 300));
  socket.send(utf8.encode(searchMsg), multicastAddress, port);

  await Future.delayed(Duration(seconds: 4));
  socket.close();
  print('Done probe.');
}
