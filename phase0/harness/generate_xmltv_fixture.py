import gzip
import os

xml_path = '/home/kali/zc/phase0/media/xmltv_benchmark_50mb.xml'
gz_path = '/home/kali/zc/phase0/media/xmltv_benchmark_50mb.xml.gz'

print(f"Generating 50 MB synthetic XMLTV fixture at {xml_path}...")

num_channels = 150
target_size_bytes = 52 * 1024 * 1024 # ~52 MB

with open(xml_path, 'w', encoding='utf-8') as f:
    f.write('<?xml version="1.0" encoding="UTF-8"?>\n')
    f.write('<!DOCTYPE tv SYSTEM "xmltv.dtd">\n')
    f.write('<tv source-info-url="http://www.xmltv.org" source-info-name="ZincCast Test Fixture">\n')

    # Channels
    for i in range(1, num_channels + 1):
        f.write(f'  <channel id="channel_{i}">\n')
        f.write(f'    <display-name>Channel {i} HD</display-name>\n')
        f.write(f'    <icon src="http://example.com/icons/ch{i}.png" />\n')
        f.write('  </channel>\n')

    prog_id = 1
    # Loop programmes until file size reaches target
    while f.tell() < target_size_bytes:
        ch_idx = (prog_id % num_channels) + 1
        start_hour = (prog_id % 24)
        stop_hour = (start_hour + 1) % 24
        start_ts = f"20261116{start_hour:02d}0000 +0000"
        stop_ts = f"20261116{stop_hour:02d}0000 +0000"

        f.write(f'  <programme start="{start_ts}" stop="{stop_ts}" channel="channel_{ch_idx}">\n')
        f.write(f'    <title lang="en">Zinc Cast Broadcast Episode #{prog_id}</title>\n')
        f.write(f'    <desc lang="en">In-depth technical analysis and demonstration of distributed media casting architectures and UPnP playback engines across heterogenous LAN devices.</desc>\n')
        f.write(f'    <category lang="en">Technology</category>\n')
        f.write(f'    <category lang="en">Science</category>\n')
        f.write(f'    <rating system="MPAA"><value>TV-G</value></rating>\n')
        f.write('  </programme>\n')
        prog_id += 1

    f.write('</tv>\n')

raw_size = os.path.getsize(xml_path)
print(f"Generated raw XMLTV file: {raw_size} bytes ({(raw_size / (1024*1024)):.2f} MB), {prog_id - 1} programmes across {num_channels} channels.")

print(f"Compressing to {gz_path}...")
with open(xml_path, 'rb') as f_in, gzip.open(gz_path, 'wb') as f_out:
    while True:
        buf = f_in.read(1024 * 1024)
        if not buf:
            break
        f_out.write(buf)

gz_size = os.path.getsize(gz_path)
print(f"Compressed GZ file: {gz_size} bytes ({(gz_size / (1024*1024)):.2f} MB)")

