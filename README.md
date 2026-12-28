# mpvKt-fork

[![Latest Release](https://img.shields.io/github/v/release/MANICX100/mpvKt-fork?style=for-the-badge&logo=github&label=Release)](https://github.com/MANICX100/mpvKt-fork/releases/latest)
[![Release Date](https://img.shields.io/github/release-date/MANICX100/mpvKt-fork?style=for-the-badge&logo=github&label=Released)](https://github.com/MANICX100/mpvKt-fork/releases/latest)
[![Total Downloads](https://img.shields.io/github/downloads/MANICX100/mpvKt-fork/total?style=for-the-badge&logo=android&label=Downloads&color=3DDC84)](https://github.com/MANICX100/mpvKt-fork/releases)
[![Last Commit](https://img.shields.io/github/last-commit/MANICX100/mpvKt-fork?style=for-the-badge&logo=git)](https://github.com/MANICX100/mpvKt-fork/commits/main)
[![License](https://img.shields.io/github/license/MANICX100/mpvKt-fork?style=for-the-badge&color=blue)](LICENSE)

[![GitHub Stars](https://img.shields.io/github/stars/MANICX100/mpvKt-fork?style=for-the-badge&logo=github)](https://github.com/MANICX100/mpvKt-fork/stargazers)
[![GitHub Forks](https://img.shields.io/github/forks/MANICX100/mpvKt-fork?style=for-the-badge&logo=github)](https://github.com/MANICX100/mpvKt-fork/network/members)
[![GitHub Issues](https://img.shields.io/github/issues/MANICX100/mpvKt-fork?style=for-the-badge&logo=github)](https://github.com/MANICX100/mpvKt-fork/issues)
[![Top Language](https://img.shields.io/github/languages/top/MANICX100/mpvKt-fork?style=for-the-badge&logo=kotlin&logoColor=white)](https://kotlinlang.org/)
[![Code Size](https://img.shields.io/github/languages/code-size/MANICX100/mpvKt-fork?style=for-the-badge)](https://github.com/MANICX100/mpvKt-fork)
[![Repo Size](https://img.shields.io/github/repo-size/MANICX100/mpvKt-fork?style=for-the-badge)](https://github.com/MANICX100/mpvKt-fork)

[![Android](https://img.shields.io/badge/Android-7.0%2B%20(API%2024%E2%80%9336)-3DDC84?style=for-the-badge&logo=android&logoColor=white)](https://developer.android.com/)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.3.21-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white)](https://kotlinlang.org/)
[![Jetpack Compose](https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4?style=for-the-badge&logo=jetpackcompose&logoColor=white)](https://developer.android.com/jetpack/compose)
[![libmpv](https://img.shields.io/badge/mpv--android--lib-0.2.2-5E2B97?style=for-the-badge&logo=mpv&logoColor=white)](https://github.com/mpv-android/mpv-android)
[![dav1d](https://img.shields.io/badge/dav1d-1.6.0-FF8800?style=for-the-badge&logo=videolan&logoColor=white)](https://code.videolan.org/videolan/dav1d)
[![Zig](https://img.shields.io/badge/Native-Zig%200.16.0-F7A41D?style=for-the-badge&logo=zig&logoColor=white)](https://ziglang.org/)
[![JDK](https://img.shields.io/badge/JDK-21-ED8B00?style=for-the-badge&logo=openjdk&logoColor=white)](https://adoptium.net/)

[![Zero-Copy MediaCodec](https://img.shields.io/badge/HW%20Decode-Zero--Copy%20MediaCodec-FF6F00?style=for-the-badge&logo=opengl&logoColor=white)](https://github.com/MANICX100/mpvKt-fork/releases/latest)
[![ABIs](https://img.shields.io/badge/ABI-arm64--v8a%20%7C%20armeabi--v7a%20%7C%20x86%20%7C%20x86__64-007ACC?style=for-the-badge)](https://github.com/MANICX100/mpvKt-fork/releases/latest)
[![Syncthing-Fork](https://img.shields.io/badge/Sync-Syncthing--Fork-0891D1?style=for-the-badge&logo=syncthing&logoColor=white)](https://github.com/researchxxl/syncthing-android)
[![Detekt](https://img.shields.io/badge/Detekt-Passing-00BFA5?style=for-the-badge&logo=kotlin&logoColor=white)](https://detekt.dev/)
[![PRs](https://img.shields.io/badge/PRs-Not%20Accepted%20(Fork%20Welcome)-orange?style=for-the-badge)](#contributing)
[![Donate](https://img.shields.io/badge/Donate-PayPal-00457C?style=for-the-badge&logo=paypal&logoColor=white)](https://paypal.me/dkendall529?country.x=GB&locale.x=en_GB)

A media player for Android based on [mpv-android](https://github.com/mpv-android/mpv-android) aiming to provide a *nicer* user interface over the original.

**Dan Kendall is the author and maintainer of mpvKt-fork.** This fork builds on [mpvKt](https://github.com/abdallahmehiz/mpvKt) by Abdallah Mehiz and contributors.

## What's different

- On Android 10 and newer, eligible local AVC and HEVC MP4s at up to 1× play directly from MediaCodec to the display surface. The player uses GPU rendering for faster playback, subtitles, filters, custom mpv configurations and nonstandard aspect settings.
- `mpv-android-lib 0.2.2` (`mpv v0.42.0-dev`, `FFmpeg Lavc63`, `libplacebo v7.399.0`, `hwdec_aimagereader`) with native NDK `AMediaCodec` (`ndk_codec=1`, `operating_rate=240`)
- FFmpeg's `libavcodec` rebuilt with [dav1d 1.6.0](https://code.videolan.org/videolan/dav1d/-/releases/1.6.0) for AV1. Above 1×, both dav1d and MediaCodec (H.264 and HEVC) skip frames that no other frame needs when video runs late. For H.264 and HEVC, skipping stays steady under sustained overload to keep motion even. See [`native/avcodec`](native/avcodec) for the patches and build script.
- Chooses a decoder per codec: dedicated hardware when the device has it, otherwise dav1d for AV1 and FFmpeg for other formats. Android's own software codecs are not used.
- Zig native accelerator (`libmpvkt_native.so`) for zero-alloc hardware/SIMD probing, `PR_SET_TIMERSLACK=1`, Android ADPF performance hint sessions, and fast Linux FD/media path resolution
- Audio-clock synchronization with 1× as the default. Tap the speed button to cycle through your presets, including 1.1×, 2×, 2.5×, 3× and 4× on new installs. Long-press to edit presets or set a default.
- Local playback adjusts read-ahead with speed. If video falls behind audio at high speed, the player can lower the rate for that session and show a message. See the [physical-device benchmarks](docs/playback-benchmark.md) for limits and test instructions.
- Optional GPU-accelerated Artificial Sharpness slider (default `0.00` for maximum 4K performance, range `0.00–2.00`) in Decoder Settings and the in-player Video Filters panel
- Stable `gpu` video output (fixes the ~15-minute `gpu-next` `GL_OUT_OF_MEMORY` purple-screen bug)
- Zero idle Compose recompositions and comprehensive resource/lifecycle leak fixes
- Fixed subtitle picker UI bugs
- A more modern design language
- All config and `watch_later` files written to a publicly accessible SD location for cross-platform sync via [syncthing-fork](https://github.com/researchxxl/syncthing-android)
- Simple file picker for subtitles (no Google file picker, no file type filtering)

## Building

Java 21 is required for building. [Adoptium Temurin JDK 21](https://adoptium.net/) is recommended.

```bash
./gradlew assemblePreview
```

The build downloads `libavcodec.tar.xz` from this repository's releases and checks its SHA-256. To build that library yourself, run `native/avcodec/build.sh WORK_DIR` and pass `-PavcodecArchive=WORK_DIR/libavcodec.tar.xz` with an absolute path.

## License

Copyright © 2026 Dan Kendall for his original contributions to mpvKt-fork.

Dan Kendall offers his original contributions under the [MIT License](LICENSE-MIT) or the [Apache License 2.0](LICENSE), at your choice. The combined app source remains available under Apache 2.0. The MIT grant covers only work Dan Kendall owns. Upstream mpvKt code and assets retain their original terms, and bundled libraries retain their respective licences.

## Contributing

Pull requests are not welcome. This is a personal project. However, forking is encouraged.

I may make changes to this. I may not. This is effectively for me, but I'm giving it back to the community.

This is my little experiment with frontier Chinese AI models from Tencent.

## Acknowledgments

- [abdallahmehiz/mpvKt](https://github.com/abdallahmehiz/mpvKt) for the original work
- [mpv-android](https://github.com/mpv-android) for the base mpv library

## Donations

[![](https://github.com/aha999/DonateButtons/raw/master/paypal-donate-icon-7.png)](https://paypal.me/dkendall529?country.x=GB&locale.x=en_GB)
