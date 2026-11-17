#!/usr/bin/env python3
import http.server
import socketserver
import os
import re
import sys
import mimetypes
import logging
from datetime import datetime

MEDIA_ROOT = "/home/kali/zc/phase0/media"
HOST = "192.168.1.42"
PORT = 8080
LOG_FILE = "/home/kali/zc/phase0/evidence/P0-04/lan_host.log"

os.makedirs(os.path.dirname(LOG_FILE), exist_ok=True)
logging.basicConfig(
    level=logging.INFO,
    format='%(asctime)s [%(levelname)s] %(message)s',
    handlers=[
        logging.FileHandler(LOG_FILE, mode='a', encoding='utf-8'),
        logging.StreamHandler(sys.stdout)
    ]
)

class RangeHTTPRequestHandler(http.server.BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, format, *args):
        logging.info(f"{self.client_address[0]}:{self.client_address[1]} - {format % args}")

    def do_HEAD(self):
        self.handle_request(send_body=False)

    def do_GET(self):
        self.handle_request(send_body=True)

    def handle_request(self, send_body=True):
        raw_path = self.path.split('?')[0].split('#')[0]
        # Prevent path traversal
        norm_path = os.path.normpath(raw_path.lstrip('/'))
        if norm_path.startswith('..') or norm_path.startswith('/'):
            self.send_error(404, "File Not Found")
            return

        file_path = os.path.join(MEDIA_ROOT, norm_path)
        if not os.path.isfile(file_path):
            self.send_error(404, "File Not Found")
            return

        file_size = os.path.getsize(file_path)
        content_type, _ = mimetypes.guess_type(file_path)
        if not content_type:
            if file_path.endswith('.m3u8'):
                content_type = 'application/vnd.apple.mpegurl'
            elif file_path.endswith('.ts'):
                content_type = 'video/mp2t'
            elif file_path.endswith('.mkv'):
                content_type = 'video/x-matroska'
            elif file_path.endswith('.flac'):
                content_type = 'audio/flac'
            else:
                content_type = 'application/octet-stream'

        range_header = self.headers.get('Range')
        
        # Log request headers of interest (especially from Smart TV)
        for h in ['User-Agent', 'Range', 'getcontentFeatures.dlna.org', 'transferMode.dlna.org', 'Accept']:
            if self.headers.get(h):
                logging.info(f"Header {h}: {self.headers.get(h)}")

        if not range_header:
            # Full 200 OK
            self.send_response(200)
            self.send_header("Content-Type", content_type)
            self.send_header("Content-Length", str(file_size))
            self.send_header("Accept-Ranges", "bytes")
            self.send_header("Connection", "keep-alive")
            self.end_headers()
            if send_body:
                with open(file_path, "rb") as f:
                    self.copy_bytes(f, file_size)
            return

        # Parse Range header: bytes=start-end, bytes=start-, bytes=-suffix
        match = re.match(r"^bytes=(\d*)-(\d*)$", range_header.strip())
        if not match:
            self.send_error(400, "Bad Request: Invalid Range Header")
            return

        start_str, end_str = match.groups()
        if start_str and end_str:
            start = int(start_str)
            end = int(end_str)
        elif start_str and not end_str:
            start = int(start_str)
            end = file_size - 1
        elif not start_str and end_str:
            suffix_len = int(end_str)
            start = max(0, file_size - suffix_len)
            end = file_size - 1
        else:
            self.send_error(400, "Bad Request: Empty Range")
            return

        if start >= file_size or end >= file_size or start > end:
            self.send_response(416)
            self.send_header("Content-Range", f"bytes */{file_size}")
            self.send_header("Content-Length", "0")
            self.send_header("Accept-Ranges", "bytes")
            self.end_headers()
            return

        length = end - start + 1
        self.send_response(206)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(length))
        self.send_header("Content-Range", f"bytes {start}-{end}/{file_size}")
        self.send_header("Accept-Ranges", "bytes")
        self.send_header("Connection", "keep-alive")
        self.end_headers()

        if send_body:
            with open(file_path, "rb") as f:
                f.seek(start)
                self.copy_bytes(f, length)

    def copy_bytes(self, source, length):
        remaining = length
        buf_size = 65536
        while remaining > 0:
            to_read = min(remaining, buf_size)
            data = source.read(to_read)
            if not data:
                break
            try:
                self.wfile.write(data)
                remaining -= len(data)
            except (ConnectionResetError, BrokenPipeError):
                logging.warning("Client disconnected prematurely")
                break

class ThreadedHTTPServer(socketserver.ThreadingMixIn, http.server.HTTPServer):
    daemon_threads = True
    allow_reuse_address = True

if __name__ == "__main__":
    server_address = (HOST, PORT)
    logging.info(f"Starting Zinc Cast LAN File Host at http://{HOST}:{PORT}/ serving {MEDIA_ROOT}")
    try:
        httpd = ThreadedHTTPServer(server_address, RangeHTTPRequestHandler)
        httpd.serve_forever()
    except Exception as e:
        logging.error(f"Server exception: {e}")
