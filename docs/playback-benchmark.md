# Physical-device playback benchmark

Use an unlocked Android phone with hardware AVC High Level 5.2 decoding and a display capable of 60 Hz. Allow the preview app to access videos in Movies. Have at least 10 GB free on both the phone and host. The test plays an audible 880 Hz tone and flashes a white square once each second.

## Run

Build the preview with the Android SDK, JDK 21, NDK and Zig on PATH. The example is for an ARM64 phone. Use Bash, ADB, ripgrep, mawk and FFmpeg with libx264 on the host.

```sh
adb devices -l
export ANDROID_SERIAL=YOUR_PHYSICAL_DEVICE_SERIAL
bash gradlew assemblePreview
adb install -r app/build/outputs/apk/preview/app-arm64-v8a-preview.apk
bash tools/playback-stress.sh
```

The script restarts the preview app. Use hardware decoding at 1× and zero manual audio offset. Leave playback in the foreground. The script restores the diagnostic log setting and removes its copy of the video from the phone on exit. The generated file and raw log remain in a new local `mpvkt-stress.*` directory.

The file contains a 30-second moving pattern repeated 20 times without re-encoding, 36,000 frames at 3840×2160, H.264 High with B-frames and three references, and continuous stereo AAC at 48 kHz. Each marker lasts three frames or 50 ms. The target video bitrate is 120 Mb/s. Actual bitrate varies with the encoder.

## Read the results

The player samples mpv properties approximately every 50 ms only when the Android log tag `MpvBenchmark` is enabled at DEBUG. Each raw line contains the following fields in order.

```text
time-pos avsync frame-drop-count decoder-frame-drop-count mistimed-frame-count
vo-delayed-frame-count hwdec-current current-ao speed audio-pts demuxer-cache-duration
audio-delay eof-reached video-sync pause estimated-frame-number
```

Recheck the saved log with `mawk -f tools/playback-stress.mawk mpvkt-stress.*/playback.log` using a single run. Exit code 1 indicates decoder or output drops, or a sampled absolute A/V error above one frame (16.67 ms). Exit code 2 indicates an incomplete run or unexpected settings. The check requires at least 10,000 samples and rejects playback position gaps over half a second.

A zero count covers mpv's decoder and video output. Android may still repeat a frame on screen, for example when the refresh clock runs slightly faster than the video. Sampled A/V error measures mpv's internal timing. To verify physical speaker, Bluetooth or display latency, record the flashes and tones together with a calibrated external capture device.

At 1.1×, a 60 fps source requires 66 presentations per second. Android can decline a higher refresh rate even if the panel supports it. The player keeps late-frame recovery enabled so audio and video can catch up under load.

## Playback speeds

Choose a local MP4 with audio and at least 60 seconds of video. With the same physical device selected as above, look up the file's MediaStore ID and pass that number to the rate test.

```sh
adb shell content query --uri content://media/external/video/media --projection _id:_display_name
bash tools/playback-rates.sh MEDIASTORE_VIDEO_ID
```

The test force-stops the preview app between runs. Each launch starts at zero and requests a speed with the float intent extra `playback_speed`. The script saves about 12 seconds of samples per rate. It reports peak absolute mpv A/V error in media time and the equivalent elapsed time (error divided by the sampled speed). A nonzero exit flags an incomplete run, unexpected settings, a rate reduction, decoder or output drops, or an elapsed error above 16.67 ms. A sample cannot capture every transient.

For example, to check a saved run again, use `mawk -v target=4 -f tools/playback-rates.mawk RUN_DIRECTORY/4.log`. Output drops include frames skipped to keep pace with the audio clock. The checker retains counts across counter resets after a seek.

At speeds above 1×, if video lag exceeds 35 ms in elapsed time and continues to grow or stays there on the next check, playback can slow by 25%, rounded down to a quarter step with a 1× floor. This can repeat. On seekable local media, the player seeks to the current audio position to flush stale frames. Expect a brief pause when this happens. The original speed is retained for resume, and the global default stays unchanged. A fast change from a high rate to slow motion can also cause a short timing spike as queued audio drains.

### Version 9 measurements

The Xiaomi M154FF (Android 17, ARM64) played generated H.264 High clips with moving patterns, B-frames and stereo AAC via MediaStore. The video tracks averaged 87.5 Mb/s at 4K24 and 121.4 Mb/s at 4K60. Each cell below shows **mpv video output drops / peak A/V error in elapsed milliseconds** during one 12-second launch. Both series reported zero decoder drops. Both series failed the strict zero-drop check.

| Requested | 4K24 | 4K60 |
| --- | ---: | ---: |
| 1× | 0 / 0.057 | 0 / 0.032 |
| 1.1× | 0 / 0.041 | 0 / 0.066 |
| 2× | 0 / 0.078 | 0 / 0.121 |
| 2.5× | 0 / 0.122 | 3 / 0.068 |
| 3× | 1 / 0.008 | 2 / 0.056 |
| 4× | 75 / 21.868 | 77 / 46.923, reduced to 3× |

The 4K24 clip also played through all 96 seconds at 4×. Android SurfaceFlinger recorded a 16.6 ms 95th percentile presentation interval and a 49.9 ms maximum after the first two seconds. The player reported 189 output drops. The 4K60 clip requires 240 decoded frames per second at 4×. The phone could not sustain that rate. Android often switched from 120 Hz to 60 Hz. With asynchronous OpenGL submission, Android can discard buffers after mpv hands them off. A low mpv drop count cannot establish how many unique frames reached the screen.

The 96-second 1080p60 clip (54.3 Mb/s H.264 with stereo AAC) held 4× to the end with zero reported decoder drops, seven output drops and 0.07 ms peak elapsed A/V error. The 95th percentile Android presentation interval was 16.6 ms.

### Same-device player comparison

These are single-run observations with diagnostic logging disabled. Each player opened the same MediaStore URI at 1× with a cold process. Frame rates use unique SurfaceFlinger presentation timestamps after excluding the first two seconds. PSS is the mean of two Android memory samples five seconds apart. CPU ticks are the difference in the app process's user and system CPU counters over that interval. Launch time is Android's activity TotalTime, which can precede the first video frame.

| Player | 4K24 fps | 4K24 PSS (MiB) | 4K60 fps | 4K60 PSS (MiB) | 4K60 CPU ticks | 4K60 launch (ms) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| [mpv-android 2026-09-17](https://github.com/mpv-android/mpv-android/releases/tag/2026-09-17) | 23.98 | 275 | 59.95 | 263 | 109 | 126 |
| [VLC 3.7.1](https://get.videolan.org/vlc-android/3.7.1/) | 23.95 | 120 | 59.96 | 134 | 86 | 158 |
| Fork v8 | 23.97 | 430 | 59.96 | 422 | 120 | 174 |
| Fork v9 | 23.97 | 185 | 59.97 | 174 | 111 | 128 |

Normal-speed presentation rates were effectively tied. VLC used the least memory and CPU. At 4× on 4K24, the fork averaged 61.85 presentations/s and stock mpv averaged 9.10. VLC logged late pictures and returned only 0.22 seconds of usable presentation timestamps, too little for a comparison. The fork launched at 4× with diagnostics enabled. The other players switched to 4× by keyboard shortcut after launch, confirmed via Android media sessions. The trials used different sampling durations and the other players did not expose equivalent A/V error counters. Results can vary with device, thermal conditions, display policy and input file.

## Version 10 resource comparison

Run `bash tools/playback-cost.sh MEDIASTORE_VIDEO_ID` on an unlocked physical device with VLC and the preview installed. Complete onboarding for both apps first. Use the same local MP4 at 1×, with hardware decoding, audio enabled, no resume prompt and at least 30 seconds remaining. The script force-stops both apps between runs. It requires a device that exposes app CPU counters, AudioFlinger tracks and SurfaceFlinger layer timestamps to ADB.

The script runs VLC first, then the fork twice, then VLC again. Each cold start contributes four proportional set size (PSS) samples, starting seven seconds after launch. CPU is the change in process user and system time between the first and fourth samples, divided by elapsed uptime. 100% means one busy CPU core. Both metrics exclude work in separate system services. The script checks for active audio and reports the presentation rate from snapshots of recent surface timestamps. Check that rates match the clip before comparing costs. These snapshots cannot establish continuous frame delivery or physical lip sync.

On Android 10 and newer the fork probes eligible local MP4s before playback. With one unrotated AVC or HEVC video track, hardware decoding and default display settings, mpv can send decoded buffers straight to the video surface. Speeds above 1× use the GPU to avoid stalling the decoder when playback outpaces the display. The GPU path also handles effects, subtitles, custom configuration and aspect changes. Network streams keep the existing read-ahead settings.

The same Xiaomi and 96-second clips used for version 9 gave these two-run means with diagnostics disabled. The comparison only covers 1×. The second VLC 4K60 launch was repeated because its overlay returned no video timestamps. The script now selects a surface with recent frame presentations.

| Source | App | PSS (MiB) | CPU (% of one core) | Surface fps |
| --- | --- | ---: | ---: | ---: |
| 4K60 | Fork v10 | 101.69 | 16.62 | 59.97 |
| 4K60 | VLC 3.7.1 | 132.06 | 16.98 | 60.15 |
| 4K24 | Fork v10 | 120.65 | 10.06 | 23.98 |
| 4K24 | VLC 3.7.1 | 121.55 | 9.61 | 23.98 |

The largest difference was 30.37 MiB less app memory on 4K60. CPU differences were small and changed direction across the two clips. The 4K24 memory measurements overlapped across runs. Two runs on one device cannot establish a consistent lead.

### Version 10 playback speeds

Each cell shows **output drops / peak sampled A/V error in elapsed milliseconds** for a separate 12-second launch of the generated clip. The decoder counter stayed at zero. Both series failed the strict zero-drop check.

| Requested | 4K24 | 4K60 |
| --- | ---: | ---: |
| 1× | 0 / 0.040 | 0 / 0.019 |
| 1.1× | 0 / 0.034 | 1 / 0.013 |
| 2× | 0 / 0.094 | 2 / 0.012 |
| 2.5× | 0 / 0.264 | 4 / 0.077 |
| 3× | 0 / 0.018 | 4 / 0.164 |
| 4× | 69 / 21.116 | 87 / 45.000, reduced to 3× |

A separate live test tapped through all nine speed presets above 1× on 4K24. It reached 4× with zero reported drops over the short sequence. The cold starts show why a few seconds of playback at a new rate are insufficient to establish sustained performance. Above 1× the player keeps version 9's read-ahead because a smaller reserve increased 4K24 output drops in paired tests.

## Version 11: dav1d 1.6.0 and decoder choice

No physical device was available. These results come from an x86-64 host with 24 threads and an Android 14 emulator with six virtual cores. They compare builds with each other and do not predict phone frame rates. Hardware MediaCodec decoding was not tested, because the emulator's codecs run in software.

### dav1d on the host

The version 10 library contained a dav1d snapshot five commits after 1.5.5. Both versions decoded the test clips to identical checksums. Times are medians of four runs, or twelve for 10-bit with four threads.

| 1080p clip | Threads | Decode time (s) | Context switches | Peak memory (MiB) |
| --- | ---: | ---: | ---: | ---: |
| 60 fps 8-bit | 4 | 3.26 → 3.00 | 131,212 → 59,456 | 55.3 → 51.3 |
| 60 fps 8-bit | 8 | 2.61 → 2.36 | 173,334 → 59,828 | 66.8 → 60.1 |
| 60 fps 8-bit | 12 | 2.80 → 2.37 | 182,679 → 59,319 | 80.8 → 71.8 |
| 24 fps 10-bit | 4 | 2.19 → 2.01 | 49,551 → 20,241 | 98.6 → 94.7 |
| 24 fps 10-bit | 8 | 1.78 → 1.69 | 68,825 → 24,429 | 121.8 → 115.6 |
| 24 fps 10-bit | 12 | 1.70 → 1.46 | 71,485 → 23,830 | 145.1 → 137.2 |

The four-thread runs varied by up to 0.4 s, so treat those two rows as approximate. The ARM64 build matched the same checksums under QEMU, which verifies output but not speed.

### AV1 1080p60 on the emulator

Without AV1 hardware, version 10 used Android's software codec through MediaCodec. Version 11 uses dav1d. Each cell is one three-second sample with default settings.

| Requested | Version 10 held | Version 10 frames shown | Version 11 held | Version 11 frames shown |
| --- | ---: | ---: | ---: | ---: |
| 1.1× | 1.1× | 99% | 1.1× | 99% |
| 1.5× | 1.5× | 96% | 1.5× | 99% |
| 3× | 2.25× | 91% | 3× | 98% |
| 4× | 3× | 80% | 4× | 92% |

Whole-system CPU fell from about 173% to 68% of one core at 1×, and from 230% to 96% at 1.5×. The app process itself uses more CPU and about 70 MiB more memory, because decoding moved into it from Android's codec service.

### Skipping late frames

Above 1×, mpv runs with `framedrop=decoder+vo`. When video is late, the decoder skips frames that no other frame references. A bitstream check confirmed that every remaining H.264 and HEVC frame stays bit-exact. With the emulator limited to two cores, H.264 through MediaCodec held 1.5× in both rounds, where version 10 fell to 1×. HEVC lag was lower in all six paired runs, although neither version held the requested speed. At 1× and below the previous drop policy applies.

## Version 12: steady skipping, measured on a phone

The Xiaomi M154FF (Android 17, ARM64, 120 Hz panel) played generated 60-second 4K clips through its hardware decoders. Every clip was opened from MediaStore, with five-second samples per speed.

At 1×, 1.1×, 1.5× and 3×, versions 10, 11 and 12 all held the requested speed on every clip tested. At 4×:

| Clip | Version 10 | Version 11 | Version 12 |
| --- | --- | --- | --- |
| H.264 4K60, 120 Mb/s | Fell to 3× in 3 of 3 runs | Held 4× in 3 of 3 runs, uneven motion | Held 4× in 2 of 2 runs, even motion |
| HEVC 4K60 | Held 4× | Held 4× | Held 4× |
| AV1 4K60 | Held 4× | Held 4× | Held 4× |
| H.264 4K24 | Held 4× | Held 4× | Held 4× |

SurfaceFlinger presentation times for H.264 4K60 at 4×, over about nine seconds in each of two runs:

| Version | Presentations/s | Longest gap | Gaps over 50 ms |
| --- | ---: | ---: | ---: |
| 11 | 90 | 116 ms | 25 per run |
| 12 | 120.2 | 8 ms | 0 |

Version 11 skipped frames in bursts, after video was already late. Version 12 keeps skipping unreferenced frames for ten seconds once lateness repeats, provided more than 120 frames per second are arriving. Audio and video start up to 34 ms apart for a moment while the hold engages, then sampled lag stays near zero.

The hold drops about half the frames in this clip, and mpv's drop counters do not include them. The benefit depends on the encoder: a clip without unreferenced frames, which is common for phone recordings, cannot be skipped and still falls back to a lower speed.
