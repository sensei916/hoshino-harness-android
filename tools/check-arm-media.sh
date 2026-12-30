#!/usr/bin/env bash
# End-to-end ARM64 media smoke on a local test pattern.
set -euo pipefail
root="$(cd "$(dirname "$0")"/.. && pwd)"
cd "$root"
bin="${1:-.research/build/media/bin}"
out=dist/checks/arm64
mkdir -p "$out"
runner=()
if [[ "$(uname -m)" != aarch64 ]]; then runner=(qemu-aarch64);fi
for p in ffmpeg ffprobe;do
  if readelf -l "$bin/$p" | grep -q ' INTERP ';then echo "Dynamic ELF interpreter in $p";exit 1;fi
  readelf -h "$bin/$p" |grep 'AArch64'
  sha256sum "$bin/$p"
done
"${runner[@]}" "$bin/ffmpeg" -nostdin -hide_banner -y -loglevel error -threads 1 -filter_threads 1 \
  -f lavfi -i 'testsrc2=s=240x144:r=24:d=1' -f lavfi -i 'sine=frequency=441:sample_rate=48000:duration=1' \
  -map 0:v -map 1:a -c:v libopenh264 -threads 1 -profile:v high -b:v 480k -pix_fmt yuv420p \
  -color_primaries bt709 -color_trc bt709 -colorspace bt709 -color_range tv \
  -bsf:v 'h264_metadata=colour_primaries=1:transfer_characteristics=1:matrix_coefficients=1:video_full_range_flag=0' \
  -c:a aac -ar 48000 -b:a 128k -movflags +faststart "$out/arm64-test.mp4"
"${runner[@]}" "$bin/ffprobe" -v error -show_streams -show_format -of json "$out/arm64-test.mp4" >"$out/arm64-test.json"
python3 - "$out" <<'PY'
from pathlib import Path
import sys,json
data=json.loads((Path(sys.argv[1])/'arm64-test.json').read_text())
v,a=data['streams']
assert v['codec_name']=='h264' and v['pix_fmt']=='yuv420p' and int(v['nb_frames'])==24
assert v['color_primaries']==v['color_transfer']==v['color_space']=='bt709'
assert a['codec_name']=='aac' and a['sample_rate']=='48000'
assert abs(float(v['duration'])-float(a['duration']))<=1/24
print('ARM64 video',v['codec_name'],v['profile'],v['pix_fmt'],v['nb_frames'],v['color_space'],a['codec_name'],a['sample_rate'])
PY
"${runner[@]}" "$bin/ffmpeg" -nostdin -hide_banner -loglevel error -xerror -threads 1 -i "$out/arm64-test.mp4" -f null -
sha256sum "$out/arm64-test.mp4"
