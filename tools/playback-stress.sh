#!/usr/bin/env bash
# Run from a directory with at least 10 GB free. The preview app must have storage access.
set -euo pipefail
: "${ANDROID_SERIAL:?Set ANDROID_SERIAL to a physical device from adb devices -l}"
[[ "$ANDROID_SERIAL" != emulator-* && "$(adb shell getprop ro.kernel.qemu)" != 1 ]] || exit 1
pkg=com.manicx100.mpvktfork.preview
dir=$(mktemp -d ./mpvkt-stress.XXXXXXXX)
name=${dir#./}.mp4
remote=/sdcard/Movies/$name
old=$(adb shell getprop log.tag.MpvBenchmark)
cleanup() {
  adb shell "setprop log.tag.MpvBenchmark '$old'" || true
  adb shell rm -f "$remote" || true
}
trap cleanup EXIT
ffmpeg -nostdin -hide_banner -f lavfi \
  -i 'testsrc2=size=3840x2160:rate=60,drawbox=x=0:y=0:w=500:h=500:color=white:t=fill:enable=lt(mod(n\,60)\,3)' \
  -t 30 -c:v libx264 -preset ultrafast -profile:v high -level 5.2 -b:v 120M -maxrate 150M \
  -bufsize 180M -g 120 -bf 3 -refs 3 -coder cabac -x264-params '8x8dct=1:scenecut=0' -an "$dir/pattern.mp4"
ffmpeg -nostdin -hide_banner -stream_loop 19 -i "$dir/pattern.mp4" -f lavfi \
  -i 'aevalsrc=0.06*sin(2*PI*880*t)*lt(mod(t\,1)\,0.05):s=48000:d=600' \
  -map 0:v -map 1:a -c:v copy -ac 2 -c:a aac -b:a 192k -t 600 "$dir/$name"
rm "$dir/pattern.mp4"
adb push "$dir/$name" "$remote"
adb shell setprop log.tag.MpvBenchmark DEBUG
adb shell am start -W -S -n "$pkg/live.mehiz.mpvkt.ui.player.PlayerActivity" \
  -a android.intent.action.VIEW -d "file://$remote" -t video/mp4
pid=$(adb shell pidof "$pkg")
echo "Saving samples to $dir/playback.log"
adb logcat -T 1500 --pid="$pid" -v raw MpvBenchmark:I '*:S' > "$dir/playback.log" &
logger=$!
trap 'kill "$logger" 2>/dev/null || true; wait "$logger" 2>/dev/null || true; cleanup' EXIT
for ((i=0; i<660; i++)); do
  sleep 1
  if tail -1 "$dir/playback.log" | rg -q ' yes audio '; then break; fi
  kill -0 "$logger" || break
done
mawk -f "$(dirname "$0")/playback-stress.mawk" "$dir/playback.log"
