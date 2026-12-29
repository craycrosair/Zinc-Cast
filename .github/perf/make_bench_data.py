"""Input for bench.rs: make_bench_data.py <folder>. Made up, except the filter lists where they can be had."""
import gzip
import pathlib
import random
import subprocess
import sys

out = pathlib.Path(sys.argv[1])
out.mkdir(exist_ok=True)
random.seed(1)
W = ["".join(random.choice("abcdefghijklmnopqrstuvwxyz") for _ in range(random.randint(3, 9))) for _ in range(9000)]


def w():
    return random.choice(W)


def site():
    return w() + random.choice(["", "-" + w()]) + "." + random.choice(
        ["com", "net", "org", "co.uk", "io", "de", "com.br", "ru", "xyz", "co.in"])


got = [subprocess.run(["curl", "-fsSL", "-m", "60", f"https://easylist.to/easylist/{n}.txt"], capture_output=True).stdout
       for n in ("easylist", "easyprivacy")]
lines = b"\n".join(got).decode().splitlines()
if len(lines) < 10_000:
    print("filter lists: made up")
    lines = ["[Adblock Plus 2.0]"]
    for _ in range(60_000):
        r = random.random()
        lines.append(f"||{site()}^" + random.choice(["", "$third-party", "$script,third-party", "$popup"]) if r < .5
                     else f"/{w()}/{w()}-" + random.choice(["*.js", "", "ad."]) if r < .62
                     else f"@@||{site()}/{w()}.js$script,domain={site()}|{site()}" if r < .66
                     else f"/^https?:\\/\\/[a-z]{{8,15}}\\.{w()}\\/[0-9]{{3,6}}/$script" if r < .68
                     else f"##.{w()}-{w()}" if r < .88
                     else f"{site()},{site()}##.{w()} > div[class^=\"{w()}\"]")
else:
    print("filter lists: EasyList and EasyPrivacy,", len(lines), "lines")
(out / "list.txt").write_text("\n".join(lines))
blocked = [x[2:].split("^")[0] for x in lines if x.startswith("||") and "^" in x and "/" not in x and "*" not in x]
(out / "urls.txt").write_text("\n".join(
    f"https://{random.choice(['www', 'cdn', 'ads', 'static1'])}.{random.choice(blocked) if random.random() < .3 else site()}"
    f"/{w()}/{w()}-{i}.js?x={random.random()}\thttps://www.{site()}/watch/{i}" for i in range(4000)))
(out / "list.m3u").write_text("#EXTM3U\n" + "\n".join(
    f'#EXTINF:-1 tvg-id="{w()}.{i}" tvg-logo="https://i.example/{w()}.png" group-title="{w()}",{w().title()} TV {i}\n'
    f"https://{site()}/live/{i}/index.m3u8" for i in range(40_000)))
guide = ['<?xml version="1.0"?><tv>']
guide += [f'<channel id="c{c}"><display-name>Channel {c}</display-name></channel>' for c in range(300)]
for c in range(300):
    for h in range(144):
        at = f"202612{25 + h // 48}{h // 2 % 24:02d}"
        guide.append(f'<programme start="{at}{h % 2 * 30:02d}00 +0000" stop="{at}{h % 2 * 30 + 29:02d}00 +0000" channel="c{c}">'
                     f'<title>{w()} &amp; {w()}</title><desc>{" ".join(w() for _ in range(20))}</desc></programme>')
(out / "g.xml.gz").write_bytes(gzip.compress("\n".join([*guide, "</tv>"]).encode(), 6))
(out / "s.srt").write_text("".join(
    f"{i}\n{i // 3600:02d}:{i // 60 % 60:02d}:{i % 60:02d},000 --> {i // 3600:02d}:{i // 60 % 60:02d}:{i % 60:02d},900\n<i>{w()} {w()}</i>\n\n"
    for i in range(1, 20_000)))
subprocess.run(["ffmpeg", "-v", "error", "-f", "lavfi", "-i", "testsrc2=s=1280x720:r=30", "-f", "lavfi", "-i", "sine=440", "-t", "12",
                "-c:v", "libx264", "-preset", "ultrafast", "-b:v", "20M", "-c:a", "aac", "-y", str(out / "v.ts")], check=True)
