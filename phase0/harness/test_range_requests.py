#!/usr/bin/env python3
import urllib.request
import hashlib
import os
import sys

BASE_URL = "http://192.168.1.42:8080"
M1_PATH = "/home/kali/zc/phase0/media/M1_1080p_h264_aac.mp4"
M1_SIZE = os.path.getsize(M1_PATH)
OUT_LOG = "/home/kali/zc/phase0/evidence/P0-04/range_test_results.txt"

results = []

def record(test_name, passed, details):
    status = "PASS" if passed else "FAIL"
    entry = f"[{status}] {test_name}: {details}"
    print(entry)
    results.append(entry)

print(f"Testing LAN File Host at {BASE_URL} with M1 ({M1_SIZE} bytes)...")

# 1. Full GET
try:
    req = urllib.request.Request(f"{BASE_URL}/M1_1080p_h264_aac.mp4")
    with urllib.request.urlopen(req, timeout=5) as resp:
        data = resp.read()
        code = resp.status
        clen = resp.headers.get("Content-Length")
        crange = resp.headers.get("Content-Range")
        aranges = resp.headers.get("Accept-Ranges")
        h = hashlib.sha256(data).hexdigest()
        with open(M1_PATH, "rb") as f:
            expected_h = hashlib.sha256(f.read()).hexdigest()
        passed = (code == 200 and int(clen) == M1_SIZE and aranges == "bytes" and h == expected_h)
        record("1. Full GET", passed, f"Status: {code}, Length: {clen}, SHA256 Match: {h == expected_h}")
except Exception as e:
    record("1. Full GET", False, f"Exception: {e}")

# 2. HEAD Request
try:
    class HeadRequest(urllib.request.Request):
        def get_method(self):
            return "HEAD"
    req = HeadRequest(f"{BASE_URL}/M1_1080p_h264_aac.mp4")
    with urllib.request.urlopen(req, timeout=5) as resp:
        code = resp.status
        clen = resp.headers.get("Content-Length")
        body = resp.read()
        passed = (code == 200 and int(clen) == M1_SIZE and len(body) == 0)
        record("2. HEAD Request", passed, f"Status: {code}, Content-Length: {clen}, Body length: {len(body)}")
except Exception as e:
    record("2. HEAD Request", False, f"Exception: {e}")

# 3. bytes=0-0 (Single byte)
try:
    req = urllib.request.Request(f"{BASE_URL}/M1_1080p_h264_aac.mp4", headers={"Range": "bytes=0-0"})
    with urllib.request.urlopen(req, timeout=5) as resp:
        data = resp.read()
        code = resp.status
        crange = resp.headers.get("Content-Range")
        with open(M1_PATH, "rb") as f:
            expected_byte = f.read(1)
        passed = (code == 206 and crange == f"bytes 0-0/{M1_SIZE}" and data == expected_byte)
        record("3. Range bytes=0-0", passed, f"Status: {code}, Content-Range: {crange}, Byte match: {data == expected_byte}")
except Exception as e:
    record("3. Range bytes=0-0", False, f"Exception: {e}")

# 4. bytes=0-1023 (First 1024 bytes)
try:
    req = urllib.request.Request(f"{BASE_URL}/M1_1080p_h264_aac.mp4", headers={"Range": "bytes=0-1023"})
    with urllib.request.urlopen(req, timeout=5) as resp:
        data = resp.read()
        code = resp.status
        crange = resp.headers.get("Content-Range")
        with open(M1_PATH, "rb") as f:
            expected_data = f.read(1024)
        passed = (code == 206 and crange == f"bytes 0-1023/{M1_SIZE}" and hashlib.sha256(data).hexdigest() == hashlib.sha256(expected_data).hexdigest())
        record("4. Range bytes=0-1023", passed, f"Status: {code}, Content-Range: {crange}, Hash match: {data == expected_data}")
except Exception as e:
    record("4. Range bytes=0-1023", False, f"Exception: {e}")

# 5. Mid-file Range bytes=5000-9999 (5000 bytes)
try:
    req = urllib.request.Request(f"{BASE_URL}/M1_1080p_h264_aac.mp4", headers={"Range": "bytes=5000-9999"})
    with urllib.request.urlopen(req, timeout=5) as resp:
        data = resp.read()
        code = resp.status
        crange = resp.headers.get("Content-Range")
        with open(M1_PATH, "rb") as f:
            f.seek(5000)
            expected_data = f.read(5000)
        passed = (code == 206 and crange == f"bytes 5000-9999/{M1_SIZE}" and data == expected_data)
        record("5. Mid-file Range bytes=5000-9999", passed, f"Status: {code}, Content-Range: {crange}, Match: {data == expected_data}")
except Exception as e:
    record("5. Mid-file Range bytes=5000-9999", False, f"Exception: {e}")

# 6. Open-ended Range bytes=1000000-
try:
    req = urllib.request.Request(f"{BASE_URL}/M1_1080p_h264_aac.mp4", headers={"Range": "bytes=1000000-"})
    with urllib.request.urlopen(req, timeout=5) as resp:
        data = resp.read()
        code = resp.status
        crange = resp.headers.get("Content-Range")
        with open(M1_PATH, "rb") as f:
            f.seek(1000000)
            expected_data = f.read()
        passed = (code == 206 and crange == f"bytes 1000000-{M1_SIZE-1}/{M1_SIZE}" and data == expected_data)
        record("6. Open-ended Range bytes=1000000-", passed, f"Status: {code}, Content-Range: {crange}, Match: {data == expected_data}")
except Exception as e:
    record("6. Open-ended Range bytes=1000000-", False, f"Exception: {e}")

# 7. Suffix Range bytes=-2048 (Last 2048 bytes)
try:
    req = urllib.request.Request(f"{BASE_URL}/M1_1080p_h264_aac.mp4", headers={"Range": "bytes=-2048"})
    with urllib.request.urlopen(req, timeout=5) as resp:
        data = resp.read()
        code = resp.status
        crange = resp.headers.get("Content-Range")
        with open(M1_PATH, "rb") as f:
            f.seek(M1_SIZE - 2048)
            expected_data = f.read(2048)
        passed = (code == 206 and crange == f"bytes {M1_SIZE-2048}-{M1_SIZE-1}/{M1_SIZE}" and data == expected_data)
        record("7. Suffix Range bytes=-2048", passed, f"Status: {code}, Content-Range: {crange}, Match: {data == expected_data}")
except Exception as e:
    record("7. Suffix Range bytes=-2048", False, f"Exception: {e}")

# 8. Out of range bytes=99999999-99999999
try:
    req = urllib.request.Request(f"{BASE_URL}/M1_1080p_h264_aac.mp4", headers={"Range": "bytes=99999999-99999999"})
    with urllib.request.urlopen(req, timeout=5) as resp:
        record("8. Out-of-range Request", False, f"Expected 416, got {resp.status}")
except urllib.error.HTTPError as e:
    passed = (e.code == 416)
    record("8. Out-of-range Request", passed, f"Received expected HTTP {e.code} ({e.reason}), Content-Range: {e.headers.get('Content-Range')}")
except Exception as e:
    record("8. Out-of-range Request", False, f"Unexpected exception: {e}")

# 9. Unknown Token / File
try:
    req = urllib.request.Request(f"{BASE_URL}/unknown_asset_token.mp4")
    with urllib.request.urlopen(req, timeout=5) as resp:
        record("9. Unknown Token/File", False, f"Expected 404, got {resp.status}")
except urllib.error.HTTPError as e:
    passed = (e.code == 404)
    record("9. Unknown Token/File", passed, f"Received expected HTTP {e.code} ({e.reason})")
except Exception as e:
    record("9. Unknown Token/File", False, f"Unexpected exception: {e}")

# 10. Path Traversal
try:
    req = urllib.request.Request(f"{BASE_URL}/../../../../etc/passwd")
    with urllib.request.urlopen(req, timeout=5) as resp:
        record("10. Path Traversal Protection", False, f"Expected 404, got {resp.status}")
except urllib.error.HTTPError as e:
    passed = (e.code == 404)
    record("10. Path Traversal Protection", passed, f"Received expected HTTP {e.code} ({e.reason})")
except Exception as e:
    record("10. Path Traversal Protection", False, f"Unexpected exception: {e}")

with open(OUT_LOG, "w") as f:
    f.write("\n".join(results) + "\n")

print(f"\nSaved range request verification log to {OUT_LOG}")
