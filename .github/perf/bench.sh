#!/usr/bin/env bash
# On a 64-bit ARM machine like a phone's: the Rust core before and after, and FFmpeg's sound decoders
# with different compiler settings. bench.sh rust <old commit> | bench.sh sound
set -euo pipefail
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"; root="$(cd "$here/../.." && pwd)"
tmp="${RUNNER_TEMP:-/tmp}"

rust() {
    python3 "$here/make_bench_data.py" "$tmp/data"
    git -C "$root" worktree add -q --detach "$tmp/old" "$1"
    for v in old new; do
        src="$root"; [ $v = new ] || src="$tmp/old"
        mkdir -p "$src/rust/crates/zinc-core/examples"
        cp "$here/bench.rs" "$src/rust/crates/zinc-core/examples/"
        (cd "$src/rust" && rustup toolchain install >/dev/null 2>&1; CARGO_TARGET_DIR="$tmp/$v-target" cargo build -q --release --locked -p zinc-core --example bench)
    done
    for turn in 1 2 3; do for v in old new; do "$tmp/$v-target/release/examples/bench" "$tmp/data" >"$tmp/$v-$turn.txt"; done; done
    python3 - "$tmp" <<'P'
import sys
def best(v):
    d = {}
    for t in "123":
        for line in open(f"{sys.argv[1]}/{v}-{t}.txt"):
            n, x = line.rstrip().split("\t"); d[n] = min(d.get(n, 1e9), float(x))
    return d
a, b = best("old"), best("new")
print("| best of 3 turns, ms | before | after | |\n|---|---|---|---|")
for n in a: print(f"| {n} | {a[n]:.2f} | {b[n]:.2f} | {b[n] / a[n] * 100:.0f} % |")
P
}

sound() {
    # shellcheck disable=SC1090
    source <(sed -n '/^ffmpeg_version=/,/^}/p' "$root/scripts/build-native.sh" | sed "s|\$root|$tmp|")
    fetch_ffmpeg
    mkdir -p "$tmp/clips"
    for c in ac3:640k:6 eac3:640k:6 dca:1509k:6 truehd:0:6 mp2:256k:2 libmp3lame:256k:2 aac:384k:6 alac:0:2; do
        IFS=: read -r codec rate channels <<<"$c"
        ffmpeg -v error -y -f lavfi -i "anoisesrc=d=600:c=pink:r=48000:a=0.3" -f lavfi -i "sine=f=440:r=48000:d=600" \
            -filter_complex "[0][1]amix=2,aformat=channel_layouts=$([ "$channels" = 6 ] && echo 5.1 || echo stereo)" \
            -c:a "$codec" -strict -2 $([ "$rate" = 0 ] || echo "-b:a $rate") "$tmp/clips/$codec.mka"
    done
    declare -A flags=(
        [now]="" [Os]="--optflags=-Os" [O2]="--optflags=-O2" [small]="--enable-small"
    )
    for v in now O2 Os small; do
        mkdir -p "$tmp/ff-$v"
        (cd "$tmp/ff-$v" && "$ffmpeg_source/configure" --cc=clang --disable-everything --disable-autodetect --disable-doc --disable-debug \
            --disable-network --disable-ffplay --disable-ffprobe --enable-ffmpeg --enable-demuxer=matroska --enable-protocol=file \
            --enable-muxer=null --enable-encoder=pcm_s16le --enable-filter=aresample,anull,aformat --enable-decoder="$ffmpeg_decoders" \
            --enable-parser=ac3,mlp,dca,mpegaudio,aac ${flags[$v]} >/dev/null && make -j"$(nproc)" >/dev/null 2>&1)
    done
    echo "| 10 minutes of sound, ms | now | O2 | Os | small |"; echo "|---|---|---|---|---|"
    for clip in "$tmp"/clips/*; do
        line="| $(basename "$clip" .mka)"
        for v in now O2 Os small; do
            best=999999
            for _ in 1 2 3 4; do
                t="$("$tmp/ff-$v/ffmpeg" -v info -benchmark -threads 1 -i "$clip" -f null - 2>&1 | sed -n 's/.*bench: utime=\([0-9.]*\)s.*/\1/p')"
                t="$(awk "BEGIN {printf \"%d\", $t * 1000}")"; [ "$t" -ge "$best" ] || best="$t"
            done
            line+=" | $best"
        done
        echo "$line |"
    done
}

"$@"
