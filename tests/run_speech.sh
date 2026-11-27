#!/bin/sh
# Speech regression: code/decode every file in refs/speech/ and compare
# spectra with the original. Run tools/fetch_speech.sh first.
#
# Limits (mean over files; tightened as the codec improves):
case "$MODE" in
hr|hr72) LSD_DEF=4.5 LTAS_DEF=2.5 ;;   # 49-bit half-rate frame (72: +FEC)
imbe|imbe144) LSD_DEF=6.0 LTAS_DEF=2.0 ;;   # 88-bit IMBE full-rate frame (144: +FEC)
gsm) LSD_DEF=3.5 LTAS_DEF=3.5 DELAY=0 ;;   # GSM 06.10 (bit-exact; waveform codec, no delay)
*)  LSD_DEF=4.0 LTAS_DEF=3.0 ;;   # unquantised model
esac
LSD_MAX=${LSD_MAX:-$LSD_DEF}     # dB, smoothed-envelope log-spectral distance
LTAS_MAX=${LTAS_MAX:-$LTAS_DEF}   # dB, worst 1/3-octave long-term spectrum deviation
LEVEL_MAX=${LEVEL_MAX:-1.5} # dB, |active level difference|
# MODE=hr routes through the 49-bit half-rate frame (build with HR=1).
set -e
cd "$(dirname "$0")/.."
OUT=build/speech${MODE:+_$MODE}
VOPT=${MODE:+-m $MODE}
mkdir -p "$OUT"
ls refs/speech/*.wav >/dev/null 2>&1 || { echo "no speech; run tools/fetch_speech.sh"; exit 1; }
for f in refs/speech/*.wav; do
    b=$(basename "$f")
    ./build/vocodec $VOPT "$f" "$OUT/$b"
    printf '%-22s %s\n' "$b" "$(./build/vocompare "$f" "$OUT/$b" ${DELAY:-161})"
done | tee "$OUT/report.txt"
awk -v L="$LSD_MAX" -v T="$LTAS_MAX" -v V="$LEVEL_MAX" '
{ for (i = 2; i <= NF; i++) { split($i, kv, "="); v[kv[1]] += kv[2]; a[kv[1]] += (kv[2] < 0 ? -kv[2] : kv[2]) } n++ }
END {
    lsd = v["lsd"] / n; lt = v["ltas"] / n; lv = a["level"] / n
    printf "mean over %d files: lsd=%.2f dB  ltas=%.2f dB  |level|=%.2f dB  per=%+.3f  pera=%.3f\n", n, lsd, lt, lv, v["per"] / n, v["pera"] / n
    bad = (lsd > L) + (lt > T) + (lv > V)
    print bad ? "run_speech: FAIL" : "run_speech: PASS"
    exit bad ? 1 : 0
}' "$OUT/report.txt"
