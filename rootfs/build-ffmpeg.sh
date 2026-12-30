#!/usr/bin/env bash
# Rebuild LGPL FFmpeg as a standalone static musl program. OpenH264 is BSD.
set -euo pipefail
mkdir -p "$(dirname "$0")/../.research/build"
cd "$(dirname "$0")/../.research/build"
export LC_ALL=C
export PATH="${MUSL_TOOLCHAIN:?specify aarch64-linux-musl-cross directory}/bin:$PATH"
prefix=$PWD/media
cross=aarch64-linux-musl-
mkdir -p "$prefix"
fetch() {
  local name=${1##*/} 
  [[ -n "${3:-}" ]] && name="$3"
  if [ ! -f "$name" ]; then curl -fsSL --retry 3 "$1" -o "$name"; fi
  echo "$2  $name" | sha256sum -c -
}
fetch https://ffmpeg.org/releases/ffmpeg-7.1.3.tar.xz f0bf043299db9e3caacb435a712fc541fbb07df613c4b893e8b77e67baf3adbe
fetch https://codeload.github.com/cisco/openh264/tar.gz/refs/tags/v2.6.0 558544ad358283a7ab2930d69a9ceddf913f4a51ee9bf1bfb9e377322af81a69 openh264-2.6.0.tar.gz
fetch https://zlib.net/fossils/zlib-1.3.1.tar.gz 9a93b2b7dfdac77ceba5a558a580e74667dd6fede4585b91eefb60f03b72df23
for archive in ffmpeg-7.1.3.tar.xz openh264-2.6.0.tar.gz zlib-1.3.1.tar.gz; do
  [[ -d "${archive%.tar.*}" ]] || tar -xf "$archive"
done
N=${JOBS:-5}
if [[ ! -e "$prefix/lib/libz.a" ]]; then
 (cd zlib-1.3.1; CC=${cross}gcc AR=${cross}ar RANLIB=${cross}ranlib ./configure --static --prefix="$prefix"; make -j"$N"; make install)
fi
if [[ ! -e "$prefix/lib/libopenh264.a" ]]; then
 (cd openh264-2.6.0; make -j"$N" OS=linux ARCH=arm64 CC=${cross}gcc CXX=${cross}g++ AR=${cross}ar PREFIX="$prefix" install-static)
fi
export PKG_CONFIG_LIBDIR="$prefix/lib/pkgconfig"
cd ffmpeg-7.1.3
./configure --prefix="$prefix" --enable-cross-compile --cross-prefix="$cross" --target-os=linux --arch=aarch64 \
  --disable-shared --enable-static --disable-ffplay --disable-doc --disable-debug --disable-autodetect \
  --enable-libopenh264 --enable-zlib --pkg-config=pkg-config --pkg-config-flags="--static" \
  --extra-cflags="-I$prefix/include -O2" --extra-ldflags="-static -L$prefix/lib" \
  --extra-libs='-lstdc++ -lm -lpthread' --disable-network --disable-indevs --disable-outdevs --enable-indev=lavfi
make -j"$N" ffmpeg ffprobe
for binary in ffmpeg ffprobe; do
  install -D -m755 "$binary" "$prefix/bin/$binary"
  "${cross}strip" "$prefix/bin/$binary"
  if readelf -l "$prefix/bin/$binary" | grep -q INTERP; then exit 1; fi
  qemu-aarch64 "$prefix/bin/$binary" -version | head -3
done
