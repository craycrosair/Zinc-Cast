"""Opens a sample of a playlist's channels and counts what happens. Prints counts only, no addresses.

  playlist_sample.py probe PLAYLIST_URL COUNT   with ffprobe: which are up, and what they are made of
  playlist_sample.py app RESULTS.jsonl...       sums up what PlaybackMatrixTest wrote on an emulator
"""
import collections
import concurrent.futures
import json
import random
import re
import subprocess
import sys
import urllib.request


def entries(text):
    options = {}
    for line in map(str.strip, text.splitlines()):
        if line.startswith("#EXTINF"):
            options = {"geo": "[Geo-blocked]" in line}
        elif line.startswith("#EXTVLCOPT:"):
            key, _, value = line[11:].partition("=")
            options[key] = value
        elif line and not line.startswith("#"):
            if line.startswith(("http://", "https://")):
                yield line, options
            options = {}


def why(err):
    for pattern, reason in [
        (r"403 Forbidden|401 Unauthorized|451", "refused (401, 403, 451)"),
        (r"404 Not Found|410", "gone (404)"),
        (r"5XX|50\d", "server error (5xx)"),
        (r"4XX", "refused (other 4xx)"),
        (r"resolve|Name or service", "server name gone"),
        (r"timed out|TIMEOUT", "no answer"),
        (r"refused|Network is unreachable|No route|reset|Input/output", "no connection"),
        (r"certificate|TLS|tls|SSL", "certificate or TLS"),
        (r"Invalid data|EOF|End of file", "not a stream"),
    ]:
        if re.search(pattern, err):
            return reason
    return "other"


def probe(item):
    url, o = item
    command = ["ffprobe", "-v", "error", "-rw_timeout", "10000000", "-analyzeduration", "4000000", "-probesize", "4000000",
               "-user_agent", o.get("http-user-agent", "ZincCast"), "-show_entries", "stream=codec_type,codec_name,pix_fmt", "-of", "json"]
    if "http-referrer" in o:
        command += ["-referer", o["http-referrer"]]
    result = {"scheme": url.split(":")[0], "geo": o.get("geo", False), "video": [], "audio": [], "why": None}
    try:
        p = subprocess.run([*command, "-i", url], capture_output=True, timeout=35, check=False)
        for s in json.loads(p.stdout or b"{}").get("streams", []):
            if s.get("codec_type") in ("video", "audio"):
                ten = " 10-bit" if "10" in s.get("pix_fmt", "") else ""
                result[s["codec_type"]].append(s.get("codec_name", "unknown") + ten)
        if not result["video"] and not result["audio"]:
            result["why"] = why(p.stderr.decode(errors="replace"))
    except subprocess.TimeoutExpired:
        result["why"] = "no answer"
    except ValueError:
        result["why"] = "other"
    return result


def table(title, counter, total):
    print(f"\n{title}")
    for name, n in counter.most_common(25):
        print(f"  {n:5} {100 * n / max(total, 1):5.1f} %  {name}")


def run_probe(url, count):
    with urllib.request.urlopen(url, timeout=60) as f:
        everything = list(entries(f.read().decode("utf-8", "replace")))
    sample = random.Random(20261223).sample(everything, min(count, len(everything)))
    with concurrent.futures.ThreadPoolExecutor(64) as pool:
        results = list(pool.map(probe, sample))
    up = [r for r in results if not r["why"]]
    print(f"{len(everything)} web channels in the list, {len(sample)} opened, {len(up)} answered with a stream")
    table("Why the others didn't", collections.Counter(r["why"] for r in results if r["why"]), len(sample))
    for scheme in ("https", "http"):
        part = [r for r in results if r["scheme"] == scheme]
        print(f"\n{scheme}: {sum(not r['why'] for r in part)} of {len(part)} up")
    geo = [r for r in results if r["geo"]]
    print(f"marked geo-blocked: {sum(not r['why'] for r in geo)} of {len(geo)} up")
    table("Pictures of those that are up (first of each kind)", collections.Counter(v for r in up for v in sorted(set(r["video"])) or ["none"]), len(up))
    table("Sound of those that are up", collections.Counter(a for r in up for a in sorted(set(r["audio"])) or ["none"]), len(up))


def run_app(paths):
    rows = []
    for path in paths:
        with open(path, encoding="utf-8") as f:
            rows += [r for r in map(json.loads, f) if "result" in r]
    print(f"{len(rows)} channels opened in the app")
    table("Result", collections.Counter(re.sub(r"\s*\(timeout.*", "", r["result"]) for r in rows), len(rows))
    table("Reason shown for a failure", collections.Counter(f"{r.get('failureCategory')}: {r.get('failureMessage')}" for r in rows if r["result"] == "FAIL"), len(rows))
    table("Notice while playing", collections.Counter(r["notice"] for r in rows if r.get("notice")), len(rows))
    table("Sound decoder", collections.Counter(d for r in rows for d in sorted(set(r.get("decoders", []))) if d.startswith("audio:")), len(rows))
    http = [r for r in rows if r["scheme"] == "http"]
    print(f"\nhttp: {sum(r['result'].startswith('PLAYED') for r in http)} of {len(http)} played")


if __name__ == "__main__":
    if sys.argv[1] == "probe":
        run_probe(sys.argv[2], int(sys.argv[3]))
    else:
        run_app(sys.argv[2:])
