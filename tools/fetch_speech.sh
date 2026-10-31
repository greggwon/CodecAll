#!/bin/sh
# Fetch freely licensed speech for codec testing and convert it to 8 kHz
# mono PCM16 in refs/speech/.
#
# Source: CMU ARCTIC databases (Carnegie Mellon University, 2003), "free for
# use for any purpose (commercial or otherwise)" -- see
# http://www.festvox.org/cmu_arctic/ for the licence text.
# Speakers: slt, clb (US female), bdl, rms, ksp (male; ksp Indian English),
# awb (Scottish male).
set -e
cd "$(dirname "$0")/.."
RAW=refs/speech/raw
OUT=refs/speech
N=${N:-5}
mkdir -p "$RAW"
for s in slt clb bdl rms ksp awb; do
    i=1
    while [ $i -le "$N" ]; do
        u=$(printf 'arctic_a%04d' $i)
        f="$RAW/${s}_$u.wav"
        [ -f "$f" ] || curl -sfL -o "$f" \
            "http://festvox.org/cmu_arctic/cmu_arctic/cmu_us_${s}_arctic/wav/$u.wav"
        ffmpeg -loglevel error -y -i "$f" -ar 8000 -ac 1 -sample_fmt s16 \
            "$OUT/${s}_$u.wav"
        i=$((i + 1))
    done
done
ls "$OUT"/*.wav | wc -l | sed 's/^ */files: /'
