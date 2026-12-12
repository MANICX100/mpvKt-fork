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
