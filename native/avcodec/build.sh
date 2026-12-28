#!/usr/bin/env bash
# Rebuild mpv-android-lib 0.2.2's libavcodec.so with dav1d 1.6.0 and runtime frame skipping.
# Everything else matches the upstream build, so the result drops into the published AAR.
# Usage: native/avcodec/build.sh WORK_DIR   (needs curl, 7z, git, meson, ninja, nasm, make)
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
work=$(realpath -m "${1:?Usage: $0 WORK_DIR}")
scripts_rev=ad0cee3dc001960086d089d9c5b2ccc9902b8339 # mpv-android-lib v0.2.2
ffmpeg_rev=359c82515228774eb683dffce9d623b6b4a2fa53  # revision inside the 0.2.2 AAR
dav1d_rev=${DAV1D_REV:-fea5342874fecce9020b0580073962b1e4999b15} # 1.6.0

fetch() { # directory url revision
  [[ -d $1/.git ]] || git init -q "$1"
  git -C "$1" fetch -q --depth=1 "$2" "$3"
  git -C "$1" checkout -qf FETCH_HEAD
}
mkdir -p "$work"
fetch "$work/mpv-android" https://github.com/abdallahmehiz/mpv-android "$scripts_rev"
cd "$work/mpv-android/buildscripts"
. include/depinfo.sh
mkdir -p deps sdk
if [[ ! -d sdk/android-ndk-$v_ndk ]]; then
  curl -fL -o "$work/ndk.zip" "https://dl.google.com/android/repository/android-ndk-$v_ndk-linux.zip"
  7z x -y -osdk "$work/ndk.zip" > /dev/null
fi
if [[ ! -d deps/mbedtls ]]; then
  mkdir deps/mbedtls
  curl -fL "https://github.com/Mbed-TLS/mbedtls/releases/download/mbedtls-$v_mbedtls/mbedtls-$v_mbedtls.tar.bz2" |
    tar -xj -C deps/mbedtls --strip-components=1
fi
if [[ ! -d deps/libxml2 ]]; then
  mkdir deps/libxml2
  curl -fL "https://gitlab.gnome.org/GNOME/libxml2/-/archive/v$v_libxml2/libxml2-v$v_libxml2.tar.gz" |
    tar -xz -C deps/libxml2 --strip-components=1
fi
fetch deps/dav1d https://code.videolan.org/videolan/dav1d.git "$dav1d_rev"
fetch deps/ffmpeg https://github.com/FFmpeg/FFmpeg "$ffmpeg_rev"
git -C deps/dav1d apply "$here/dav1d-runtime-frame-type.patch"
git -C deps/ffmpeg apply "$here/ffmpeg-skip-late-frames.patch"

strip=$(echo "$PWD"/sdk/android-ndk-"$v_ndk"/toolchains/llvm/prebuilt/*/bin/llvm-strip)
rm -rf "$work/jniLibs"
for pair in arm64:arm64-v8a armv7l:armeabi-v7a x86:x86 x86_64:x86_64; do
  ./buildall.sh --clean --arch "${pair%%:*}" ffmpeg
  out=$work/jniLibs/${pair#*:}
  mkdir -p "$out"
  "$strip" -o "$out/libavcodec.so" "prefix/${pair%%:*}/lib/libavcodec.so"
done
tar -C "$work" --sort=name --mtime=@0 --owner=0 --group=0 --numeric-owner -c jniLibs |
  xz -9 -T1 > "$work/libavcodec.tar.xz"
sha256sum "$work/libavcodec.tar.xz"
