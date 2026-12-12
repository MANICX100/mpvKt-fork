#!/usr/bin/env bash
# Run six cold starts on a local MediaStore video at least 60 seconds long.
set -euo pipefail
: "${ANDROID_SERIAL:?Select a physical device with ANDROID_SERIAL}"
[[ "$ANDROID_SERIAL" != emulator-* && "$(adb shell getprop ro.kernel.qemu)" != 1 ]] || exit 1
[[ "${1:-}" =~ ^[0-9]+$ ]] || { echo "Usage: $0 MEDIASTORE_VIDEO_ID" >&2; exit 1; }
pkg=com.manicx100.mpvktfork.preview
dir=$(mktemp -d ./mpvkt-stress.XXXXXXXX)
previous=$(adb shell getprop log.tag.MpvBenchmark)
cleanup() {
  adb shell am force-stop "$pkg" || true
  adb shell "setprop log.tag.MpvBenchmark '$previous'" || true
}
trap cleanup EXIT
adb shell setprop log.tag.MpvBenchmark DEBUG
echo "Saving raw samples in $dir"
result=0
for speed in 1 1.1 2 2.5 3 4; do
  adb shell am start -W -S --grant-read-uri-permission -a android.intent.action.VIEW \
    -n "$pkg/live.mehiz.mpvkt.ui.player.PlayerActivity" -t video/mp4 \
    -d "content://media/external/video/media/$1" --ef playback_speed "$speed" --ei position 0 \
    > "$dir/$speed.launch"
  pid=$(adb shell pidof "$pkg")
  sleep 12
  adb logcat -d --pid="$pid" -v raw MpvBenchmark:I '*:S' > "$dir/$speed.log"
  mawk -v target="$speed" -f "$(dirname "$0")/playback-rates.mawk" "$dir/$speed.log" || result=1
done
exit "$result"
