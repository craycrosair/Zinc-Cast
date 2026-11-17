#!/usr/bin/env python3
import os
import subprocess
import hashlib
import json

MEDIA_DIR = "/home/kali/zc/phase0/media"
BIN_DIR = "/home/kali/zc/phase0/harness/bin"
FFMPEG = os.path.join(BIN_DIR, "ffmpeg")
FFPROBE = os.path.join(BIN_DIR, "ffprobe")

os.makedirs(MEDIA_DIR, exist_ok=True)

def run(cmd):
    print(f"Executing: {' '.join(cmd)}")
    res = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
    if res.returncode != 0:
        print(f"Error executing command: {res.stderr}")
        raise RuntimeError(f"Command failed: {res.stderr}")

print("Generating M1: 1080p H.264 + AAC MP4 (10s)...")
m1_path = os.path.join(MEDIA_DIR, "M1_1080p_h264_aac.mp4")
run([
    FFMPEG, "-y",
    "-f", "lavfi", "-i", "testsrc=duration=10:size=1920x1080:rate=24",
    "-f", "lavfi", "-i", "sine=frequency=1000:duration=10",
    "-c:v", "libx264", "-pix_fmt", "yuv420p", "-profile:v", "high", "-level", "4.0", "-b:v", "3000k",
    "-c:a", "aac", "-b:a", "192k", "-ar", "48000",
    "-movflags", "+faststart",
    m1_path
])

print("Generating M2: 4K HEVC MP4 (10s)...")
m2_path = os.path.join(MEDIA_DIR, "M2_4k_hevc_aac.mp4")
run([
    FFMPEG, "-y",
    "-f", "lavfi", "-i", "testsrc=duration=10:size=3840x2160:rate=24",
    "-f", "lavfi", "-i", "sine=frequency=1000:duration=10",
    "-c:v", "libx265", "-pix_fmt", "yuv420p", "-b:v", "8000k",
    "-c:a", "aac", "-b:a", "192k", "-ar", "48000",
    "-movflags", "+faststart",
    m2_path
])

print("Generating M3: 1080p H.264 + AAC MKV (10s)...")
m3_path = os.path.join(MEDIA_DIR, "M3_1080p_h264_aac.mkv")
run([
    FFMPEG, "-y",
    "-f", "lavfi", "-i", "testsrc=duration=10:size=1920x1080:rate=24",
    "-f", "lavfi", "-i", "sine=frequency=1000:duration=10",
    "-c:v", "libx264", "-pix_fmt", "yuv420p", "-b:v", "3000k",
    "-c:a", "aac", "-b:a", "192k", "-ar", "48000",
    m3_path
])

print("Generating M4: continuous MPEG-TS H.264 + AAC (10s)...")
m4_path = os.path.join(MEDIA_DIR, "M4_continuous_h264_aac.ts")
run([
    FFMPEG, "-y",
    "-f", "lavfi", "-i", "testsrc=duration=10:size=1920x1080:rate=24",
    "-f", "lavfi", "-i", "sine=frequency=1000:duration=10",
    "-c:v", "libx264", "-pix_fmt", "yuv420p", "-b:v", "3000k",
    "-c:a", "aac", "-b:a", "192k", "-ar", "48000",
    m4_path
])

print("Generating M5: unencrypted HLS media playlist and segments (10s)...")
m5_dir = os.path.join(MEDIA_DIR, "M5_hls")
os.makedirs(m5_dir, exist_ok=True)
m5_playlist = os.path.join(m5_dir, "media.m3u8")
run([
    FFMPEG, "-y",
    "-f", "lavfi", "-i", "testsrc=duration=10:size=1920x1080:rate=24",
    "-f", "lavfi", "-i", "sine=frequency=1000:duration=10",
    "-c:v", "libx264", "-pix_fmt", "yuv420p", "-b:v", "3000k",
    "-c:a", "aac", "-b:a", "192k", "-ar", "48000",
    "-hls_time", "3", "-hls_list_size", "0", "-hls_segment_filename", os.path.join(m5_dir, "segment_%03d.ts"),
    m5_playlist
])

print("Generating M6: HLS master playlist with two variants (1080p and 720p)...")
m6_dir = os.path.join(MEDIA_DIR, "M6_hls_master")
os.makedirs(m6_dir, exist_ok=True)
m6_1080p = os.path.join(m6_dir, "v_1080p.m3u8")
run([
    FFMPEG, "-y",
    "-f", "lavfi", "-i", "testsrc=duration=10:size=1920x1080:rate=24",
    "-f", "lavfi", "-i", "sine=frequency=1000:duration=10",
    "-c:v", "libx264", "-pix_fmt", "yuv420p", "-b:v", "3500k",
    "-c:a", "aac", "-b:a", "192k", "-ar", "48000",
    "-hls_time", "3", "-hls_list_size", "0", "-hls_segment_filename", os.path.join(m6_dir, "seg_1080p_%03d.ts"),
    m6_1080p
])

m6_720p = os.path.join(m6_dir, "v_720p.m3u8")
run([
    FFMPEG, "-y",
    "-f", "lavfi", "-i", "testsrc=duration=10:size=1280x720:rate=24",
    "-f", "lavfi", "-i", "sine=frequency=1000:duration=10",
    "-c:v", "libx264", "-pix_fmt", "yuv420p", "-b:v", "1800k",
    "-c:a", "aac", "-b:a", "128k", "-ar", "48000",
    "-hls_time", "3", "-hls_list_size", "0", "-hls_segment_filename", os.path.join(m6_dir, "seg_720p_%03d.ts"),
    m6_720p
])

m6_master = os.path.join(m6_dir, "master.m3u8")
with open(m6_master, "w") as f:
    f.write("#EXTM3U\n")
    f.write("#EXT-X-VERSION:3\n")
    f.write("#EXT-X-STREAM-INF:BANDWIDTH=3800000,RESOLUTION=1920x1080,CODECS=\"avc1.640028,mp4a.40.2\"\n")
    f.write("v_1080p.m3u8\n")
    f.write("#EXT-X-STREAM-INF:BANDWIDTH=2000000,RESOLUTION=1280x720,CODECS=\"avc1.64001f,mp4a.40.2\"\n")
    f.write("v_720p.m3u8\n")

print("Generating M7: Audio formats (MP3, AAC/M4A, FLAC)...")
m7_mp3 = os.path.join(MEDIA_DIR, "M7_audio_sample.mp3")
run([
    FFMPEG, "-y",
    "-f", "lavfi", "-i", "sine=frequency=440:duration=10",
    "-c:a", "libmp3lame", "-b:a", "192k", "-ar", "44100",
    m7_mp3
])

m7_m4a = os.path.join(MEDIA_DIR, "M7_audio_sample.m4a")
run([
    FFMPEG, "-y",
    "-f", "lavfi", "-i", "sine=frequency=440:duration=10",
    "-c:a", "aac", "-b:a", "192k", "-ar", "48000",
    m7_m4a
])

m7_flac = os.path.join(MEDIA_DIR, "M7_audio_sample.flac")
run([
    FFMPEG, "-y",
    "-f", "lavfi", "-i", "sine=frequency=440:duration=10",
    "-c:a", "flac", "-ar", "48000",
    m7_flac
])

print("Generating M8: High-bitrate 1080p benchmark asset (30s, ~15 Mbps)...")
m8_path = os.path.join(MEDIA_DIR, "M8_benchmark_highbitrate.mp4")
run([
    FFMPEG, "-y",
    "-f", "lavfi", "-i", "testsrc=duration=30:size=1920x1080:rate=30",
    "-f", "lavfi", "-i", "sine=frequency=1000:duration=30",
    "-c:v", "libx264", "-pix_fmt", "yuv420p", "-b:v", "15000k", "-maxrate", "18000k", "-bufsize", "30000k",
    "-c:a", "aac", "-b:a", "256k", "-ar", "48000",
    "-movflags", "+faststart",
    m8_path
])

print("Generation complete! Now probing with ffprobe and calculating SHA-256...")

assets = [
    ("M1", m1_path),
    ("M2", m2_path),
    ("M3", m3_path),
    ("M4", m4_path),
    ("M5", m5_playlist),
    ("M6", m6_master),
    ("M7_MP3", m7_mp3),
    ("M7_M4A", m7_m4a),
    ("M7_FLAC", m7_flac),
    ("M8", m8_path)
]

inventory = []

for asset_id, path in assets:
    size = os.path.getsize(path)
    h = hashlib.sha256()
    with open(path, "rb") as f:
        while chunk := f.read(65536):
            h.update(chunk)
    sha256 = h.hexdigest()
    
    probe_json_path = os.path.join(MEDIA_DIR, f"ffprobe-{asset_id}.json")
    probe_cmd = [
        FFPROBE, "-v", "quiet", "-print_format", "json",
        "-show_format", "-show_streams", path
    ]
    res = subprocess.run(probe_cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
    probe_data = json.loads(res.stdout) if res.stdout else {}
    with open(probe_json_path, "w") as f:
        json.dump(probe_data, f, indent=2)
        
    fmt = probe_data.get("format", {})
    streams = probe_data.get("streams", [])
    video_stream = next((s for s in streams if s.get("codec_type") == "video"), {})
    audio_stream = next((s for s in streams if s.get("codec_type") == "audio"), {})
    
    inventory.append({
        "id": asset_id,
        "filename": os.path.basename(path),
        "path": path,
        "size_bytes": size,
        "sha256": sha256,
        "format_name": fmt.get("format_name", "N/A"),
        "duration_sec": fmt.get("duration", "N/A"),
        "bitrate_bps": fmt.get("bit_rate", "N/A"),
        "video_codec": video_stream.get("codec_name", "none"),
        "video_res": f"{video_stream.get('width','')}x{video_stream.get('height','')}" if video_stream else "none",
        "audio_codec": audio_stream.get("codec_name", "none"),
        "audio_sample_rate": audio_stream.get("sample_rate", "none"),
        "audio_channels": audio_stream.get("channels", "none"),
        "synthetic": True
    })

inv_path = os.path.join(MEDIA_DIR, "inventory.json")
with open(inv_path, "w") as f:
    json.dump(inventory, f, indent=2)

print("Inventory saved to:", inv_path)
