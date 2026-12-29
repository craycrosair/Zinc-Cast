#!/usr/bin/env bash
# Makes the clips for SpeedTest in the folder $1: five minutes long, with noise so that they are as
# heavy as real ones, a full picture every four seconds, and the second in every picture (twelve bars:
# white, ten binary digits, black).
set -euo pipefail
out="$1"
mkdir -p "$out/hls"
bars="nullsrc=s=120x68:r=1:d=300,geq=lum='if(eq(floor(X/10),0)+between(floor(X/10),1,10)*gt(mod(floor(floor(T+0.01)/pow(2,floor(X/10)-1)),2),0),235,16)':cb=128:cr=128"
tone="sine=f=330:r=48000:d=300"
make() { # size, kbit/s, more...
    ffmpeg -v error -y -f lavfi -i "$bars" -f lavfi -i "$tone" \
        -vf "scale=$1:flags=neighbor,fps=25,noise=alls=24:allf=t,format=yuv420p" \
        -c:v libx264 -preset veryfast -b:v "$2k" -maxrate "$2k" -bufsize "$(($2 * 2))k" \
        -g 100 -keyint_min 100 -sc_threshold 0 -c:a aac -b:a 128k -ac 2 "${@:3}"
}
make 1920:1080 5000 -movflags +faststart "$out/film.mp4" &
make 1280:720 2500 -movflags +faststart "$out/web.mp4" &
make 640:360 600 -f hls -hls_time 4 -hls_playlist_type vod "$out/hls/low.m3u8" &
wait
ffmpeg -v error -y -i "$out/web.mp4" -c copy -f hls -hls_time 4 -hls_playlist_type vod "$out/hls/high.m3u8"
cat > "$out/hls/master.m3u8" <<M
#EXTM3U
#EXT-X-STREAM-INF:BANDWIDTH=2900000,AVERAGE-BANDWIDTH=2700000,RESOLUTION=1280x720,CODECS="avc1.64001f,mp4a.40.2"
high.m3u8
#EXT-X-STREAM-INF:BANDWIDTH=900000,AVERAGE-BANDWIDTH=780000,RESOLUTION=640x360,CODECS="avc1.64001e,mp4a.40.2"
low.m3u8
M
du -sh "$out"
