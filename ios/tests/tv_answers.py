"""The made-up TV's answer to a search on UDP 1900. Usage: tv_answers.py IP PORT"""
import socket
import sys

ip, port = sys.argv[1], sys.argv[2]
s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEPORT, 1)
s.bind((ip, 1900))
print("listening", flush=True)
while True:
    data, sender = s.recvfrom(4096)
    print(sender, data[:40], flush=True)
    if data.startswith(b"M-SEARCH"):
        s.sendto(f"HTTP/1.1 200 OK\r\nCACHE-CONTROL: max-age=1800\r\nLOCATION: http://{ip}:{port}/desc.xml\r\n"
                 "ST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n"
                 "USN: uuid:7a1e0000-0000-4000-8000-000000000001::urn:schemas-upnp-org:device:MediaRenderer:1\r\n\r\n".encode(), sender)
