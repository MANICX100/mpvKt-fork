# Input is raw MpvBenchmark logcat output. Check sustained 4K60 playback at 1x.
NF == 16 && $1 ~ /^[0-9.]+$/ {
  if ($3 !~ /^[0-9]+$/ || $4 !~ /^[0-9]+$/) invalid++
  if ($3 > vo) vo = $3
  if ($4 > decoder) decoder = $4
  if ($13 == "yes") {
    if ($1 >= 599.95) eof = 1
    next
  }
  if ($15 != "no" || $1 == 0) next
  if ($7 != "mediacodec" || $9 != 1 || $12 != 0 || $14 != "audio") invalid++
  if ($1 < last || $1 - last > 0.5) gaps++
  last = $1
  if ($2 !~ /^-?[0-9.]+$/) { invalid++; next }
  ms = 1000 * ($2 < 0 ? -$2 : $2)
  if (ms > peak) peak = ms
  total += ms
  n++
}
END {
  printf "%d samples through %.3f s, %d decoder drops, %d output drops\n", n, last, decoder, vo
  if (n) printf "Absolute A/V error in ms, mean %.4f, peak %.4f\n", total / n, peak
  if (!eof || last < 599.5 || gaps || invalid || n < 10000) {
    print "Incomplete run, missing samples or unexpected playback settings"
    exit 2
  }
  if (vo || decoder || peak > 1000 / 60) exit 1
}
