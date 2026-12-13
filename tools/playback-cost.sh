#!/usr/bin/env bash
# Compare foreground app CPU and memory on a shared local MediaStore MP4.
set -euo pipefail
: "${ANDROID_SERIAL:?Select an unlocked physical device with ANDROID_SERIAL}"
[[ $ANDROID_SERIAL != emulator-* && $(adb shell getprop ro.kernel.qemu) != 1 ]] || exit 1
[[ ${1:-} =~ ^[0-9]+$ ]] || { echo "Usage: $0 MEDIASTORE_VIDEO_ID" >&2; exit 1; }
[[ $(adb shell getprop log.tag.MpvBenchmark) != DEBUG ]] || { echo "Disable MpvBenchmark first" >&2; exit 1; }
dir=$(mktemp -d ./mpvkt-stress.XXXXXXXX)
uri=content://media/external/video/media/$1
fork=com.manicx100.mpvktfork.preview
vlc=org.videolan.vlc
hz=$(adb shell getconf CLK_TCK)
cleanup() {
  if [[ -n ${pkg:-} ]]; then adb shell am force-stop "$pkg" || true; fi
}
trap cleanup EXIT
measure() {
  pkg=$1
  local activity=.StartActivity file="$dir/$pkg-$round" pid layer sample candidate
  if [[ $pkg == "$fork" ]]; then activity=live.mehiz.mpvkt.ui.player.PlayerActivity; fi
  adb shell am start -W -S --grant-read-uri-permission -a android.intent.action.VIEW \
    -n "$pkg/$activity" -t video/mp4 -d "$uri" > "$file.launch"
  sleep 2
  pid=$(adb shell pidof "$pkg")
  [[ $pid =~ ^[0-9]+$ ]] || exit 1
  # VLC also creates an overlay surface. Select the one presenting video.
  layer=
  while read -r candidate; do
    [[ $candidate != *"'"* ]] || exit 1
    if adb shell -n "dumpsys SurfaceFlinger --latency '$candidate'" |
      mawk 'NF == 3 && $2 > 0 && $2 < 9e18 { n++ } END { exit n < 4 }'; then
      layer=$candidate
      break
    fi
  done < <(adb shell dumpsys SurfaceFlinger --list | mawk -v p="$pkg" '
    index($0, "SurfaceView[" p "/") && /Activity\]\(BLAST\)/ {
      sub(/^.*\{/, ""); print $1, $2
    }')
  [[ -n $layer ]] || exit 1
  for sample in 1 2 3 4; do
    sleep 5
    adb shell "dumpsys meminfo $pid; cat /proc/$pid/stat" >> "$file.cost"
    adb shell dumpsys media.audio_flinger | rg " yes +$pid/" >> "$file.audio"
    adb shell "dumpsys SurfaceFlinger --latency '$layer'" >> "$file.frames"
  done
  adb shell am force-stop "$pkg"
  mawk -v hz="$hz" -v id="$pid" -v player="$pkg" '
    FILENAME ~ /frames$/ && NF == 1 { prev=0; next }
    FILENAME ~ /frames$/ && NF == 3 && $2 > 0 && $2 < 9e18 {
      if (prev && $2 > prev) { frames++; span+=$2-prev }
      prev=$2
      next
    }
    /^Uptime:/ { t=$2/1000 }
    /TOTAL PSS:/ { mem+=$3; samples++ }
    $1 == id {
      ticks=$14+$15
      if (!n++) { first=ticks; start=t }
    }
    END {
      if (n != 4 || !span || samples != 4 || t <= start || ticks <= first) exit 1
      printf "%s %.2f %.2f %.2f\n",player,mem/4096,100*(ticks-first)/(hz*(t-start)),frames*1e9/span
    }' "$file.frames" "$file.cost" | tee -a "$dir/results"
  pkg=
}
echo "Saving samples in $dir. Columns are package, mean PSS (MiB), CPU (% of one core), fps."
for round in 1 2; do
  if [[ $round == 2 ]]; then
    measure "$fork"
    measure "$vlc"
  else
    measure "$vlc"
    measure "$fork"
  fi
done
mawk '{ mem[$1]+=$2; cpu[$1]+=$3; fps[$1]+=$4; runs[$1]++ }
  END { for (p in runs) printf "Mean %s %.2f %.2f %.2f\n",p,mem[p]/runs[p],cpu[p]/runs[p],fps[p]/runs[p] }' "$dir/results"
