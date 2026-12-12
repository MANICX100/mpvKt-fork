NF == 16 && $1 ~ /^[0-9.]+$/ && $10 != "-" && $15 == "no" {
  if ($2 !~ /^-?[0-9.]+$/ || $3 !~ /^[0-9]+$/ || $4 !~ /^[0-9]+$/ || $9 <= 0 ||
      $7 != "mediacodec" || $12 != 0 || $14 != "audio") { invalid++; next }
  # mpv resets drop counters after a seek. Keep the pre-seek counts.
  if ($3 < vo) dropped += vo
  if ($4 < dec) decoded += dec
  vo = $3
  dec = $4
  if ($9 != target) reduced++
  if ($1 - last > target * 0.5 || $1 < last) gaps++
  if (n && $1 == last) repeated++
  last = $1
  speed = $9
  error = 1000 * ($2 < 0 ? -$2 : $2)
  if (error > peak) peak = error
  if (error / speed > wall) wall = error / speed
  n++
}
END {
  printf "%gx -> %gx, %d samples, %.3f ms peak A/V error (%.3f ms wall time), %d decoder and %d output drops\n", target, speed, n, peak, wall, decoded + dec, dropped + vo
  if (n < 180 || repeated > 10 || last < target * 10 || gaps || invalid) exit 2
  if (reduced || decoded + dec || dropped + vo || wall > 1000 / 60) exit 1
}
